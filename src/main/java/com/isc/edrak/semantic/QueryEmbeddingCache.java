package com.isc.edrak.semantic;

import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.security.core.context.SecurityContextHolder;

import java.lang.ref.WeakReference;
import java.time.Duration;
import java.util.Comparator;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * One question, one provider call: a short-lived cache in front of
 * {@link EmbeddingModel#embedQuery}.
 *
 * <h2>Why it exists</h2>
 * <p>One recall asks the encoder the same question more than once. The
 * knowledge arm embeds the normalised question; the experience arm embeds the
 * very same string for its semantic neighbours; MCP's {@code get_constraints}
 * can recall twice; a session intervention may embed it again. Against the
 * in-boundary BGE-M3 service each call was a few milliseconds and the
 * repetition was invisible. Against a managed provider each call is a
 * round-trip of hundreds of milliseconds, and the repetition alone put recall
 * at 1.4–2.5 s against a p95 budget of 3 s. The vector is a pure function of
 * (profile, text) — {@link EmbeddingModel} requires that — so asking twice
 * buys nothing.
 *
 * <h2>What it does, and does not, do</h2>
 * <ul>
 *   <li>Only {@code embedQuery} is cached. {@code embedDocument} always reaches
 *       the delegate: projection must embed exactly what it is given, the texts
 *       are large and rarely repeated, and a rebuild is the operation that must
 *       never be served from memory.</li>
 *   <li>The key is the caller, the profile's
 *       {@link EmbeddingProfile#semanticProfileId()} and the exact text.
 *       Semantic, not projection-compatibility, identity: query semantics
 *       change the query vector while leaving the index alone, so a
 *       projection-compatible key would hand back a vector made under the
 *       previous prefix. The caller is the authenticated principal on the
 *       asking thread — see <em>Security</em> for why.</li>
 *   <li>Concurrent identical misses make one provider call: the first caller
 *       installs a future, the rest wait on it — for a bounded time, after
 *       which a waiter fails rather than queueing behind a call that never
 *       returns. There is no global lock: the map is concurrent and only the
 *       call itself is waited on.</li>
 *   <li>A failure is never kept, whatever was thrown — a checked exception
 *       smuggled past the compiler included, since an entry left in flight
 *       would hold every later ask of that text. Callers already waiting on
 *       that one call share its failure (they asked the same question of the
 *       same outage); the next caller asks the provider again.</li>
 *   <li>A vector that is not the profile's width or holds a non-finite value is
 *       returned to whoever asked, unchanged, and not kept. The adapter below
 *       already refuses a wrong width; this is the second lock on the same
 *       door, so that a defect there cannot become a minute of wrong
 *       answers.</li>
 *   <li>Every caller gets an array of its own. The first caller gets the
 *       delegate's array; the cache holds a copy, and every hit is a fresh copy
 *       of that. A caller that mutated its vector cannot reach the next
 *       caller's, and geometry capture, which joins a search to its embedding
 *       by array identity, sees a distinct array per ask.</li>
 *   <li>Blank text passes straight through: the adapter answers it without a
 *       provider call already.</li>
 * </ul>
 *
 * <h2>Security</h2>
 * <p>Query texts are governed enterprise text. They are held here in memory
 * only, as map keys, for at most the configured number of entries and for not
 * much longer than the TTL: every miss sweeps out what has expired, and a
 * background sweep does the same every quarter-TTL on a node that has gone
 * quiet, so a question is gone within about 1.25 TTL of being asked even if
 * nothing is ever asked again. They are never logged, never written to disk,
 * and never used as a metric name or tag — the counters say how many hits and
 * misses, not of what. Nothing outside this object can enumerate the keys.
 *
 * <p><strong>No cross-caller timing oracle.</strong> A shared key would let a
 * caller learn, from a fast answer, that somebody else asked exactly that
 * question within the TTL. The key is therefore scoped by the authenticated
 * principal on the asking thread ({@code Authentication#getName()}, the token
 * subject). The saving this cache exists for is untouched by that: recall runs
 * both arms on the request thread under one principal, and MCP's second recall
 * and a session's intervention are the same caller again. What is lost is
 * reuse between two different people asking an identical question within the
 * TTL, which was never the point. Work with no authenticated principal — a
 * rebuild, a scheduled job, a test — shares one unscoped partition that no
 * outside caller's request lands in. The residual is a caller timing their own
 * earlier questions, which tells them nothing they did not know.
 *
 * <h2>The semantic circuit breaker sees hits as successes — accepted</h2>
 * <p>Recall's breaker brackets embed-then-search and records the pair's
 * outcome. A hit is answered without the provider, so while the provider is
 * down a half-open probe whose question is cached can succeed and close the
 * breaker, and hits reset the consecutive-failure count. This is accepted
 * rather than fixed here. The breaker exists to stop callers paying a frozen
 * <em>index's</em> timeout — the 10 s measurement it was built for — and a
 * search that succeeded is real evidence about the index. It can be fooled
 * about the provider only within the TTL of the provider's last good answer,
 * and only by that caller's questions that answer covered. The next miss
 * reaches the provider, fails with {@link EmbeddingException}, and is recorded
 * as a failure exactly as before, and recall degrades to lexical for that
 * call. Telling the two apart would need recall to learn whether a vector came
 * from the provider — a change to the recall path, not to this decorator.
 *
 * <h2>Where it sits</h2>
 * <p>Directly around the real adapter, built in {@link SemanticConfiguration};
 * geometry capture, when enabled, is a post-processor and therefore wraps
 * <em>this</em>. That order is deliberate: geometry records what the recall
 * path asked of the port and joins each search to the vector it spent, so a
 * cache outside it would turn every hit into a search with no embedding
 * beside it. Inside, every ask is still recorded, and only the provider is
 * spared.
 */
public final class QueryEmbeddingCache implements EmbeddingModel {

    /**
     * How long a caller waits on an identical call already in flight. Longer
     * than any adapter's own worst case (OpenRouter: a 30 s timeout, three
     * attempts), so it fires only on a call that is not coming back.
     */
    static final Duration DEFAULT_MAX_WAIT = Duration.ofMinutes(2);

    /** The partition for work with no authenticated principal. */
    private static final String UNSCOPED = "";

    private final EmbeddingModel delegate;
    private final int maxEntries;
    private final long ttlNanos;
    private final long maxWaitNanos;
    private final LongSupplier ticker;
    private final Supplier<MeterRegistry> registry;
    private final Supplier<String> callerScope;
    private final ScheduledFuture<?> sweeps;

    private final ConcurrentHashMap<Key, Entry> entries = new ConcurrentHashMap<>();
    private final LongAdder hits = new LongAdder();
    private final LongAdder misses = new LongAdder();
    private final AtomicBoolean metricsBound = new AtomicBoolean();

    public QueryEmbeddingCache(EmbeddingModel delegate, QueryEmbeddingCacheProperties properties,
                               Supplier<MeterRegistry> registry) {
        this(delegate, properties, registry, System::nanoTime, DEFAULT_MAX_WAIT,
                QueryEmbeddingCache::authenticatedCaller, true);
    }

    /** Package-private: a ticker the tests control, so TTL is tested without sleeping. */
    QueryEmbeddingCache(EmbeddingModel delegate, QueryEmbeddingCacheProperties properties,
                        Supplier<MeterRegistry> registry, LongSupplier ticker) {
        this(delegate, properties, registry, ticker, DEFAULT_MAX_WAIT,
                QueryEmbeddingCache::authenticatedCaller, false);
    }

    /** Package-private: every dial, for the tests. */
    QueryEmbeddingCache(EmbeddingModel delegate, QueryEmbeddingCacheProperties properties,
                        Supplier<MeterRegistry> registry, LongSupplier ticker, Duration maxWait,
                        Supplier<String> callerScope, boolean sweepInBackground) {
        this.delegate = delegate;
        this.maxEntries = properties.maxEntries();
        this.ttlNanos = properties.ttl().toNanos();
        this.maxWaitNanos = maxWait.toNanos();
        this.registry = registry == null ? () -> null : registry;
        this.ticker = ticker;
        this.callerScope = callerScope;
        this.sweeps = sweepInBackground ? scheduleSweeps(this, sweepInterval(ttlNanos)) : null;
    }

    /** The adapter this cache spares. */
    public EmbeddingModel delegate() {
        return delegate;
    }

    @Override
    public EmbeddingProfile profile() {
        return delegate.profile();
    }

    @Override
    public float[] embedDocument(String text) {
        return delegate.embedDocument(text);
    }

    @Override
    public java.util.List<float[]> embedDocuments(java.util.List<String> texts) {
        return delegate.embedDocuments(texts);
    }

    @Override
    public float[] embedQuery(String text) {
        if (text == null || text.isBlank()) {
            return delegate.embedQuery(text);
        }
        bindMetrics();
        var profile = delegate.profile();
        var key = new Key(scope(), profile.semanticProfileId(), text);
        while (true) {
            var existing = entries.get(key);
            if (existing != null) {
                if (existing.servable(ticker.getAsLong(), ttlNanos)) {
                    hits.increment();
                    var shared = await(key, existing);
                    return shared == null ? null : shared.clone();
                }
                entries.remove(key, existing);
                continue;
            }
            var mine = new Entry();
            if (entries.putIfAbsent(key, mine) != null) {
                continue;
            }
            misses.increment();
            sweepExpired();
            return load(key, mine, profile, text);
        }
    }

    private float[] load(Key key, Entry mine, EmbeddingProfile profile, String text) {
        float[] vector;
        try {
            vector = delegate.embedQuery(text);
        } catch (Throwable failure) {
            // Throwable, not RuntimeException | Error: anything that escapes
            // without completing the future leaves the entry in flight, and an
            // in-flight entry is neither expired nor evicted, so every later
            // ask of this text would wait on a call that had already ended.
            entries.remove(key, mine);
            mine.vector.completeExceptionally(failure);
            throw failure;
        }
        if (!keepable(vector, profile)) {
            entries.remove(key, mine);
            mine.vector.complete(vector == null ? null : vector.clone());
            return vector;
        }
        mine.completedAt = ticker.getAsLong();
        mine.vector.complete(vector.clone());
        evictBeyondBound();
        return vector;
    }

    /** Waits, boundedly, on an identical call; a waiter shares that call's failure. */
    private float[] await(Key key, Entry entry) {
        try {
            return entry.vector.get(maxWaitNanos, TimeUnit.NANOSECONDS);
        } catch (ExecutionException failed) {
            var cause = failed.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new EmbeddingException("The embedding provider failed with a checked exception.", cause);
        } catch (TimeoutException stuck) {
            // Forget the stuck call, so the next caller asks afresh instead of
            // queueing behind it as well.
            entries.remove(key, entry);
            throw new EmbeddingException(
                    "An identical query embedding has been in flight for longer than %d s; not waiting on it."
                            .formatted(TimeUnit.NANOSECONDS.toSeconds(maxWaitNanos)));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new EmbeddingException("Interrupted while waiting for a query embedding.", interrupted);
        }
    }

    private static boolean keepable(float[] vector, EmbeddingProfile profile) {
        if (vector == null || vector.length != profile.dimension()) {
            return false;
        }
        for (var value : vector) {
            if (!Float.isFinite(value)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Drops every completed entry past its TTL. A scan of at most
     * {@code maxEntries}, run on every miss — which is about to spend a
     * provider round-trip, beside which the scan is nothing — and by the
     * background sweep, so expiry is enforced and not merely consulted on read.
     */
    void sweepExpired() {
        var now = ticker.getAsLong();
        entries.entrySet().removeIf(e -> e.getValue().expired(now, ttlNanos));
    }

    /**
     * Then the oldest completed ones. In-flight entries are never evicted:
     * someone is waiting on them, and the bounded wait is what stops a stuck
     * one holding its key for ever.
     */
    private void evictBeyondBound() {
        if (entries.size() <= maxEntries) {
            return;
        }
        sweepExpired();
        var excess = entries.size() - maxEntries;
        if (excess <= 0) {
            return;
        }
        var now = ticker.getAsLong();
        entries.entrySet().stream()
                .filter(e -> e.getValue().vector.isDone())
                .sorted(Comparator.comparingLong(e -> e.getValue().completedAt - now))
                .limit(excess)
                .toList()
                .forEach(e -> entries.remove(e.getKey(), e.getValue()));
    }

    private String scope() {
        try {
            var scope = callerScope.get();
            return scope == null ? UNSCOPED : scope;
        } catch (RuntimeException unavailable) {
            return UNSCOPED;
        }
    }

    /** The token subject on this thread, or the unscoped partition when nobody is signed in. */
    static String authenticatedCaller() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) {
            return UNSCOPED;
        }
        return authentication.getName();
    }

    /** A quarter of the TTL, so a question outlives it by at most that; never busier than once a second. */
    private static long sweepInterval(long ttlNanos) {
        return Math.max(ttlNanos / 4, TimeUnit.SECONDS.toNanos(1));
    }

    /**
     * One daemon thread for every cache in the JVM, holding each only weakly:
     * a cache that is closed or collected stops its sweep, and a test suite
     * that builds many contexts does not build many threads. Static, so the
     * task cannot capture the cache strongly by accident.
     */
    private static ScheduledFuture<?> scheduleSweeps(QueryEmbeddingCache cache, long intervalNanos) {
        var reference = new WeakReference<>(cache);
        var handle = new AtomicReference<ScheduledFuture<?>>();
        Runnable sweep = () -> {
            var live = reference.get();
            if (live == null) {
                var scheduled = handle.get();
                if (scheduled != null) {
                    scheduled.cancel(false);
                }
                return;
            }
            try {
                live.sweepExpired();
            } catch (RuntimeException ignored) {
                // A throw would end the schedule; the next miss sweeps anyway.
            }
        };
        handle.set(Sweeper.EXECUTOR.scheduleWithFixedDelay(sweep, intervalNanos, intervalNanos,
                TimeUnit.NANOSECONDS));
        return handle.get();
    }

    /** Stops the background sweep and forgets every question. The container calls it on shutdown. */
    public void close() {
        if (sweeps != null) {
            sweeps.cancel(false);
        }
        entries.clear();
    }

    private static final class Sweeper {
        static final ScheduledExecutorService EXECUTOR = Executors.newSingleThreadScheduledExecutor(runnable -> {
            var thread = new Thread(runnable, "edrak-query-embedding-cache-sweep");
            thread.setDaemon(true);
            return thread;
        });
    }

    private void bindMetrics() {
        if (metricsBound.get() || !metricsBound.compareAndSet(false, true)) {
            return;
        }
        var meters = registry.get();
        if (meters == null) {
            return;
        }
        // No tag carries text, a profile id, a caller or anything a question could leak into.
        FunctionCounter.builder("edrak.semantic.embedding.query.cache.hits", hits, LongAdder::doubleValue)
                .description("Query embeddings served without a provider call").register(meters);
        FunctionCounter.builder("edrak.semantic.embedding.query.cache.misses", misses, LongAdder::doubleValue)
                .description("Query embeddings that went to the provider").register(meters);
    }

    /** Package-private, for the tests and for nothing else. */
    long hitCount() {
        return hits.sum();
    }

    long missCount() {
        return misses.sum();
    }

    int size() {
        return entries.size();
    }

    @Override
    public String toString() {
        // Never the keys.
        return "QueryEmbeddingCache[" + delegate.getClass().getSimpleName() + ", max " + maxEntries
                + ", ttl " + TimeUnit.NANOSECONDS.toSeconds(ttlNanos) + "s]";
    }

    private record Key(String caller, String profileId, String text) {
        @Override
        public String toString() {
            return "Key[" + profileId + "]";
        }
    }

    private static final class Entry {
        final CompletableFuture<float[]> vector = new CompletableFuture<>();
        /** Written before {@link #vector} completes, so a reader that sees it done sees this. */
        volatile long completedAt;

        /** In flight (wait for it), or completed normally and still fresh. */
        boolean servable(long now, long ttl) {
            if (!vector.isDone()) {
                return true;
            }
            return !vector.isCompletedExceptionally() && now - completedAt < ttl;
        }

        boolean expired(long now, long ttl) {
            return vector.isDone() && (vector.isCompletedExceptionally() || now - completedAt >= ttl);
        }
    }
}
