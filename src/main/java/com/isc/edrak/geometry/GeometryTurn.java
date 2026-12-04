package com.isc.edrak.geometry;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The turn a capture belongs to, carried on the thread that is serving it.
 *
 * <p>A thread-local rather than a parameter, and that is the point: passing a
 * turn down to the encoder would mean changing {@code EmbeddingModel},
 * {@code SemanticIndex}, {@code RecallEngine} and {@code RecallQuery} — the
 * recall path itself — for the sake of observing it. AC-11 asks for the
 * opposite. So the turn is opened at the edge by {@link GeometryTurnFilter},
 * which exists only when the switch is on, and the recall path is never told
 * it is being watched.
 *
 * <p>What this costs in precision is stated rather than hidden. A console turn
 * reaches recall over a fresh HTTP request to {@code /mcp}, so one visible
 * "turn" here is one inbound request, not one thing the person said; a caller
 * that knows better says so with {@code X-Edrak-Turn}.
 */
public final class GeometryTurn {

    private static final ThreadLocal<GeometryTurn> CURRENT = new ThreadLocal<>();

    private final String runKind;
    private final String caseId;
    private final GeometryCapture.CaseSource caseSource;
    private final String turnToken = UUID.randomUUID().toString();
    private final Integer declaredTurn;
    private final String correlationId;
    private final String languageTag;
    private final AtomicInteger queries = new AtomicInteger();

    private GeometryCapture.ProbeRef probe;

    /** Set by the encoder, consumed by the search that follows it on this thread. */
    private PendingEmbedding pending;

    GeometryTurn(String runKind, String caseId, GeometryCapture.CaseSource caseSource,
                 Integer declaredTurn, String correlationId, String languageTag) {
        this.runKind = runKind;
        this.caseId = caseId;
        this.caseSource = caseSource;
        this.declaredTurn = declaredTurn;
        this.correlationId = correlationId;
        this.languageTag = languageTag;
    }

    static GeometryTurn current() {
        return CURRENT.get();
    }

    static void open(GeometryTurn turn) {
        CURRENT.set(turn);
    }

    static void close() {
        CURRENT.remove();
    }

    String runKind() {
        return runKind;
    }

    String caseId() {
        return caseId;
    }

    GeometryCapture.CaseSource caseSource() {
        return caseSource;
    }

    String turnToken() {
        return turnToken;
    }

    Integer declaredTurn() {
        return declaredTurn;
    }

    String correlationId() {
        return correlationId;
    }

    String languageTag() {
        return languageTag;
    }

    int nextQueryOrdinal() {
        return queries.incrementAndGet();
    }

    GeometryCapture.ProbeRef probe() {
        return probe;
    }

    void probe(GeometryCapture.ProbeRef reference) {
        this.probe = reference;
    }

    PendingEmbedding takePending() {
        var taken = pending;
        pending = null;
        return taken;
    }

    PendingEmbedding pending() {
        return pending;
    }

    void pending(PendingEmbedding embedding) {
        this.pending = embedding;
    }

    /**
     * A vector that exists but has not yet been used to search.
     *
     * <p>The two halves of one query arrive at two different ports —
     * {@code embedQuery} produces the vector, {@code search} spends it — and
     * nothing connects them but the thread and the array. The array is the
     * stronger link: the recall path hands the very object it received
     * straight on, so identity matches where equality would also match a
     * coincidence.
     */
    record PendingEmbedding(GeometryCapture.Purpose purpose, String text, float[] vector,
                            com.isc.edrak.semantic.EmbeddingProfile profile) {
    }
}
