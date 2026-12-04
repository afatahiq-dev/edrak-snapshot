package com.isc.edrak.geometry;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.sql.Types;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Writes captures, away from the thread that is answering a question.
 *
 * <p>Three properties, and each of them is there because the alternative would
 * have made recall worse.
 *
 * <p><strong>Off the request thread.</strong> Recall runs inside a read-only
 * transaction; a write from inside it would fail, and a write on a second
 * pooled connection while the first is held is the deadlock of 15 September
 * all over again. So a capture is queued and a single worker writes it on a
 * connection of its own.
 *
 * <p><strong>Bounded, and it drops rather than blocks.</strong> Evidence
 * collection must never become back-pressure on a conversation. A full queue
 * loses the newest capture and increments a counter that the status endpoint
 * reports, so a run with gaps says so instead of looking complete.
 *
 * <p><strong>It never throws upwards.</strong> There is no failure of this
 * class that should be visible to a person asking EdrakQi a question.
 */
final class GeometryCaptureWriter implements CaptureSink, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(GeometryCaptureWriter.class);

    /**
     * How many turn ordinals are remembered. One entry per inbound request
     * that retrieved anything; bounded so a long-running process cannot grow a
     * map for the life of the deployment.
     */
    private static final int ORDINAL_CACHE = 2048;

    private static final String INSERT_CAPTURE = """
            INSERT INTO semantic_geometry_capture (
                id, captured_at, run_kind, case_id, case_source,
                turn_ordinal, turn_declared, query_ordinal, correlation_id, caller_subject,
                purpose, embedded_text, text_sha256, language_tag,
                probe_set, probe_id, probe_factor, probe_baseline,
                provider, model, model_version, dimension, normalized,
                distance_strategy, deployment_mode, query_semantics, document_semantics,
                deployment_identity, semantic_profile_id, projection_compatibility_id,
                vector, vector_norm,
                collection_name, metric, top_k, object_type, lifecycle_states, domains,
                max_classification, effective_on, retrieved_count, search_failed)
            VALUES (?, ?, ?, ?, ?,  ?, ?, ?, ?, ?,  ?, ?, ?, ?,  ?, ?, ?, ?,
                    ?, ?, ?, ?, ?,  ?, ?, ?, ?,  ?, ?, ?,  ?, ?,
                    ?, ?, ?, ?, ?, ?,  ?, ?, ?, ?)
            """;

    private static final String INSERT_RETRIEVAL = """
            INSERT INTO semantic_geometry_retrieval (
                capture_id, rank, canonical_object_id, canonical_public_id, object_version, score)
            VALUES (?, ?, ?, ?, ?, ?)
            """;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final ThreadPoolExecutor worker;
    private final AtomicLong written = new AtomicLong();
    private final AtomicLong dropped = new AtomicLong();
    private final AtomicLong failed = new AtomicLong();

    /** Worker-thread only, so a plain map is enough. */
    private final Map<String, Integer> turnOrdinals = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Integer> eldest) {
            return size() > ORDINAL_CACHE;
        }
    };

    GeometryCaptureWriter(JdbcTemplate jdbc, TransactionTemplate transactions,
                          GeometryProperties properties) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.worker = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(properties.queueCapacity()),
                runnable -> {
                    var thread = new Thread(runnable, "geometry-capture-writer");
                    thread.setDaemon(true);
                    return thread;
                },
                (runnable, executor) -> dropped.incrementAndGet());
    }

    @Override
    public void submit(GeometryCapture capture) {
        try {
            worker.execute(() -> persist(capture));
        } catch (RuntimeException rejected) {
            dropped.incrementAndGet();
        }
    }

    Stats stats() {
        return new Stats(written.get(), dropped.get(), failed.get(), worker.getQueue().size());
    }

    private void persist(GeometryCapture capture) {
        try {
            transactions.executeWithoutResult(status -> insert(capture));
            written.incrementAndGet();
        } catch (RuntimeException failure) {
            failed.incrementAndGet();
            log.debug("A geometry capture could not be written.", failure);
        }
    }

    private void insert(GeometryCapture capture) {
        var attribution = capture.attribution();
        var profile = capture.profile();
        var retrieval = capture.retrieval();
        var probe = attribution.probe();
        var declared = attribution.declaredTurn() != null;
        jdbc.update(INSERT_CAPTURE,
                capture.id(),
                Timestamp.from(capture.capturedAt()),
                attribution.runKind(),
                attribution.caseId(),
                attribution.caseSource().name(),
                turnOrdinal(attribution),
                declared,
                attribution.queryOrdinal(),
                attribution.correlationId(),
                attribution.callerSubject(),
                capture.purpose().name(),
                capture.embeddedText(),
                capture.textSha256(),
                attribution.languageTag(),
                probe == null ? null : probe.set(),
                probe == null ? null : probe.id(),
                probe == null ? null : probe.factor(),
                probe == null ? null : probe.baseline(),
                profile.provider().name(),
                profile.model(),
                profile.version(),
                profile.dimension(),
                profile.normalized(),
                profile.distance().name(),
                profile.deployment().name(),
                profile.querySemantics(),
                profile.documentSemantics(),
                profile.deploymentIdentity(),
                profile.semanticProfileId(),
                profile.projectionCompatibilityId(),
                Vectors.toBytes(capture.vector()),
                capture.vectorNorm(),
                retrieval == null ? null : retrieval.collectionName(),
                retrieval == null ? null : retrieval.metric(),
                retrieval == null ? null : retrieval.topK(),
                retrieval == null ? null : retrieval.objectType(),
                retrieval == null ? null : String.join(",", retrieval.lifecycleStates()),
                retrieval == null ? null : String.join(",", retrieval.domains()),
                retrieval == null ? null : retrieval.maxClassification(),
                retrieval == null || retrieval.effectiveOn() == null
                        ? null : java.sql.Date.valueOf(retrieval.effectiveOn()),
                retrieval == null ? 0 : retrieval.points().size(),
                retrieval != null && retrieval.failed());
        if (retrieval == null || retrieval.points().isEmpty()) {
            return;
        }
        jdbc.batchUpdate(INSERT_RETRIEVAL, retrieval.points(), retrieval.points().size(),
                (statement, point) -> {
                    statement.setObject(1, capture.id());
                    statement.setInt(2, point.rank());
                    statement.setObject(3, point.canonicalObjectId());
                    if (point.canonicalPublicId() == null) {
                        statement.setNull(4, Types.VARCHAR);
                    } else {
                        statement.setString(4, point.canonicalPublicId());
                    }
                    statement.setLong(5, point.objectVersion());
                    statement.setDouble(6, point.score());
                });
    }

    /**
     * The caller's own turn number when it declared one; otherwise the n-th
     * captured turn of this case.
     *
     * <p>Allocated once per inbound request and reused by every query in it,
     * so a turn that asked the index three times is one turn with three
     * queries rather than three turns.
     */
    private int turnOrdinal(GeometryCapture.Attribution attribution) {
        if (attribution.declaredTurn() != null) {
            return attribution.declaredTurn();
        }
        return turnOrdinals.computeIfAbsent(attribution.turnToken(), token -> {
            var next = jdbc.queryForObject(
                    "SELECT COALESCE(MAX(turn_ordinal), 0) + 1 FROM semantic_geometry_capture "
                            + "WHERE case_id = ?", Integer.class, attribution.caseId());
            return next == null ? 1 : next;
        });
    }

    @Override
    public void close() {
        worker.shutdown();
        try {
            // Long enough to flush what is already queued, short enough that a
            // stuck database cannot hold up a shutdown.
            if (!worker.awaitTermination(5, TimeUnit.SECONDS)) {
                worker.shutdownNow();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            worker.shutdownNow();
        }
    }

    /** What the status endpoint reports, so a run with gaps says so. */
    record Stats(long written, long dropped, long failed, int queued) {
    }
}
