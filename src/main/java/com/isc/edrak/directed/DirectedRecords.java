package com.isc.edrak.directed;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The directed session's side records (V076): turns kept but never used,
 * what consent withdrawal did to objects, and suspensions of an agent's right
 * to drive. Plain rows, written in the caller's transaction.
 */
@Component
public class DirectedRecords {

    private final JdbcTemplate jdbc;

    public DirectedRecords(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Keeps a turn out of the transcript (§14 above the ceiling, §10.3 a second speaker). Idempotent by turn. */
    public boolean withhold(UUID directedSessionId, String turnRef, String reason, String speakerFunction, String text,
                            Instant spokenAt, Instant now) {
        return jdbc.update("""
                insert into directed_withheld_turn (id, directed_session_id, turn_ref, reason, speaker_function, text,
                                                    spoken_at, recorded_at)
                values (?, ?, ?, ?, ?, ?, ?, ?) on conflict (directed_session_id, turn_ref) do nothing
                """, UUID.randomUUID(), directedSessionId, turnRef, reason, speakerFunction, text,
                Timestamp.from(spokenAt), Timestamp.from(now)) > 0;
    }

    public boolean withheld(UUID directedSessionId, String turnRef) {
        var n = jdbc.queryForObject("select count(*) from directed_withheld_turn where directed_session_id = ? and turn_ref = ?",
                Long.class, directedSessionId, turnRef);
        return n != null && n > 0;
    }

    public List<Map<String, Object>> withheldTurns(UUID directedSessionId) {
        return jdbc.queryForList("""
                select turn_ref as "turnRef", reason, speaker_function as "speakerFunction", spoken_at as "spokenAt"
                from directed_withheld_turn where directed_session_id = ? order by recorded_at
                """, directedSessionId);
    }

    /** A lifecycle note on an object that quotes a session whose consent was withdrawn (§12.4, D-6). */
    public void flag(UUID directedSessionId, String objectType, String objectPublicId, Long objectVersion,
                     String disposition, String reason, Instant now) {
        jdbc.update("""
                insert into directed_consent_flag (id, directed_session_id, object_type, object_public_id, object_version,
                                                   disposition, reason, flagged_at)
                values (?, ?, ?, ?, ?, ?, ?, ?)
                on conflict (directed_session_id, object_type, object_public_id, coalesce(object_version, -1)) do nothing
                """, UUID.randomUUID(), directedSessionId, objectType, objectPublicId, objectVersion, disposition, reason,
                Timestamp.from(now));
    }

    public List<Map<String, Object>> flags(UUID directedSessionId) {
        return jdbc.queryForList("""
                select object_type as "objectType", object_public_id as "objectPublicId",
                       object_version as "objectVersion", disposition, reason, flagged_at as "flaggedAt",
                       reviewed_by as "reviewedBy", reviewed_at as "reviewedAt", review_note as "reviewNote"
                from directed_consent_flag where directed_session_id = ? order by flagged_at, object_public_id
                """, directedSessionId);
    }

    /** Every consent-withdrawal flag no person has reviewed yet, with its session (D-6; What needs you). */
    public List<Map<String, Object>> flagsAwaitingReview() {
        return jdbc.queryForList("""
                select d.session_public_id as "session", d.agent_id as "agentId", f.object_type as "objectType",
                       f.object_public_id as "objectPublicId", f.object_version as "objectVersion",
                       f.disposition, f.reason, f.flagged_at as "flaggedAt"
                from directed_consent_flag f join directed_session d on d.id = f.directed_session_id
                where f.reviewed_at is null order by f.flagged_at, f.object_public_id
                """);
    }

    /** A person reviewed the flags a session holds on one object. Returns how many. */
    public int review(UUID directedSessionId, String objectPublicId, String by, String note, Instant now) {
        return jdbc.update("""
                update directed_consent_flag set reviewed_by = ?, reviewed_at = ?, review_note = ?
                where directed_session_id = ? and object_public_id = ? and reviewed_at is null
                """, by, Timestamp.from(now), note, directedSessionId, objectPublicId);
    }

    /** Every open suspension (EOC-001 art. 14 (4); What needs you). */
    public List<Suspension> openSuspensions() {
        return jdbc.query("""
                select agent_id, session_public_id, breaches, reason, suspended_at from agent_drive_suspension
                where restored_at is null order by suspended_at
                """, (rs, i) -> new Suspension(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getString(4),
                rs.getTimestamp(5).toInstant()));
    }

    /** Objects whose quotes a seal of this session already bound: a person may have confirmed them since. */
    public List<Map<String, Object>> boundTo(UUID sealedArtifactId) {
        return jdbc.queryForList("""
                select distinct r.object_type as "objectType", r.object_public_id as "objectPublicId",
                       r.object_version as "objectVersion"
                from object_source_ref r join source_fragment f on f.id = r.source_fragment_id
                where f.source_artifact_id = ?
                """, sealedArtifactId);
    }

    public record Suspension(String agentId, String sessionPublicId, int breaches, String reason, Instant suspendedAt) {
    }

    public Optional<Suspension> openSuspension(String agentId) {
        return jdbc.query("""
                select agent_id, session_public_id, breaches, reason, suspended_at from agent_drive_suspension
                where agent_id = ? and restored_at is null
                """, (rs, i) -> new Suspension(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getString(4),
                rs.getTimestamp(5).toInstant()), agentId).stream().findFirst();
    }

    /** EOC-001 art. 14 (4). Returns false when the agent is already suspended. */
    public boolean suspend(String agentId, String sessionPublicId, int breaches, String reason, Instant now) {
        return jdbc.update("""
                insert into agent_drive_suspension (id, agent_id, session_public_id, breaches, reason, suspended_at)
                values (?, ?, ?, ?, ?, ?) on conflict (agent_id) where restored_at is null do nothing
                """, UUID.randomUUID(), agentId, sessionPublicId, breaches, reason, Timestamp.from(now)) > 0;
    }

    /** A person reviewed the breaches: the right to drive is restored. Returns false when nothing was suspended. */
    public boolean restore(String agentId, String by, String reason, Instant now) {
        return jdbc.update("""
                update agent_drive_suspension set restored_by = ?, restored_at = ?, restore_reason = ?
                where agent_id = ? and restored_at is null
                """, by, Timestamp.from(now), reason, agentId) > 0;
    }
}
