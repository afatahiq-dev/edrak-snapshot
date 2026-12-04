package com.isc.edrak.geometry;

import com.isc.edrak.semantic.EmbeddingProfile;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * One vector, and everything needed to reproduce and place it.
 *
 * <p>The shape follows the directive's list exactly: the text, the model
 * identity, the full vector, its norm, the collection, the metric, the top-k,
 * and what came back with its exact score. One capture is one query. A
 * conversation is the ordered set of captures sharing a
 * {@link Attribution#caseId()} — there is no field here in which turns could be
 * concatenated, and that absence is the design.
 *
 * @param vector     the model's own array, defensively copied. Never the same
 *                   array the recall path is holding: an evidence record that
 *                   aliases live state is one careless {@code sort} away from
 *                   changing the thing it was supposed to observe
 * @param retrieval  null where a vector was produced and no search followed
 */
public record GeometryCapture(
        UUID id,
        Instant capturedAt,
        Attribution attribution,
        Purpose purpose,
        String embeddedText,
        String textSha256,
        EmbeddingProfile profile,
        float[] vector,
        double vectorNorm,
        Retrieval retrieval) {

    public GeometryCapture {
        vector = vector == null ? new float[0] : vector.clone();
    }

    @Override
    public float[] vector() {
        return vector.clone();
    }

    /** Which side of an asymmetric model produced this vector. */
    public enum Purpose {
        QUERY, DOCUMENT
    }

    /**
     * Where this query sits.
     *
     * @param runKind      CONVERSATION, PROBE or UNATTRIBUTED
     * @param caseId       the conversation, session or probe run
     * @param caseSource   how the case was identified; see {@link CaseSource}
     * @param turnToken    groups the captures of one inbound request, so the
     *                     writer allocates a turn ordinal once for all of them
     * @param declaredTurn the caller's own turn number when it declared one,
     *                     null otherwise
     * @param queryOrdinal order within the turn, from one
     */
    public record Attribution(
            String runKind,
            String caseId,
            CaseSource caseSource,
            String turnToken,
            Integer declaredTurn,
            int queryOrdinal,
            String correlationId,
            String callerSubject,
            String languageTag,
            ProbeRef probe) {
    }

    /**
     * How the conversation was identified.
     *
     * <p>Recorded rather than assumed, because the four are not equally exact
     * and an analysis that cannot tell them apart will read plumbing as
     * meaning. A console turn reaches recall over a fresh HTTP call to
     * {@code /mcp} carrying nothing but a bearer, so without a declared header
     * the best available identity is the per-chat agent key — one case per
     * chat, and turns counted rather than known.
     */
    public enum CaseSource {
        /** The caller sent {@code X-Edrak-Case-Id}: exact, and the only exact one. */
        DECLARED,
        /** Taken from the request path, e.g. a console chat or agent session id. */
        REQUEST_PATH,
        /** The calling agent's registered identity; per-chat keys make this a chat. */
        CALLER_AGENT,
        /** Nothing better was available; the request's correlation id. */
        CORRELATION,
        /** A probe run, which names its own case. */
        PROBE
    }

    /** Which controlled sentence this was, when it was one. */
    public record ProbeRef(String set, String id, String factor, String baseline) {
    }

    /**
     * The search this vector was used for, as the index was actually asked.
     *
     * @param points best first, with the score exactly as the index reported it
     */
    public record Retrieval(
            String collectionName,
            String metric,
            int topK,
            String objectType,
            List<String> lifecycleStates,
            List<String> domains,
            String maxClassification,
            LocalDate effectiveOn,
            boolean failed,
            List<RetrievedPoint> points) {

        public Retrieval {
            lifecycleStates = lifecycleStates == null ? List.of() : List.copyOf(lifecycleStates);
            domains = domains == null ? List.of() : List.copyOf(domains);
            points = points == null ? List.of() : List.copyOf(points);
        }
    }

    /** One neighbour: its identity, its place in the ranking, its exact score. */
    public record RetrievedPoint(
            int rank,
            UUID canonicalObjectId,
            String canonicalPublicId,
            long objectVersion,
            double score) {
    }
}
