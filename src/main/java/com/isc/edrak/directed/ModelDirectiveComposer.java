package com.isc.edrak.directed;

import com.isc.edrak.constitution.OperatingConstitution;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * The conversation model as the directive's author (BAIP-001 §8.3; ADR-048,
 * ADR-056).
 *
 * <p>It writes through {@link DirectiveModel}, a port the core owns and the
 * console implements over the conversation model the console chat speaks
 * through (ADR-045/047): whichever provider and model a person chose there
 * writes directives too. EdrakQi composes the context
 * ({@link DirectivePrompt}); the model returns one JSON object; the answer is
 * read strictly ({@link DirectiveSchema#read}) and checked against the schema
 * and the guard ({@link DirectiveSchema#check}) before {@link DirectiveIssuer}
 * may send it. Anything else is a {@link ComposeRefusedException}, and the
 * deterministic directive is sent instead.
 *
 * <p>The model call runs on this composer's own fixed pool, never on a request
 * thread, never on the caller's: {@link #compose} returns at once. A full pool
 * and queue refuses at once ({@code COMPOSER_BUSY}), so nobody waits for a
 * thread. Cancelling the returned stage interrupts the call.
 *
 * <p>Inert unless switched on and a conversation model is configured; then
 * {@link #available()} is false and the deterministic composer is consulted.
 */
@Component
@Order(100)
public class ModelDirectiveComposer implements DirectiveComposer, DisposableBean {

    public static final String NAME = "conversation-model";

    private static final Logger log = LoggerFactory.getLogger(ModelDirectiveComposer.class);

    private final ObjectProvider<DirectiveModel> models;
    private final ObjectProvider<OperatingConstitution> constitution;
    private final DirectedProperties properties;
    private final ObjectMapper json;
    private final ThreadPoolExecutor pool;

    /** C-10: the ceiling the conversation model is held to. Null in a unit test: ISC's own model answers. */
    private com.isc.edrak.common.ModelCeiling ceiling;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setCeiling(com.isc.edrak.common.ModelCeiling ceiling) {
        this.ceiling = ceiling;
    }

    public ModelDirectiveComposer(ObjectProvider<DirectiveModel> models,
                                  ObjectProvider<OperatingConstitution> constitution, DirectedProperties properties,
                                  ObjectMapper json) {
        this.models = models;
        this.constitution = constitution;
        this.properties = properties;
        this.json = json;
        var composer = properties.composer();
        var n = new AtomicInteger();
        this.pool = new ThreadPoolExecutor(composer.threads(), composer.threads(), 60, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(Math.max(1, composer.queue())), r -> {
                    var t = new Thread(r, "edrak-directive-model-" + n.incrementAndGet());
                    t.setDaemon(true);
                    return t;
                }, new ThreadPoolExecutor.AbortPolicy());
        this.pool.allowCoreThreadTimeOut(true);
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public boolean deterministic() {
        return false;
    }

    @Override
    public boolean available() {
        if (!properties.composer().enabled()) {
            return false;
        }
        var model = models.getIfAvailable();
        return model != null && model.configured();
    }

    @Override
    public CompletionStage<Directive> compose(DirectiveContext context) {
        return compose(context, piece -> { });
    }

    @Override
    public CompletionStage<Directive> compose(DirectiveContext context, Consumer<String> intentDeltas) {
        var task = new FutureTask<>(() -> composeNow(context, intentDeltas));
        var result = new CompletableFuture<Directive>() {
            @Override
            public boolean cancel(boolean mayInterruptIfRunning) {
                task.cancel(true);
                return super.cancel(mayInterruptIfRunning);
            }
        };
        try {
            pool.execute(() -> {
                task.run();
                if (task.isCancelled()) {
                    return;
                }
                try {
                    result.complete(task.get());
                } catch (java.util.concurrent.ExecutionException failed) {
                    result.completeExceptionally(failed.getCause());
                } catch (InterruptedException | java.util.concurrent.CancellationException gone) {
                    result.cancel(false);
                }
            });
        } catch (RejectedExecutionException full) {
            result.completeExceptionally(new ComposeRefusedException(ComposeRefusedException.COMPOSER_BUSY,
                    "every directive model thread is busy and " + properties.composer().queue() + " are waiting"));
        }
        return result;
    }

    /** One model round, on a pool thread. Blocking by design: that is what the pool is for. */
    Directive composeNow(DirectiveContext asked, Consumer<String> intentDeltas) {
        var model = models.getIfAvailable();
        if (model == null || !model.configured()) {
            throw new ComposeRefusedException(ComposeRefusedException.MODEL_UNAVAILABLE, "no conversation model is configured");
        }
        // C-10: the expert's words and the map are held to the objective's ceiling; a model outside ISC is held to its
        // own. An objective above that is not composed by it: the deterministic fallback answers instead.
        var objectiveCeiling = asked.objective() == null ? null : asked.objective().getClassificationCeiling();
        if (ceiling != null && !ceiling.admits(objectiveCeiling)) {
            throw new ComposeRefusedException(ComposeRefusedException.ABOVE_CEILING, "the objective's ceiling ("
                    + objectiveCeiling + ") is above " + ceiling.outside() + ", the ceiling for a model outside ISC");
        }
        var ctx = held(asked, ceiling);
        var eoc = constitution.getIfAvailable() == null ? null : constitution.getObject().current().orElse(null);
        var prompt = DirectivePrompt.context(ctx, eoc, json);
        var allowed = new java.util.HashSet<>(ctx.allowedMoves());
        allowed.retainAll(DirectiveSchema.COMPOSABLE);
        var intent = new IntentStream(allowed, intentDeltas, written -> unsafeToStream(written, ctx));
        String text;
        try {
            text = model.write(DirectivePrompt.SYSTEM, prompt, properties.composer().maxTokens(), intent::feed);
        } catch (ComposeRefusedException refused) {
            throw refused;
        } catch (RuntimeException failed) {
            if (Thread.currentThread().isInterrupted()) {
                throw new ComposeRefusedException(ComposeRefusedException.TIMEOUT, "abandoned at the fallback budget");
            }
            throw new ComposeRefusedException(ComposeRefusedException.MODEL_FAILED,
                    failed.getClass().getSimpleName() + ": " + DirectiveSchema.clip(failed.getMessage(), 200));
        }
        intent.finish();
        Map<String, Object> parsed;
        try {
            @SuppressWarnings("unchecked")
            var read = (Map<String, Object>) json.readValue(DirectiveSchema.objectIn(text), Map.class);
            parsed = read;
        } catch (ComposeRefusedException refused) {
            throw refused;
        } catch (RuntimeException unreadable) {
            throw new ComposeRefusedException(ComposeRefusedException.MALFORMED, "the answer is not one JSON object: "
                    + DirectiveSchema.clip(unreadable.getMessage(), 160));
        }
        var directive = DirectiveSchema.read(parsed, ctx, NAME);
        DirectiveSchema.check(directive, ctx);
        log.debug("{}: {} composed {} for {}", ctx.sessionPublicId(), model.provider(), directive.move(), ctx.inReplyTo());
        return directive;
    }

    /** What a map name a model outside ISC may not see is replaced with. */
    static final String WITHHELD = "(withheld: marked confidential)";

    /**
     * C-10 (the owner, 10 December 2026): the names on a directed session's map carry no classification of their own.
     * They are the expert's words, so under a model outside ISC they are judged as a person's words are, by their
     * confidentiality marker. A recent expert turn so marked is not composed from at all: the deterministic fallback
     * answers it. A marked name on the map, or in what a GROUND may cite, is withheld from the model, and the grounding
     * entry with it, so the model can neither read nor cite it. Under ISC's own model nothing is withheld.
     */
    static DirectiveContext held(DirectiveContext ctx, com.isc.edrak.common.ModelCeiling ceiling) {
        if (ceiling == null || ceiling.now() == null) {
            return ctx;
        }
        for (var turn : ctx.recentExpertTurns()) {
            if (!ceiling.admitsWords(turn.text())) {
                throw new ComposeRefusedException(ComposeRefusedException.ABOVE_CEILING, "the expert's turn "
                        + turn.turnRef() + " is marked confidential, above " + ceiling.outside()
                        + ", the ceiling for a model outside ISC");
            }
        }
        var grounding = ctx.grounding().stream()
                .filter(g -> ceiling.admitsWords(g.get("what") == null ? null : String.valueOf(g.get("what"))))
                .toList();
        @SuppressWarnings("unchecked")
        var map = ctx.map() == null ? null : (Map<String, Object>) withheld(ctx.map(), ceiling);
        return new DirectiveContext(ctx.sessionPublicId(), ctx.objective(), ctx.eocRef(), map, ctx.verdicts(),
                ctx.guard(), ctx.step(), ctx.component(), ctx.inReplyTo(), ctx.recentExpertTurns(), ctx.fallback(),
                ctx.allowedMoves(), grounding, ctx.suggestions(), ctx.expertTurnsSinceSuggestion());
    }

    /** A copy of this map value with every marked string replaced; keys, refs and standings are EdrakQi's and kept. */
    private static Object withheld(Object value, com.isc.edrak.common.ModelCeiling ceiling) {
        if (value instanceof Map<?, ?> m) {
            var out = new java.util.LinkedHashMap<String, Object>();
            m.forEach((k, v) -> out.put(String.valueOf(k), withheld(v, ceiling)));
            return out;
        }
        if (value instanceof java.util.Collection<?> c) {
            return c.stream().map(v -> withheld(v, ceiling)).toList();
        }
        if (value instanceof String s && !ceiling.admitsWords(s)) {
            return WITHHELD;
        }
        return value;
    }

    /** The guard's cheap checks on an intent still being written: nothing is streamed that the final check would refuse for these. */
    private static boolean unsafeToStream(String written, DirectiveContext ctx) {
        for (var turn : ctx.recentExpertTurns()) {
            if (Phrases.firstIn(turn.text(), Phrases.INSTRUCTION_MARKERS) != null
                    || DirectiveSchema.sharedRun(turn.text(), written, DirectiveSchema.ECHO_WORDS) != null) {
                return true;
            }
        }
        return Phrases.firstIn(written, Phrases.CONFIDENTIAL_MARKERS) != null
                || Phrases.termIn(written, ctx.objective().getOutOfScope()) != null;
    }

    /** The provider and model writing directives now, for the {@code composition} record. */
    @Override
    public Map<String, Object> provenance() {
        var model = models.getIfAvailable();
        if (model == null) {
            return Map.of("composer", NAME);
        }
        return Map.of("composer", NAME, "provider", String.valueOf(model.provider()),
                "model", String.valueOf(model.modelName()));
    }

    @Override
    public void destroy() {
        pool.shutdownNow();
    }
}
