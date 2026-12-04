package com.isc.edrak.geometry;

import com.isc.edrak.observability.CorrelationId;
import com.isc.edrak.semantic.EmbeddingProfile;
import com.isc.edrak.semantic.QdrantProperties;
import com.isc.edrak.semantic.SemanticCandidate;
import com.isc.edrak.semantic.SemanticSearchFilter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Assembles a capture from the two ports it can see, and hands it to the
 * writer.
 *
 * <p>Everything here is written in a way that cannot hurt the caller. Each
 * public method swallows its own failures, because the one thing worse than
 * losing a row of evidence is failing a person's question in order to record
 * it. The recall path is not told that recording happened, did not happen, or
 * went wrong.
 */
final class GeometryRecorder {

    private static final Logger log = LoggerFactory.getLogger(GeometryRecorder.class);

    private static final String KIND_UNATTRIBUTED = "UNATTRIBUTED";

    private final GeometryProperties properties;
    private final QdrantProperties qdrant;
    private final CaptureSink sink;
    private final Clock clock;

    /**
     * The last profile a capture was produced under.
     *
     * <p>A search can reach this recorder without an embedding it recognises —
     * a vector built elsewhere, a breaker that skipped the encoder on the
     * previous call — and such a capture would otherwise carry no model
     * identity at all. The profile is a property of the deployment, not of the
     * call, so the last one seen is the right answer. Volatile because the
     * ports are shared across every request thread.
     */
    private volatile EmbeddingProfile lastProfile;

    /**
     * The pending slot for work that reached no request — a rebuild, a
     * scheduled job. Without it the two halves of one query could not be
     * joined off a request thread, and the same query would be written twice:
     * once as a vector with no search, once as a search with no text.
     */
    private final ThreadLocal<GeometryTurn.PendingEmbedding> orphan = new ThreadLocal<>();

    GeometryRecorder(GeometryProperties properties, QdrantProperties qdrant,
                     CaptureSink sink, Clock clock) {
        this.properties = properties;
        this.qdrant = qdrant;
        this.sink = sink;
        this.clock = clock;
    }

    /**
     * A vector has just been produced. It is held, not written: the search it
     * is about to be spent on carries half the evidence, and a capture written
     * now would have to be updated later.
     */
    void noteEmbedding(EmbeddingProfile profile, GeometryCapture.Purpose purpose,
                       String text, float[] vector) {
        try {
            if (purpose == GeometryCapture.Purpose.DOCUMENT && !properties.captureDocuments()) {
                lastProfile = profile;
                return;
            }
            lastProfile = profile;
            var held = new GeometryTurn.PendingEmbedding(purpose, text, vector, profile);
            var turn = GeometryTurn.current();
            if (turn == null) {
                // No request on this thread: a rebuild, a scheduled job. The
                // vector is still held rather than written, so the search that
                // spends it produces one capture and not two; it is labelled
                // UNATTRIBUTED so nobody reads it as a conversation.
                flushOrphan();
                orphan.set(held);
                return;
            }
            flushPending(turn);
            turn.pending(held);
        } catch (RuntimeException failure) {
            log.debug("Geometry capture could not hold an embedding; the query is unaffected.",
                    failure);
        }
    }

    /**
     * A search has run. Joined to the vector it spent when that vector is the
     * one this thread just produced; recorded without its text otherwise,
     * because a search whose origin is unknown is still a point and a
     * neighbourhood.
     */
    void noteSearch(float[] queryVector, SemanticSearchFilter filter, int topK,
                    List<SemanticCandidate> candidates, boolean failed) {
        try {
            var turn = GeometryTurn.current();
            var pending = turn == null ? takeOrphan() : turn.takePending();
            if (pending != null && pending.vector() != queryVector) {
                // Not the vector this thread embedded. Record what was held on
                // its own terms rather than attaching it to a search it never
                // reached, and carry on with what is in hand.
                write(build(turn, pending, null));
                pending = null;
            }
            var used = pending != null ? pending
                    : new GeometryTurn.PendingEmbedding(GeometryCapture.Purpose.QUERY, null,
                            queryVector, null);
            write(build(turn, used, retrieval(filter, topK, candidates, failed)));
        } catch (RuntimeException failure) {
            log.debug("Geometry capture could not record a search; recall is unaffected.", failure);
        }
    }

    /** End of a turn: a vector that was produced and never spent is still evidence. */
    void flushPending(GeometryTurn turn) {
        flushOrphan();
        if (turn == null) {
            return;
        }
        var pending = turn.takePending();
        if (pending != null) {
            write(build(turn, pending, null));
        }
    }

    private void flushOrphan() {
        var held = takeOrphan();
        if (held != null) {
            write(build(null, held, null));
        }
    }

    private GeometryTurn.PendingEmbedding takeOrphan() {
        var held = orphan.get();
        if (held != null) {
            orphan.remove();
        }
        return held;
    }

    private GeometryCapture.Retrieval retrieval(SemanticSearchFilter filter, int topK,
                                                List<SemanticCandidate> candidates,
                                                boolean failed) {
        var points = new ArrayList<GeometryCapture.RetrievedPoint>();
        if (candidates != null) {
            var rank = 0;
            for (var candidate : candidates) {
                points.add(new GeometryCapture.RetrievedPoint(++rank,
                        candidate.canonicalObjectId(), candidate.canonicalPublicId(),
                        candidate.version(), candidate.score()));
            }
        }
        return new GeometryCapture.Retrieval(
                qdrant.collectionName(),
                // The collection is created with cosine (QdrantSemanticIndex),
                // whatever the profile declares. What the index actually used
                // is the fact worth keeping.
                "COSINE",
                topK,
                filter == null ? null : filter.objectType(),
                filter == null ? List.of()
                        : filter.states().stream().map(Enum::name).toList(),
                filter == null ? List.of() : filter.domains(),
                filter == null || filter.maxClassification() == null
                        ? null : filter.maxClassification().name(),
                filter == null ? null : filter.effectiveOn(),
                failed,
                points);
    }

    private GeometryCapture build(GeometryTurn turn, GeometryTurn.PendingEmbedding embedding,
                                  GeometryCapture.Retrieval retrieval) {
        var attribution = turn == null ? unattributed() : new GeometryCapture.Attribution(
                turn.runKind(), turn.caseId(), turn.caseSource(), turn.turnToken(),
                turn.declaredTurn(), turn.nextQueryOrdinal(), turn.correlationId(),
                callerSubject(), turn.languageTag(), turn.probe());
        var vector = embedding.vector() == null ? new float[0] : embedding.vector();
        var profile = embedding.profile() == null ? lastProfile : embedding.profile();
        if (profile == null) {
            // Nothing has been embedded in this process yet, so there is no
            // honest answer to "which model produced this". A capture that
            // cannot name its perception is not evidence.
            return null;
        }
        return new GeometryCapture(
                UUID.randomUUID(),
                clock.instant(),
                attribution,
                embedding.purpose(),
                properties.textRecorded() ? embedding.text() : null,
                Vectors.digest(embedding.text()),
                profile,
                vector,
                Vectors.norm(vector),
                retrieval);
    }

    private GeometryCapture.Attribution unattributed() {
        var correlation = CorrelationId.current();
        var caseId = correlation == null ? KIND_UNATTRIBUTED.toLowerCase(java.util.Locale.ROOT)
                : correlation;
        return new GeometryCapture.Attribution(KIND_UNATTRIBUTED, caseId,
                GeometryCapture.CaseSource.CORRELATION, UUID.randomUUID().toString(),
                null, 1, correlation, callerSubject(), null, null);
    }

    /**
     * Read lazily rather than at the edge: the security context is established
     * by a filter that may run after this feature's own, and a subject read too
     * early is null for every capture in the run.
     */
    private String callerSubject() {
        try {
            var authentication = SecurityContextHolder.getContext().getAuthentication();
            return authentication == null ? null : authentication.getName();
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private void write(GeometryCapture capture) {
        if (capture != null) {
            sink.submit(capture);
        }
    }
}
