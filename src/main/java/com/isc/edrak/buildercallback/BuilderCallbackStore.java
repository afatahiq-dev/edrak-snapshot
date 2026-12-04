package com.isc.edrak.buildercallback;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The events EdrakQi owes the builder's callback endpoint (V161, ADR-101): PENDING until a POST is answered 2xx
 * (DELIVERED) or the attempts run out (PARKED). A row is claimed, one at a time, before it is sent: its
 * {@code next_attempt_at} moves past the send's longest possible duration and {@code claimed_by} names the sender, so
 * the after-commit attempt and the worker never send the same event at once, and a sender whose lease ran out cannot
 * record over the one that holds it now. The builder dedupes on the event id all the same.
 */
@Component
public class BuilderCallbackStore {

    public static final String PENDING = "PENDING";
    public static final String DELIVERED = "DELIVERED";
    public static final String PARKED = "PARKED";

    /**
     * One event for the builder.
     *
     * @param lastError the last failure, truncated; never the URL or the secret
     */
    public record Callback(UUID eventId, String eventType, String buildRef, Map<String, Object> payload, String state,
                           int attempts, String nextAttemptAt, Integer lastStatus, String lastError,
                           String lastAttemptAt, String createdAt, String deliveredAt) {
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public BuilderCallbackStore(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public void insert(UUID eventId, String eventType, String buildRef, Map<String, Object> payload, Instant now) {
        jdbc.update("INSERT INTO builder_callback (event_id, event_type, build_ref, payload, state, attempts, "
                        + "next_attempt_at, created_at) VALUES (?, ?, ?, ?::jsonb, ?, 0, ?, ?)",
                eventId, eventType, buildRef, json.writeValueAsString(payload), PENDING, Timestamp.from(now),
                Timestamp.from(now));
    }

    /**
     * Claims one event for {@code token} if it is PENDING and due: its next attempt moves to {@code leaseUntil}, and
     * only the holder of the claim may record what came of the send.
     */
    public Optional<Callback> claim(UUID eventId, UUID token, Instant now, Instant leaseUntil) {
        return rows("UPDATE builder_callback SET next_attempt_at = ?, claimed_by = ? WHERE event_id = ? "
                        + "AND state = 'PENDING' AND next_attempt_at <= ? RETURNING *",
                Timestamp.from(leaseUntil), token, eventId, Timestamp.from(now)).stream().findFirst();
    }

    /**
     * Claims the PENDING event due longest, if any, for {@code token}; a row another sender is claiming is skipped.
     * One at a time, so a claim's lease is always sized for the one send it covers.
     */
    public Optional<Callback> claimNext(UUID token, Instant now, Instant leaseUntil) {
        return rows("UPDATE builder_callback SET next_attempt_at = ?, claimed_by = ? WHERE event_id = (SELECT event_id "
                        + "FROM builder_callback WHERE state = 'PENDING' AND next_attempt_at <= ? ORDER BY next_attempt_at "
                        + "LIMIT 1 FOR UPDATE SKIP LOCKED) RETURNING *",
                Timestamp.from(leaseUntil), token, Timestamp.from(now)).stream().findFirst();
    }

    /** The POST was answered 2xx; false when {@code token} no longer holds the claim. */
    public boolean delivered(UUID eventId, UUID token, int attempts, int status, Instant now) {
        return jdbc.update("UPDATE builder_callback SET state = 'DELIVERED', attempts = ?, last_status = ?, "
                        + "last_error = NULL, last_attempt_at = ?, delivered_at = ?, claimed_by = NULL "
                        + "WHERE event_id = ? AND state = 'PENDING' AND claimed_by = ?",
                attempts, status, Timestamp.from(now), Timestamp.from(now), eventId, token) == 1;
    }

    /** The POST failed: tried again at {@code nextAttemptAt}, or PARKED; false when {@code token} lost the claim. */
    public boolean failed(UUID eventId, UUID token, int attempts, Integer status, String error, Instant now,
                          Instant nextAttemptAt, boolean parked) {
        return jdbc.update("UPDATE builder_callback SET state = ?, attempts = ?, last_status = ?, last_error = ?, "
                        + "last_attempt_at = ?, next_attempt_at = ?, claimed_by = NULL "
                        + "WHERE event_id = ? AND state = 'PENDING' AND claimed_by = ?",
                parked ? PARKED : PENDING, attempts, status, error, Timestamp.from(now),
                Timestamp.from(nextAttemptAt), eventId, token) == 1;
    }

    /** A send interrupted in flight: due again at once, unclaimed, no attempt counted; false when not the holder. */
    public boolean release(UUID eventId, UUID token, Instant now) {
        return jdbc.update("UPDATE builder_callback SET next_attempt_at = ?, claimed_by = NULL WHERE event_id = ? "
                + "AND state = 'PENDING' AND claimed_by = ?", Timestamp.from(now), eventId, token) == 1;
    }

    /** A PARKED event back in the queue, its attempts reset and due now; false when it was not PARKED. */
    public boolean requeue(UUID eventId, Instant now) {
        return jdbc.update("UPDATE builder_callback SET state = 'PENDING', attempts = 0, next_attempt_at = ?, "
                + "claimed_by = NULL WHERE event_id = ? AND state = 'PARKED'", Timestamp.from(now), eventId) == 1;
    }

    public Optional<Callback> find(UUID eventId) {
        return rows("SELECT * FROM builder_callback WHERE event_id = ?", eventId).stream().findFirst();
    }

    /** A build request's events, oldest first. */
    public List<Callback> forBuild(String buildRef) {
        return rows("SELECT * FROM builder_callback WHERE build_ref = ? ORDER BY created_at, event_id", buildRef);
    }

    /** The latest events, newest first; in one state when {@code state} is given. */
    public List<Callback> recent(String state, int limit) {
        return state == null
                ? rows("SELECT * FROM builder_callback ORDER BY created_at DESC LIMIT ?", limit)
                : rows("SELECT * FROM builder_callback WHERE state = ? ORDER BY created_at DESC LIMIT ?", state, limit);
    }

    private List<Callback> rows(String sql, Object... args) {
        return jdbc.query(sql, (rs, i) -> row(rs), args);
    }

    @SuppressWarnings("unchecked")
    private Callback row(ResultSet rs) throws SQLException {
        var status = rs.getObject("last_status");
        return new Callback(rs.getObject("event_id", UUID.class), rs.getString("event_type"), rs.getString("build_ref"),
                json.readValue(rs.getString("payload"), Map.class), rs.getString("state"), rs.getInt("attempts"),
                at(rs.getTimestamp("next_attempt_at")), status == null ? null : ((Number) status).intValue(),
                rs.getString("last_error"), at(rs.getTimestamp("last_attempt_at")), at(rs.getTimestamp("created_at")),
                at(rs.getTimestamp("delivered_at")));
    }

    private static String at(Timestamp t) {
        return t == null ? null : t.toInstant().toString();
    }
}
