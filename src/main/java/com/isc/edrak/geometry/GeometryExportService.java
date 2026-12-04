package com.isc.edrak.geometry;

import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Hands a run to a researcher, as newline-delimited JSON.
 *
 * <p><strong>Why NDJSON and not the conversation.</strong> One vector is 1,024
 * floats. A single hundred-turn conversation is four hundred kilobytes of
 * numbers before anything else is said about it, and a probe set of fifty
 * sentences with fifty neighbours each is larger still. That cannot travel
 * through a chat, an MCP tool result or an audit detail without drowning the
 * thing it is attached to, and a JSON array of it cannot be read at all until
 * the last byte arrives. One object per line streams, resumes, greps, and
 * loads a line at a time in pandas or numpy, which is how this evidence is
 * actually going to be used.
 *
 * <p><strong>Why base64 and not decimals.</strong> The vector leaves as the
 * bytes it was stored as: little-endian binary32, decoded in one line with
 * {@code numpy.frombuffer(base64.b64decode(v), dtype='<f4')}. A decimal round
 * trip is not the identity, and every distance computed afterwards would be
 * quietly a different number than the one the index used. {@code vectors=json}
 * is offered for reading with the eye, and says in the line which encoding it
 * used.
 *
 * <p><strong>What is deliberately not in here.</strong> The neighbours' own
 * vectors and text. Both already exist — the vectors in Qdrant under the
 * projection compatibility id on every line, the text in canonical memory
 * under the canonical id on every line — and copying them would multiply the
 * export by the top-k while creating a second, staler copy of ISC's business
 * content. It would also be subtly wrong: canonical memory holds the version
 * that is confirmed now, not necessarily the one the index nominated then, and
 * an export that silently substituted one for the other would look more
 * complete and be less true.
 */
final class GeometryExportService {

    /** How many captures are read before their neighbours are fetched in one go. */
    private static final int PAGE = 200;

    private static final String CAPTURE_COLUMNS = """
            id, captured_at, run_kind, case_id, case_source, turn_ordinal, turn_declared,
            query_ordinal, correlation_id, caller_subject, purpose, embedded_text, text_sha256,
            language_tag, probe_set, probe_id, probe_factor, probe_baseline,
            provider, model, model_version, dimension, normalized, distance_strategy,
            deployment_mode, query_semantics, document_semantics, deployment_identity,
            semantic_profile_id, projection_compatibility_id, vector, vector_norm,
            collection_name, metric, top_k, object_type, lifecycle_states, domains,
            max_classification, effective_on, retrieved_count, search_failed
            """;

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final GeometryProperties properties;

    GeometryExportService(JdbcTemplate jdbc, ObjectMapper json, GeometryProperties properties) {
        this.jdbc = jdbc;
        this.json = json;
        this.properties = properties;
    }

    /**
     * @param vectors {@code base64} (the default), {@code json} or {@code none}
     * @return how many captures were written
     */
    long export(Query query, String vectors, OutputStream out) throws IOException {
        var where = new StringBuilder(" WHERE 1 = 1");
        var arguments = new ArrayList<Object>();
        if (query.caseId() != null) {
            where.append(" AND case_id = ?");
            arguments.add(query.caseId());
        }
        if (query.runKind() != null) {
            where.append(" AND run_kind = ?");
            arguments.add(query.runKind());
        }
        if (query.probeSet() != null) {
            where.append(" AND probe_set = ?");
            arguments.add(query.probeSet());
        }
        if (query.since() != null) {
            where.append(" AND captured_at >= ?");
            arguments.add(Timestamp.from(query.since()));
        }
        var ceiling = query.limit() == null || query.limit() <= 0
                ? properties.exportMaxRows() : Math.min(query.limit(), properties.exportMaxRows());

        var writer = new BufferedWriter(new OutputStreamWriter(out, StandardCharsets.UTF_8));
        var written = 0L;
        var offset = 0;
        while (written < ceiling) {
            var page = Math.min(PAGE, (int) (ceiling - written));
            var sql = "SELECT " + CAPTURE_COLUMNS + " FROM semantic_geometry_capture" + where
                    // The trajectory order, so a conversation arrives in the
                    // order it happened without the reader sorting it.
                    + " ORDER BY case_id, turn_ordinal, query_ordinal, captured_at"
                    + " LIMIT ? OFFSET ?";
            var pageArguments = new ArrayList<>(arguments);
            pageArguments.add(page);
            pageArguments.add(offset);
            var rows = jdbc.queryForList(sql, pageArguments.toArray());
            if (rows.isEmpty()) {
                break;
            }
            var neighbours = neighboursOf(rows);
            for (var row : rows) {
                writer.write(json.writeValueAsString(line(row, neighbours, vectors)));
                writer.write('\n');
                written++;
            }
            writer.flush();
            offset += rows.size();
            if (rows.size() < page) {
                break;
            }
        }
        writer.flush();
        return written;
    }

    private Map<UUID, List<Map<String, Object>>> neighboursOf(List<Map<String, Object>> rows) {
        var ids = rows.stream().map(row -> (UUID) row.get("id")).toList();
        var placeholders = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
        var retrievals = jdbc.queryForList(
                "SELECT capture_id, rank, canonical_object_id, canonical_public_id, "
                        + "object_version, score FROM semantic_geometry_retrieval "
                        + "WHERE capture_id IN (" + placeholders + ") ORDER BY capture_id, rank",
                ids.toArray());
        var grouped = new LinkedHashMap<UUID, List<Map<String, Object>>>();
        for (var retrieval : retrievals) {
            var point = new LinkedHashMap<String, Object>();
            point.put("rank", retrieval.get("rank"));
            point.put("canonicalObjectId", String.valueOf(retrieval.get("canonical_object_id")));
            point.put("canonicalPublicId", retrieval.get("canonical_public_id"));
            point.put("version", retrieval.get("object_version"));
            point.put("score", retrieval.get("score"));
            grouped.computeIfAbsent((UUID) retrieval.get("capture_id"), key -> new ArrayList<>())
                    .add(point);
        }
        return grouped;
    }

    private Map<String, Object> line(Map<String, Object> row,
                                     Map<UUID, List<Map<String, Object>>> neighbours,
                                     String vectors) {
        var line = new LinkedHashMap<String, Object>();
        var id = (UUID) row.get("id");
        line.put("captureId", id.toString());
        line.put("capturedAt", ((Timestamp) row.get("captured_at")).toInstant().toString());
        line.put("runKind", row.get("run_kind"));

        var conversation = new LinkedHashMap<String, Object>();
        conversation.put("caseId", row.get("case_id"));
        conversation.put("caseSource", row.get("case_source"));
        conversation.put("turn", row.get("turn_ordinal"));
        conversation.put("turnDeclared", row.get("turn_declared"));
        conversation.put("query", row.get("query_ordinal"));
        conversation.put("correlationId", row.get("correlation_id"));
        conversation.put("callerSubject", row.get("caller_subject"));
        line.put("case", conversation);

        line.put("purpose", row.get("purpose"));
        line.put("text", row.get("embedded_text"));
        line.put("textSha256", row.get("text_sha256"));
        line.put("language", row.get("language_tag"));

        if (row.get("probe_set") != null) {
            var probe = new LinkedHashMap<String, Object>();
            probe.put("set", row.get("probe_set"));
            probe.put("id", row.get("probe_id"));
            probe.put("factor", row.get("probe_factor"));
            probe.put("baseline", row.get("probe_baseline"));
            line.put("probe", probe);
        }

        var perception = new LinkedHashMap<String, Object>();
        perception.put("provider", row.get("provider"));
        perception.put("model", row.get("model"));
        perception.put("modelVersion", row.get("model_version"));
        perception.put("dimension", row.get("dimension"));
        perception.put("normalized", row.get("normalized"));
        perception.put("distanceStrategy", row.get("distance_strategy"));
        perception.put("deploymentMode", row.get("deployment_mode"));
        perception.put("querySemantics", row.get("query_semantics"));
        perception.put("documentSemantics", row.get("document_semantics"));
        perception.put("deploymentIdentity", row.get("deployment_identity"));
        perception.put("semanticProfileId", row.get("semantic_profile_id"));
        perception.put("projectionCompatibilityId", row.get("projection_compatibility_id"));
        line.put("perception", perception);

        line.put("vector", vector(row, vectors));

        if (row.get("collection_name") != null || row.get("retrieved_count") != null) {
            var retrieval = new LinkedHashMap<String, Object>();
            retrieval.put("collection", row.get("collection_name"));
            retrieval.put("metric", row.get("metric"));
            retrieval.put("topK", row.get("top_k"));
            retrieval.put("objectType", row.get("object_type"));
            retrieval.put("lifecycleStates", split(row.get("lifecycle_states")));
            retrieval.put("domains", split(row.get("domains")));
            retrieval.put("maxClassification", row.get("max_classification"));
            retrieval.put("effectiveOn",
                    row.get("effective_on") == null ? null : String.valueOf(row.get("effective_on")));
            retrieval.put("failed", row.get("search_failed"));
            retrieval.put("retrievedCount", row.get("retrieved_count"));
            retrieval.put("points", neighbours.getOrDefault(id, List.of()));
            line.put("retrieval", retrieval);
        }
        return line;
    }

    private Map<String, Object> vector(Map<String, Object> row, String vectors) {
        var encoded = new LinkedHashMap<String, Object>();
        encoded.put("dimension", row.get("dimension"));
        encoded.put("norm", row.get("vector_norm"));
        var bytes = (byte[]) row.get("vector");
        if ("none".equalsIgnoreCase(vectors)) {
            encoded.put("encoding", "omitted");
            return encoded;
        }
        if ("json".equalsIgnoreCase(vectors)) {
            var values = Vectors.fromBytes(bytes);
            var list = new ArrayList<Float>(values.length);
            for (var value : values) {
                list.add(value);
            }
            encoded.put("encoding", "float32-decimal");
            encoded.put("values", list);
            return encoded;
        }
        encoded.put("encoding", "float32-le-base64");
        encoded.put("values", Base64.getEncoder().encodeToString(bytes));
        return encoded;
    }

    private List<String> split(Object value) {
        if (value == null || String.valueOf(value).isBlank()) {
            return List.of();
        }
        return List.of(String.valueOf(value).split(","));
    }

    /** Deletes captures, because a research table nobody can empty is a liability. */
    int purge(String caseId, Instant before) {
        if (caseId != null) {
            return jdbc.update("DELETE FROM semantic_geometry_capture WHERE case_id = ?", caseId);
        }
        if (before != null) {
            return jdbc.update("DELETE FROM semantic_geometry_capture WHERE captured_at < ?",
                    Timestamp.from(before));
        }
        throw new IllegalArgumentException(
                "Say what to delete: a caseId, or a before timestamp. Deleting everything by "
                        + "omission is not offered.");
    }

    /** What to export. Every field optional; the ceiling comes from the properties. */
    record Query(String caseId, String runKind, String probeSet, Instant since, Integer limit) {
    }
}
