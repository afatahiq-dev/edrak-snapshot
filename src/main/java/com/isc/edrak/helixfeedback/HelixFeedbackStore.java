package com.isc.edrak.helixfeedback;

import com.isc.edrak.common.Classification;
import com.isc.edrak.common.PublicIds;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The queue of what EdrakQi would tell Helix (V101). Public ids {@code HFB-########} are allocated here from
 * {@code helix_feedback_public_id_seq}, as the negotiation store allocates NEG-, so the shared id sequence class is
 * not touched.
 */
@Component
public class HelixFeedbackStore {

    public static final String PREFIX = "HFB";

    /** One item as stored; {@code payload} is exactly what would be sent. */
    public record Row(UUID id, String publicId, FeedbackKind kind, String subjectRef, Long subjectVersion,
                      String areaCode, Classification classification, Map<String, Object> payload,
                      FeedbackState state, Instant queuedAt, Instant updatedAt, String decidedBy, Instant decidedAt,
                      String decisionReason, Instant sentAt, String sentVia) {
    }

    private static final TypeReference<LinkedHashMap<String, Object>> MAP = new TypeReference<>() {
    };

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public HelixFeedbackStore(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** Queues a confirmation once; empty when that version was queued before, whatever became of it. */
    public Optional<Row> queueConfirmation(FeedbackKind kind, String subjectRef, long subjectVersion, String areaCode,
                                           Classification classification, Map<String, Object> payload, Instant now) {
        var inserted = jdbc.query("""
                INSERT INTO helix_feedback (id, public_id, kind, subject_ref, subject_version, area_code,
                    classification, payload, state, queued_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?::jsonb, 'QUEUED', ?, ?)
                ON CONFLICT (kind, subject_ref, subject_version)
                    WHERE kind IN ('CONFIRMED_PAIN', 'CONFIRMED_EXPERIENCE', 'CONFIRMED_TRANSACTION_PATTERN') DO NOTHING
                RETURNING public_id
                """, (rs, n) -> rs.getString(1), UUID.randomUUID(), nextPublicId(), kind.name(), subjectRef,
                subjectVersion, areaCode, classification.name(), json.writeValueAsString(payload),
                Timestamp.from(now), Timestamp.from(now));
        return inserted.isEmpty() ? Optional.empty() : find(inserted.getFirst());
    }

    /**
     * Records a confirmation once as HELD by {@code by}, with {@code reason} (EOC-001 Article 11; ADR-090): kept, never
     * sent, until it is released. Empty when that version was recorded before, whatever became of it.
     */
    public Optional<Row> holdConfirmation(FeedbackKind kind, String subjectRef, long subjectVersion, String areaCode,
                                          Classification classification, Map<String, Object> payload, String by,
                                          String reason, Instant now) {
        var inserted = jdbc.query("""
                INSERT INTO helix_feedback (id, public_id, kind, subject_ref, subject_version, area_code,
                    classification, payload, state, queued_at, updated_at, decided_by, decided_at, decision_reason)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?::jsonb, 'HELD', ?, ?, ?, ?, ?)
                ON CONFLICT (kind, subject_ref, subject_version)
                    WHERE kind IN ('CONFIRMED_PAIN', 'CONFIRMED_EXPERIENCE', 'CONFIRMED_TRANSACTION_PATTERN') DO NOTHING
                RETURNING public_id
                """, (rs, n) -> rs.getString(1), UUID.randomUUID(), nextPublicId(), kind.name(), subjectRef,
                subjectVersion, areaCode, classification.name(), json.writeValueAsString(payload),
                Timestamp.from(now), Timestamp.from(now), by, Timestamp.from(now), reason);
        return inserted.isEmpty() ? Optional.empty() : find(inserted.getFirst());
    }

    /** QUEUED → HELD by {@code by}, only if it is still QUEUED and unchanged since {@code updatedAt}. */
    public boolean holdIfUnchanged(UUID id, Instant updatedAt, String by, String reason, Instant now) {
        return jdbc.update("UPDATE helix_feedback SET state = 'HELD', decided_by = ?, decided_at = ?, "
                + "decision_reason = ?, updated_at = ? WHERE id = ? AND state = 'QUEUED' AND updated_at = ?", by,
                Timestamp.from(now), reason, Timestamp.from(now), id, Timestamp.from(updatedAt)) == 1;
    }

    /** The payload of a QUEUED row replaced, only if it is unchanged since {@code updatedAt}. */
    public boolean replacePayloadIfUnchanged(UUID id, Instant updatedAt, Map<String, Object> payload, Instant now) {
        return jdbc.update("UPDATE helix_feedback SET payload = ?::jsonb, updated_at = ? "
                + "WHERE id = ? AND state = 'QUEUED' AND updated_at = ?", json.writeValueAsString(payload),
                Timestamp.from(now), id, Timestamp.from(updatedAt)) == 1;
    }

    /** HELD rows {@code by} held for {@code reason}, oldest first. */
    public List<Row> heldFor(String by, String reason) {
        return rows("SELECT * FROM helix_feedback WHERE state = 'HELD' AND decided_by = ? AND decision_reason = ? "
                + "ORDER BY queued_at, public_id", by, reason);
    }

    /** HELD → QUEUED by {@code by}, only if it is still HELD. */
    public boolean releaseIfHeld(UUID id, String by, Instant now) {
        return jdbc.update("UPDATE helix_feedback SET state = 'QUEUED', decided_by = ?, decided_at = ?, "
                + "decision_reason = NULL, updated_at = ? WHERE id = ? AND state = 'HELD'", by, Timestamp.from(now),
                Timestamp.from(now), id) == 1;
    }

    /** Queues a confirmed build outcome once (EXPERIENCE_OUTCOME, V131); empty when it was queued before. */
    public Optional<Row> queueExperienceOutcome(String outcomeRef, String areaCode, Classification classification,
                                                Map<String, Object> payload, Instant now) {
        var inserted = jdbc.query("""
                INSERT INTO helix_feedback (id, public_id, kind, subject_ref, area_code, classification, payload,
                    state, queued_at, updated_at)
                VALUES (?, ?, 'EXPERIENCE_OUTCOME', ?, ?, ?, ?::jsonb, 'QUEUED', ?, ?)
                ON CONFLICT (subject_ref) WHERE kind = 'EXPERIENCE_OUTCOME' DO NOTHING
                RETURNING public_id
                """, (rs, n) -> rs.getString(1), UUID.randomUUID(), nextPublicId(), outcomeRef, areaCode,
                classification.name(), json.writeValueAsString(payload), Timestamp.from(now), Timestamp.from(now));
        return inserted.isEmpty() ? Optional.empty() : find(inserted.getFirst());
    }

    /** Queues a suggestion's counts, or refreshes the row already waiting for it. */
    public Row queueOutcome(String suggestionRef, String areaCode, Classification classification,
                            Map<String, Object> payload, Instant now) {
        var publicId = jdbc.queryForObject("""
                INSERT INTO helix_feedback (id, public_id, kind, subject_ref, area_code, classification, payload,
                    state, queued_at, updated_at)
                VALUES (?, ?, 'SUGGESTION_OUTCOME', ?, ?, ?, ?::jsonb, 'QUEUED', ?, ?)
                ON CONFLICT (subject_ref) WHERE kind = 'SUGGESTION_OUTCOME' AND state = 'QUEUED'
                DO UPDATE SET payload = EXCLUDED.payload, area_code = EXCLUDED.area_code,
                    classification = EXCLUDED.classification, updated_at = EXCLUDED.updated_at
                RETURNING public_id
                """, String.class, UUID.randomUUID(), nextPublicId(), suggestionRef, areaCode,
                classification.name(), json.writeValueAsString(payload), Timestamp.from(now), Timestamp.from(now));
        return find(publicId).orElseThrow();
    }

    /**
     * Queues what people decided on one request's proposals, or refreshes the row already waiting for it
     * (HELIX_PROPOSALS_DECIDED, V115).
     */
    public Row queueDecided(String enrichmentRef, String areaCode, Classification classification,
                            Map<String, Object> payload, Instant now) {
        var publicId = jdbc.queryForObject("""
                INSERT INTO helix_feedback (id, public_id, kind, subject_ref, area_code, classification, payload,
                    state, queued_at, updated_at)
                VALUES (?, ?, 'HELIX_PROPOSALS_DECIDED', ?, ?, ?, ?::jsonb, 'QUEUED', ?, ?)
                ON CONFLICT (subject_ref) WHERE kind = 'HELIX_PROPOSALS_DECIDED' AND state = 'QUEUED'
                DO UPDATE SET payload = EXCLUDED.payload, area_code = EXCLUDED.area_code,
                    classification = EXCLUDED.classification, updated_at = EXCLUDED.updated_at
                RETURNING public_id
                """, String.class, UUID.randomUUID(), nextPublicId(), enrichmentRef, areaCode,
                classification.name(), json.writeValueAsString(payload), Timestamp.from(now), Timestamp.from(now));
        return find(publicId).orElseThrow();
    }

    /** The newest row of a kind about a subject, whatever its state; empty when there is none. */
    public Optional<Row> latest(FeedbackKind kind, String subjectRef) {
        return rows("SELECT * FROM helix_feedback WHERE kind = ? AND subject_ref = ? ORDER BY updated_at DESC, "
                + "public_id DESC LIMIT 1", kind.name(), subjectRef).stream().findFirst();
    }

    public Optional<Row> find(String publicId) {
        return rows("SELECT * FROM helix_feedback WHERE public_id = ?", publicId).stream().findFirst();
    }

    /** The row, locked for the act about to change it. */
    public Optional<Row> lock(String publicId) {
        return rows("SELECT * FROM helix_feedback WHERE public_id = ? FOR UPDATE", publicId).stream().findFirst();
    }

    /** Newest first, narrowed by state and kind when given. */
    public List<Row> list(FeedbackState state, FeedbackKind kind, int limit) {
        var sql = new StringBuilder("SELECT * FROM helix_feedback WHERE 1 = 1");
        var args = new ArrayList<Object>();
        if (state != null) {
            sql.append(" AND state = ?");
            args.add(state.name());
        }
        if (kind != null) {
            sql.append(" AND kind = ?");
            args.add(kind.name());
        }
        sql.append(" ORDER BY queued_at DESC, public_id DESC LIMIT ?");
        args.add(limit);
        return rows(sql.toString(), args.toArray());
    }

    /** How many items stand in each state. */
    public Map<FeedbackState, Integer> countByState() {
        var out = new LinkedHashMap<FeedbackState, Integer>();
        for (var s : FeedbackState.values()) {
            out.put(s, 0);
        }
        jdbc.query("SELECT state, count(*) FROM helix_feedback GROUP BY state",
                rs -> {
                    out.put(FeedbackState.valueOf(rs.getString(1)), rs.getInt(2));
                });
        return out;
    }

    /** A person's act: the new state, who, when and why. */
    public void decide(UUID id, FeedbackState state, String by, String reason, Instant now) {
        jdbc.update("UPDATE helix_feedback SET state = ?, decided_by = ?, decided_at = ?, decision_reason = ?, "
                + "updated_at = ? WHERE id = ?", state.name(), by, Timestamp.from(now), reason, Timestamp.from(now), id);
    }

    /** QUEUED items, oldest first, locked and skipped by a concurrent sender. */
    public List<Row> dueForSending(int limit) {
        return rows("SELECT * FROM helix_feedback WHERE state = 'QUEUED' ORDER BY queued_at, public_id LIMIT ? "
                + "FOR UPDATE SKIP LOCKED", limit);
    }

    /**
     * QUEUED items of these classifications only, oldest first, read without a lock: the sender asks Helix with no
     * transaction open and marks each with {@link #markSentIfUnchanged}. An item queued under a higher ceiling than
     * today's never stands at the head of the queue in front of what may go.
     */
    public List<Row> dueForSending(int limit, List<Classification> admitted) {
        if (admitted.isEmpty()) {
            return List.of();
        }
        var names = admitted.stream().map(Enum::name).toArray(String[]::new);
        return jdbc.query(con -> {
            var ps = con.prepareStatement("SELECT * FROM helix_feedback WHERE state = 'QUEUED' "
                    + "AND classification = ANY (?) ORDER BY queued_at, public_id LIMIT ?");
            ps.setArray(1, con.createArrayOf("varchar", names));
            ps.setInt(2, limit);
            return ps;
        }, (rs, n) -> row(rs));
    }

    /** QUEUED → SENT, only if the row is still QUEUED and was not refreshed since {@code updatedAt}. */
    public boolean markSentIfUnchanged(UUID id, Instant updatedAt, String via, Instant now) {
        return jdbc.update("UPDATE helix_feedback SET state = 'SENT', sent_at = ?, sent_via = ?, updated_at = ? "
                + "WHERE id = ? AND state = 'QUEUED' AND updated_at = ?", Timestamp.from(now), via,
                Timestamp.from(now), id, Timestamp.from(updatedAt)) == 1;
    }

    public void markSent(UUID id, String via, Instant now) {
        jdbc.update("UPDATE helix_feedback SET state = 'SENT', sent_at = ?, sent_via = ?, updated_at = ? WHERE id = ?",
                Timestamp.from(now), via, Timestamp.from(now), id);
    }

    /** Items sent since {@code since}: what the hourly allowance counts. */
    public int sentSince(Instant since) {
        var n = jdbc.queryForObject("SELECT count(*) FROM helix_feedback WHERE sent_at >= ?", Integer.class,
                Timestamp.from(since));
        return n == null ? 0 : n;
    }

    private String nextPublicId() {
        var n = jdbc.queryForObject("SELECT nextval('helix_feedback_public_id_seq')", Long.class);
        return PublicIds.format(PREFIX, n);
    }

    private List<Row> rows(String sql, Object... args) {
        return jdbc.query(sql, (rs, n) -> row(rs), args);
    }

    private Row row(ResultSet rs) throws SQLException {
        return new Row(rs.getObject("id", UUID.class), rs.getString("public_id"),
                FeedbackKind.valueOf(rs.getString("kind")), rs.getString("subject_ref"),
                rs.getObject("subject_version", Long.class), rs.getString("area_code"),
                Classification.valueOf(rs.getString("classification")), json.readValue(rs.getString("payload"), MAP),
                FeedbackState.valueOf(rs.getString("state")), instant(rs, "queued_at"), instant(rs, "updated_at"),
                rs.getString("decided_by"), instant(rs, "decided_at"), rs.getString("decision_reason"),
                instant(rs, "sent_at"), rs.getString("sent_via"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        var ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }
}
