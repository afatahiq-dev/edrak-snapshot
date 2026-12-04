package com.isc.edrak.directed;

import org.apache.pekko.actor.typed.Behavior;
import org.apache.pekko.actor.typed.DispatcherSelector;
import org.apache.pekko.actor.typed.javadsl.AbstractBehavior;
import org.apache.pekko.actor.typed.javadsl.ActorContext;
import org.apache.pekko.actor.typed.javadsl.Behaviors;
import org.apache.pekko.actor.typed.javadsl.Receive;
import org.apache.pekko.actor.typed.javadsl.TimerScheduler;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * One pending directive, raced against the clock (D-5; ADR-056).
 *
 * <p>Started after the turn's transaction commits, one actor per pending
 * directive, on the issuer's own dispatcher. From the moment the expert's final
 * utterance was received it holds two timers:
 * <ul>
 *   <li><b>HOLD</b> at {@code holdAfter} (0.8 s): if nothing has reached the
 *       agent yet (no delta, no directive), the deterministic HOLD is sent.</li>
 *   <li><b>Fallback</b> at {@code fallbackAfter} (6.0 s): if the composed
 *       directive has not landed, the agenda step's deterministic directive is
 *       sent and the composer's work is cancelled; an answer that arrives later
 *       is discarded.</li>
 * </ul>
 * Messages are handled one at a time, so a HOLD, a delta, the composed answer
 * and the deadline never cross: whichever comes first decides. Each landing is
 * its own short transaction that checks the session still waits for this very
 * directive; when it does not, the race stops and abandons the composer.
 */
final class DirectiveRace extends AbstractBehavior<DirectiveRace.Command> {

    /** What the guardian is told: start one race, or run one piece of work off the directive's path. */
    sealed interface Guardian permits Start, Job {
    }

    record Start(Spec spec) implements Guardian {
    }

    /** Work that must never delay a directive (a proposal on the record, §9.4): run once on the dispatcher. */
    record Job(String name, Runnable work) implements Guardian {
    }

    sealed interface Command permits Hold, Deadline, Delta, Done {
    }

    record Hold() implements Command {
    }

    record Deadline() implements Command {
    }

    record Delta(String piece) implements Command {
    }

    record Done(Directive directive, Throwable failure) implements Command {
    }

    record Spec(DirectiveIssuer.Race race, String token, Directive hold, long receivedNanos, Duration holdAfter,
                Duration fallbackAfter, DirectiveIssuer.Landing landing, DirectiveIssuer issuer,
                DirectedMetrics metrics) {
    }

    /** The guardian spawns one race per Start, on the race dispatcher, and keeps nothing. */
    static Behavior<Guardian> guardian() {
        return Behaviors.setup(ctx -> Behaviors.receive(Guardian.class)
                .onMessage(Start.class, start -> {
                    ctx.spawn(create(start.spec()), "race-" + start.spec().token(),
                            DispatcherSelector.fromConfig(DirectiveIssuer.DISPATCHER));
                    return Behaviors.same();
                })
                .onMessage(Job.class, job -> {
                    ctx.spawnAnonymous(job(job), DispatcherSelector.fromConfig(DirectiveIssuer.DISPATCHER));
                    return Behaviors.same();
                })
                .build());
    }

    private record RunJob() {
    }

    /** One job: run it, log a failure, stop. A crash never reaches the guardian. */
    private static Behavior<RunJob> job(Job job) {
        return Behaviors.setup(ctx -> {
            ctx.getSelf().tell(new RunJob());
            return Behaviors.receive(RunJob.class).onMessage(RunJob.class, m -> {
                try {
                    job.work().run();
                } catch (RuntimeException failure) {
                    ctx.getLog().warn("{} could not be done: {}", job.name(),
                            failure.getClass().getSimpleName() + ": " + failure.getMessage());
                }
                return Behaviors.stopped();
            }).build();
        });
    }

    static Behavior<Command> create(Spec spec) {
        return Behaviors.setup(ctx -> Behaviors.withTimers(timers -> new DirectiveRace(ctx, timers, spec)));
    }

    private final Spec spec;
    private final CompletableFuture<Directive> work;
    private boolean started;
    private boolean done;
    private boolean holdSent;

    private DirectiveRace(ActorContext<Command> ctx, TimerScheduler<Command> timers, Spec spec) {
        super(ctx);
        this.spec = spec;
        var elapsed = sinceReceived();
        timers.startSingleTimer("hold", new Hold(), positive(spec.holdAfter().minus(elapsed)));
        timers.startSingleTimer("deadline", new Deadline(), positive(spec.fallbackAfter().minus(elapsed)));
        var self = ctx.getSelf();
        CompletableFuture<Directive> stage;
        try {
            stage = spec.race().composer().compose(spec.race().context(), piece -> self.tell(new Delta(piece)))
                    .toCompletableFuture();
        } catch (RuntimeException refused) {
            stage = CompletableFuture.failedFuture(refused);
        }
        this.work = stage;
        stage.whenComplete((d, failure) -> self.tell(new Done(d, failure)));
    }

    @Override
    public Receive<Command> createReceive() {
        return newReceiveBuilder()
                .onMessage(Delta.class, this::onDelta)
                .onMessage(Hold.class, this::onHold)
                .onMessage(Done.class, this::onDone)
                .onMessage(Deadline.class, this::onDeadline)
                .build();
    }

    private Behavior<Command> onDelta(Delta m) {
        if (done) {
            return this;
        }
        if (!spec.landing().delta(m.piece())) {
            return abandon();
        }
        firstByte("delta");
        return this;
    }

    private Behavior<Command> onHold(Hold m) {
        if (done || started) {
            return this;
        }
        var composition = composition("HOLD", null, null);
        if (!spec.landing().hold(spec.hold(), composition)) {
            return abandon();
        }
        holdSent = true;
        spec.metrics().hold();
        firstByte("hold");
        return this;
    }

    private Behavior<Command> onDone(Done m) {
        if (done) {
            return this;
        }
        var failure = m.failure() instanceof CompletionException c && c.getCause() != null ? c.getCause() : m.failure();
        if (failure instanceof CancellationException) {
            return this; // cancelled by this race; the deadline has already spoken
        }
        if (failure != null) {
            var code = failure instanceof ComposeRefusedException r ? r.code() : ComposeRefusedException.MODEL_FAILED;
            return fallback(code, failure.getMessage());
        }
        try {
            spec.issuer().check(m.directive(), spec.race().context());
        } catch (ComposeRefusedException refused) {
            return fallback(refused.code(), refused.getMessage());
        }
        return land(m.directive(), composition("COMPOSED", null, null));
    }

    private Behavior<Command> onDeadline(Deadline m) {
        if (done) {
            return this;
        }
        work.cancel(true);
        return fallback(ComposeRefusedException.TIMEOUT, "the composed directive was not complete within "
                + spec.fallbackAfter().toMillis() + " ms of the expert's final utterance; the model call was abandoned");
    }

    private Behavior<Command> fallback(String code, String detail) {
        spec.metrics().fallback(code);
        getContext().getLog().info("{}: directive for {} falls back ({}: {})", spec.race().context().sessionPublicId(),
                spec.race().context().inReplyTo(), code, detail);
        return land(spec.race().context().fallback(), composition("FALLBACK", code, detail));
    }

    private Behavior<Command> land(Directive directive, Map<String, Object> composition) {
        done = true;
        work.cancel(true);
        var landed = spec.landing().land(directive, composition);
        if (landed) {
            firstByte("directive");
            spec.metrics().directiveLatency("complete", String.valueOf(composition.get("outcome")), sinceReceived());
        }
        return Behaviors.stopped();
    }

    private Behavior<Command> abandon() {
        done = true;
        work.cancel(true);
        return Behaviors.stopped();
    }

    private void firstByte(String what) {
        if (!started) {
            started = true;
            spec.metrics().directiveLatency("first_byte", what, sinceReceived());
        }
    }

    private Map<String, Object> composition(String outcome, String reason, String detail) {
        var out = new LinkedHashMap<String, Object>(spec.race().composer().provenance());
        out.put("outcome", outcome);
        if (reason != null) {
            out.put("reason", reason);
            out.put("detail", DirectiveSchema.clip(detail, 300));
        }
        out.put("elapsedMillis", sinceReceived().toMillis());
        out.put("holdSent", holdSent || outcome.equals("HOLD"));
        out.put("budget", Map.of("holdAfterMillis", spec.holdAfter().toMillis(),
                "fallbackAfterMillis", spec.fallbackAfter().toMillis()));
        return out;
    }

    private Duration sinceReceived() {
        return Duration.ofNanos(System.nanoTime() - spec.receivedNanos());
    }

    private static Duration positive(Duration d) {
        return d.isNegative() ? Duration.ZERO : d;
    }
}
