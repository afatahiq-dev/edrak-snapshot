package com.isc.edrak.console.translate;

import org.apache.pekko.actor.typed.ActorSystem;
import org.apache.pekko.actor.typed.javadsl.AskPattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.function.BiFunction;

/**
 * The door to {@link TranslationCoordinator}: a plain call in, an actor's
 * discipline behind it.
 *
 * <p>The rendering function is handed in by the console's translation service
 * on first use, so this holds no opinion about how a sentence is rendered —
 * only about how many renderings may be in flight, and that nobody renders
 * the same sentence twice at the same moment.
 *
 * <p>A queue that cannot answer in time is not allowed to become the outage:
 * the caller is told nothing was rendered and falls back to doing it itself,
 * exactly as before this existed.
 */
@Component
public class TranslationQueue implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(TranslationQueue.class);

    /** As before: a batch is at most forty sentences, or six thousand characters. */
    static final int MAX_ITEMS = 40;
    static final int MAX_CHARS = 6_000;
    /** Three renderings at once: enough for a page's burst, few enough to be kind to the model. */
    static final int MAX_CONCURRENT = 3;
    /** How long a partial batch waits for company. Long enough to gather a page, short enough not to be felt. */
    static final Duration LINGER = Duration.ofMillis(25);
    /** A whole page of fresh sentences takes a few seconds on the slowest model we have measured. */
    static final Duration PATIENCE = Duration.ofSeconds(90);

    /**
     * One actor system, made once. It was made with {@code updateAndGet},
     * whose function is retried under contention — and a function that
     * creates an actor system must never be retried: three were started by
     * the first burst and two were left running with nobody to talk to.
     */
    private volatile ActorSystem<TranslationCoordinator.Command> system;
    /**
     * The threads a rendering blocks on: as many as may run at once, and no
     * more. Not the common pool — a handful of multi-second HTTP calls there
     * starves everything else that uses it.
     */
    private final java.util.concurrent.ExecutorService renderers =
            java.util.concurrent.Executors.newFixedThreadPool(MAX_CONCURRENT, runnable -> {
                var thread = new Thread(runnable, "translation-render");
                thread.setDaemon(true);
                return thread;
            });

    /**
     * Render these sentences, sharing the work with whoever else is asking.
     *
     * @param byHash source hash → sentence, only those not already known
     * @param render how to render one batch — the console's own translator
     * @return what could be rendered; a hash that could not is absent
     */
    public Map<String, String> render(String lang, Map<String, String> byHash,
                                      BiFunction<Map<String, String>, String, Map<String, String>> render) {
        if (byHash == null || byHash.isEmpty()) {
            return Map.of();
        }
        var actors = system;
        if (actors == null) {
            synchronized (this) {
                if (system == null) {
                    system = ActorSystem.create(
                            TranslationCoordinator.create(render, renderers, MAX_ITEMS, MAX_CHARS, MAX_CONCURRENT, LINGER),
                            "edrak-translation");
                }
                actors = system;
            }
        }
        try {
            var answer = AskPattern.<TranslationCoordinator.Command, TranslationCoordinator.Rendered>ask(
                    actors,
                    replyTo -> new TranslationCoordinator.Need(lang, byHash, replyTo),
                    PATIENCE, actors.scheduler()).toCompletableFuture().join();
            return answer.byHash();
        } catch (RuntimeException failure) {
            log.warn("The translation queue did not answer for {} sentence(s): {}", byHash.size(), failure.getMessage());
            return Map.of();
        }
    }

    @Override
    public void destroy() {
        ActorSystem<TranslationCoordinator.Command> actors;
        synchronized (this) {
            actors = system;
            system = null;
        }
        if (actors != null) {
            actors.terminate();
        }
        renderers.shutdownNow();
    }
}
