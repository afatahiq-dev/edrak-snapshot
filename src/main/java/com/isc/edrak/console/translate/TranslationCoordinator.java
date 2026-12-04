package com.isc.edrak.console.translate;

import org.apache.pekko.actor.typed.ActorRef;
import org.apache.pekko.actor.typed.Behavior;
import org.apache.pekko.actor.typed.javadsl.AbstractBehavior;
import org.apache.pekko.actor.typed.javadsl.ActorContext;
import org.apache.pekko.actor.typed.javadsl.Behaviors;
import org.apache.pekko.actor.typed.javadsl.Receive;
import org.apache.pekko.actor.typed.javadsl.TimerScheduler;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BiFunction;

/**
 * One queue of sentences waiting to be rendered in a language, held by an
 * actor so that what is concurrent outside becomes deliberate inside.
 *
 * <p>Three costs came from doing this per HTTP request. Two pages open at
 * once asked for the same untranslated sentence and it was rendered twice.
 * Three small batches went as three calls to the model when forty sentences
 * fit in one. And nothing bounded how many calls were in flight, so a burst
 * queued at the connection instead of at the door, where it can be seen.
 *
 * <p>So: every caller's missing sentences arrive here as one message. A
 * sentence already in flight is attached to, never asked twice. What is new
 * waits a few milliseconds for company, then goes as a full batch. At most a
 * few batches run at once; the rest wait their turn in the mailbox, which is
 * the only place waiting is honest.
 *
 * <p>The rendering itself is unchanged and not this actor's business: it is
 * handed in as a function and run off the actor's thread, its answer piped
 * back as a message. The actor holds the queue, never the model.
 */
public final class TranslationCoordinator extends AbstractBehavior<TranslationCoordinator.Command> {

    public sealed interface Command permits Need, Flush, BatchDone {
    }

    /**
     * What one caller still lacks: source hash → sentence, in the language
     * asked. The reply carries a translation for every hash that could be
     * rendered; a hash that could not is simply absent, and the caller keeps
     * its English, exactly as before.
     */
    public record Need(String lang, Map<String, String> byHash, ActorRef<Rendered> replyTo) implements Command {
    }

    /** The answer to one {@link Need}: it goes to the caller, never back into this mailbox. */
    public record Rendered(Map<String, String> byHash) {
    }

    private record Flush(String lang) implements Command {
    }

    private record BatchDone(String lang, Set<String> asked, Map<String, String> rendered) implements Command {
    }

    /** One sentence waiting, and everyone who is waiting for it. */
    private record Waiting(String text, List<ActorRef<Rendered>> callers) {
    }

    /** What one language has in hand. */
    private static final class Queue {
        final LinkedHashMap<String, Waiting> pending = new LinkedHashMap<>();
        final Map<String, List<ActorRef<Rendered>>> inFlight = new HashMap<>();
        /** Every caller's collected answers, until all of its sentences are in. */
        final Map<ActorRef<Rendered>, Map<String, String>> collected = new HashMap<>();
        final Map<ActorRef<Rendered>, Set<String>> owed = new HashMap<>();
        int running;
        boolean flushScheduled;
    }

    private final TimerScheduler<Command> timers;
    private final BiFunction<Map<String, String>, String, Map<String, String>> render;
    /** Where a rendering runs: its own threads, never the actor's and never the common pool — it blocks for seconds. */
    private final Executor on;
    private final int maxItems;
    private final int maxChars;
    private final int maxConcurrentBatches;
    private final Duration linger;
    private final Map<String, Queue> byLang = new HashMap<>();

    public static Behavior<Command> create(BiFunction<Map<String, String>, String, Map<String, String>> render,
                                           Executor on, int maxItems, int maxChars, int maxConcurrentBatches, Duration linger) {
        return Behaviors.setup(ctx -> Behaviors.withTimers(timers ->
                new TranslationCoordinator(ctx, timers, render, on, maxItems, maxChars, maxConcurrentBatches, linger)));
    }

    private TranslationCoordinator(ActorContext<Command> ctx, TimerScheduler<Command> timers,
                                   BiFunction<Map<String, String>, String, Map<String, String>> render, Executor on,
                                   int maxItems, int maxChars, int maxConcurrentBatches, Duration linger) {
        super(ctx);
        this.timers = timers;
        this.render = render;
        this.on = on;
        this.maxItems = maxItems;
        this.maxChars = maxChars;
        this.maxConcurrentBatches = maxConcurrentBatches;
        this.linger = linger;
    }

    @Override
    public Receive<Command> createReceive() {
        return newReceiveBuilder()
                .onMessage(Need.class, this::onNeed)
                .onMessage(Flush.class, this::onFlush)
                .onMessage(BatchDone.class, this::onDone)
                .build();
    }

    private Behavior<Command> onNeed(Need need) {
        var q = byLang.computeIfAbsent(need.lang(), any -> new Queue());
        var owed = new HashSet<String>();
        for (var e : need.byHash().entrySet()) {
            var hash = e.getKey();
            owed.add(hash);
            var flying = q.inFlight.get(hash);
            if (flying != null) {
                flying.add(need.replyTo());          // someone is already asking; wait for that answer
                continue;
            }
            var waiting = q.pending.get(hash);
            if (waiting != null) {
                waiting.callers().add(need.replyTo()); // already queued; one rendering serves both
                continue;
            }
            var callers = new ArrayList<ActorRef<Rendered>>();
            callers.add(need.replyTo());
            q.pending.put(hash, new Waiting(e.getValue(), callers));
        }
        if (owed.isEmpty()) {
            need.replyTo().tell(new Rendered(Map.of()));
            return this;
        }
        q.owed.put(need.replyTo(), owed);
        q.collected.put(need.replyTo(), new HashMap<>());
        // A full batch goes at once; a partial one waits a moment for company.
        if (q.pending.size() >= maxItems) {
            flush(need.lang(), q);
        } else if (!q.flushScheduled) {
            q.flushScheduled = true;
            timers.startSingleTimer("flush-" + need.lang(), new Flush(need.lang()), linger);
        }
        return this;
    }

    private Behavior<Command> onFlush(Flush flush) {
        var q = byLang.get(flush.lang());
        if (q != null) {
            q.flushScheduled = false;
            flush(flush.lang(), q);
        }
        return this;
    }

    /** Send as many full batches as the limit allows; what is left waits for a batch to come back. */
    private void flush(String lang, Queue q) {
        while (q.running < maxConcurrentBatches && !q.pending.isEmpty()) {
            var batch = new LinkedHashMap<String, String>();
            var chars = 0;
            var it = q.pending.entrySet().iterator();
            while (it.hasNext() && batch.size() < maxItems) {
                var e = it.next();
                var length = e.getValue().text().length();
                if (!batch.isEmpty() && chars + length > maxChars) {
                    break;
                }
                batch.put(e.getKey(), e.getValue().text());
                chars += length;
                q.inFlight.put(e.getKey(), new ArrayList<>(e.getValue().callers()));
                it.remove();
            }
            if (batch.isEmpty()) {
                return;
            }
            q.running++;
            var asked = Set.copyOf(batch.keySet());
            getContext().pipeToSelf(
                    CompletableFuture.supplyAsync(() -> render.apply(batch, lang), on),
                    (rendered, failure) -> new BatchDone(lang, asked,
                            failure != null || rendered == null ? Map.of() : rendered));
        }
    }

    private Behavior<Command> onDone(BatchDone done) {
        var q = byLang.get(done.lang());
        if (q == null) {
            return this;
        }
        q.running--;
        for (var hash : done.asked()) {
            var callers = q.inFlight.remove(hash);
            if (callers == null) {
                continue;
            }
            var translation = done.rendered().get(hash);
            for (var caller : callers) {
                var collected = q.collected.get(caller);
                var owed = q.owed.get(caller);
                if (collected == null || owed == null) {
                    continue;
                }
                if (translation != null) {
                    collected.put(hash, translation);
                }
                owed.remove(hash);
                if (owed.isEmpty()) {
                    caller.tell(new Rendered(Map.copyOf(collected)));
                    q.collected.remove(caller);
                    q.owed.remove(caller);
                }
            }
        }
        flush(done.lang(), q);
        if (q.pending.isEmpty() && q.inFlight.isEmpty() && q.running == 0) {
            byLang.remove(done.lang());   // nothing waiting in this language; keep no state about it
        }
        return this;
    }
}
