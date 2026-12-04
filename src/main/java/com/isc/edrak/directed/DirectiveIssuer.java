package com.isc.edrak.directed;

import com.typesafe.config.Config;
import com.typesafe.config.ConfigFactory;
import org.apache.pekko.actor.typed.ActorSystem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * Chooses, for an agenda move, the directive that is sent (ADR-055, ADR-056).
 *
 * <p>The one place a composer is consulted, and the place the timers of D-5
 * live.
 * <ul>
 *   <li>No composer available, or a deterministic one: the directive is
 *       decided now, inside the turn's transaction ({@link Now}). A composed
 *       directive that fails the schema or the guard is replaced by the
 *       fallback.</li>
 *   <li>A composer that is not deterministic, and available: {@link Race}. The
 *       turn commits with the directive pending, and after commit
 *       {@link #race} hands it to a {@link DirectiveRace} actor on this
 *       issuer's actor system. That actor asks the composer, which runs the
 *       model on its own threads, and holds two timers from the moment the
 *       expert's final utterance was received: HOLD at
 *       {@code EDRAK_DIRECTED_HOLD_AFTER} (0.8 s) if nothing has started, and
 *       the deterministic fallback at {@code EDRAK_DIRECTED_FALLBACK_AFTER}
 *       (6.0 s), at which the model call is cancelled and whatever it returns
 *       later is discarded. A composed directive in time is checked against the
 *       directive schema and the guard ({@link DirectiveSchema#check}); one that
 *       fails is replaced by the fallback, and why is recorded on it.</li>
 * </ul>
 * Nothing here runs on a request thread or blocks the utterance POST: the POST
 * answers when its transaction commits, with the directive pending.
 */
@Component
public class DirectiveIssuer implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(DirectiveIssuer.class);

    /** The dispatcher every race actor runs on: a fixed pool of its own, so a slow landing holds these threads and no others. */
    static final String DISPATCHER = "edrak-directive-dispatcher";

    /** What {@link #decide} found. */
    public sealed interface Decision permits Now, Race {
    }

    /** The directive to send now, inside the turn's transaction. */
    public record Now(Directive directive) implements Decision {
    }

    /** A composer to race against the timers, after the turn commits. */
    public record Race(DirectiveComposer composer, DirectiveContext context) implements Decision {
    }

    /**
     * Where a race writes what it decided, each in its own short transaction
     * under the session's row lock. Each returns false when the race is no
     * longer the one the session waits for (a newer expert turn, a pause, a
     * close, a withdrawal): the race then stops and abandons the model call.
     */
    public interface Landing {

        /** HOLD, provisional: the directive pending stays pending. */
        boolean hold(Directive hold, Map<String, Object> composition);

        /** A piece of {@code say.intent} as the model writes it ({@code directive.delta}). */
        boolean delta(String piece);

        /** The directive, composed or the fallback; the pending directive is settled. */
        boolean land(Directive directive, Map<String, Object> composition);
    }

    private final ObjectProvider<DirectiveComposer> composers;
    private final DirectedProperties properties;
    private final DirectedMetrics metrics;
    private volatile ActorSystem<DirectiveRace.Guardian> system;

    public DirectiveIssuer(ObjectProvider<DirectiveComposer> composers, DirectedProperties properties,
                           DirectedMetrics metrics) {
        this.composers = composers;
        this.properties = properties;
        this.metrics = metrics;
    }

    /** Which composer writes this directive, and whether it is decided now or raced. */
    public Decision decide(DirectiveContext context) {
        var composer = composers.orderedStream().filter(DirectiveComposer::available).findFirst().orElse(null);
        if (composer == null) {
            return new Now(context.fallback());
        }
        if (!composer.deterministic()) {
            return new Race(composer, context);
        }
        try {
            var composed = composer.compose(context).toCompletableFuture().getNow(null);
            if (composed == null || composed == context.fallback()) {
                return new Now(context.fallback());
            }
            check(composed, context);
            return new Now(composed);
        } catch (ComposeRefusedException refused) {
            log.info("Composer {} wrote a directive for {} that may not be sent ({}: {}); the deterministic directive is sent.",
                    composer.name(), context.sessionPublicId(), refused.code(), refused.getMessage());
            metrics.fallback(refused.code());
            return new Now(context.fallback());
        } catch (RuntimeException failed) {
            log.warn("Composer {} failed for {}: {}; the deterministic directive is sent.", composer.name(),
                    context.sessionPublicId(), failed.getMessage());
            metrics.fallback(ComposeRefusedException.MODEL_FAILED);
            return new Now(context.fallback());
        }
    }

    /** PR-B's entry: the directive decided now; a race is never waited for here, its fallback is sent. */
    public Directive issue(DirectiveContext context) {
        return decide(context) instanceof Now now ? now.directive() : context.fallback();
    }

    /** The directive schema and the guard (§8.3); throws {@link ComposeRefusedException} when it may not be sent. */
    void check(Directive composed, DirectiveContext context) {
        DirectiveSchema.check(composed, context);
    }

    /**
     * Starts the race for a pending directive. Returns at once: a {@code tell}.
     *
     * @param token         the pending directive's token, which every landing checks
     * @param hold          the HOLD to send at the first-byte budget
     * @param receivedNanos {@link System#nanoTime()} when the expert's final utterance was received
     */
    public void race(Race race, String token, Directive hold, long receivedNanos, Landing landing) {
        system().tell(new DirectiveRace.Start(new DirectiveRace.Spec(race, token, hold, receivedNanos,
                properties.holdAfter(), properties.fallbackAfter(), landing, this, metrics)));
    }

    /** Runs work off the directive's path, on the race dispatcher (§9.4: proposals "never on the directive's path"). */
    public void offTheDirectivePath(String name, Runnable work) {
        system().tell(new DirectiveRace.Job(name, work));
    }

    private ActorSystem<DirectiveRace.Guardian> system() {
        var s = system;
        if (s == null) {
            synchronized (this) {
                s = system;
                if (s == null) {
                    s = ActorSystem.create(DirectiveRace.guardian(), "edrak-directives",
                            config(properties.composer().threads()));
                    system = s;
                }
            }
        }
        return s;
    }

    /** The application's configuration plus the race dispatcher. */
    static Config config(int threads) {
        return ConfigFactory.parseString("""
                %s {
                  type = Dispatcher
                  executor = "thread-pool-executor"
                  thread-pool-executor { fixed-pool-size = %d }
                  throughput = 1
                }
                """.formatted(DISPATCHER, Math.max(2, threads))).withFallback(ConfigFactory.load());
    }

    @Override
    public void destroy() {
        var s = system;
        if (s != null) {
            s.terminate();
        }
    }
}
