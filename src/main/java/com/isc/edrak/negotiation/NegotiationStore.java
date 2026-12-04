package com.isc.edrak.negotiation;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The negotiation register (V098): one row per negotiation with where it
 * stands, its rounds (immutable drafts), the parties' moves (immutable), and
 * the notices delivered to their sessions (once per party, kind and round).
 */
@Component
public class NegotiationStore {

    public static final String PREFIX = "NEG";

    /** An agent a negotiation is put to, and in which capacity. */
    public record Party(String role, String agentId) {
    }

    /**
     * A party no session could hear (V107): the parties present agree without it, and its notices stay owed.
     *
     * @param since  when EdrakQi recorded it absent (ISO instant)
     * @param reason why, in words: no session in the area ever, or none heard it within the wait
     */
    public record Absence(String role, String agentId, String since, String reason) {
    }

    /** One negotiation as stored. Timestamps are ISO strings or null. */
    public record Row(UUID id, String publicId, String painRef, String experienceRef, String opportunityRef,
                      String domainCode, NegotiationState state, int currentRound, List<Party> parties,
                      String openedBy, String openedVia, String openedAt, String updatedAt, Integer agreedRound,
                      String proposedExperienceRef, Long proposedExperienceVersion, String proposalRefused,
                      String endedAt, String endedBy, String endReason, List<Absence> absent) {

        public Row {
            absent = absent == null ? List.of() : List.copyOf(absent);
        }

        public Optional<Party> party(String agentId) {
            return agentId == null ? Optional.empty()
                    : parties.stream().filter(p -> p.agentId().equalsIgnoreCase(agentId)).findFirst();
        }

        /** Whether this party was recorded absent (and has not moved since). */
        public boolean isAbsent(Party party) {
            return absent.stream().anyMatch(a -> a.agentId().equalsIgnoreCase(party.agentId()));
        }

        /** The parties that take part: every party not recorded absent. */
        public List<Party> present() {
            return parties.stream().filter(p -> !isAbsent(p)).toList();
        }
    }

    /** One round: the draft offered, and how EdrakQi made it from the round before. */
    public record Round(int round, CandidateDraft draft, Integer revisesRound,
                        List<NegotiationRevision.Outcome> applied, List<NegotiationRevision.Outcome> notApplied,
                        String composedBy, String createdAt) {
    }

    /** What one party said to one round. */
    public record Move(int round, String kind, String partyRole, String agentId, String sessionId,
                       List<NegotiationRevision.Change> changes, List<String> reasons, List<String> quotes,
                       String createdAt) {
    }

    /** One notice delivered to one session of one party. */
    public record Notice(int round, String kind, String aboutAgentId, String agentId, String sessionId,
                         String interventionId, String deliveredAt, String acknowledgedAt) {
    }

    private static final TypeReference<List<Party>> PARTIES = new TypeReference<>() {
    };
    private static final TypeReference<List<NegotiationRevision.Outcome>> OUTCOMES = new TypeReference<>() {
    };
    private static final TypeReference<List<NegotiationRevision.Change>> CHANGES = new TypeReference<>() {
    };
    private static final TypeReference<List<String>> STRINGS = new TypeReference<>() {
    };
    private static final TypeReference<List<Absence>> ABSENCES = new TypeReference<>() {
    };

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public NegotiationStore(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public Row create(String painRef, String experienceRef, String opportunityRef, String domainCode,
                      List<Party> parties, String openedBy, String openedVia, Instant now) {
        return create(painRef, experienceRef, opportunityRef, domainCode, parties, List.of(), openedBy, openedVia, now);
    }

    /** The same, with the parties already known to be absent at opening (no session in the area ever). */
    public Row create(String painRef, String experienceRef, String opportunityRef, String domainCode,
                      List<Party> parties, List<Absence> absent, String openedBy, String openedVia, Instant now) {
        var n = jdbc.queryForObject("SELECT nextval('negotiation_public_id_seq')", Long.class);
        var publicId = com.isc.edrak.common.PublicIds.format(PREFIX, n);
        jdbc.update("""
                INSERT INTO negotiation (id, public_id, pain_ref, experience_ref, opportunity_ref, domain_code, state,
                    current_round, parties, opened_by, opened_via, opened_at, updated_at, absent_parties)
                VALUES (?, ?, ?, ?, ?, ?, 'OFFERED', 1, ?::jsonb, ?, ?, ?, ?, ?::jsonb)
                """, UUID.randomUUID(), publicId, painRef, experienceRef, opportunityRef, domainCode,
                json.writeValueAsString(parties), openedBy, openedVia, Timestamp.from(now), Timestamp.from(now),
                json.writeValueAsString(absent == null ? List.of() : absent));
        return find(publicId).orElseThrow();
    }

    public Optional<Row> find(String publicId) {
        return rows("SELECT * FROM negotiation WHERE public_id = ?", publicId).stream().findFirst();
    }

    /** The row, locked for the act about to change it. */
    public Optional<Row> lock(String publicId) {
        return rows("SELECT * FROM negotiation WHERE public_id = ? FOR UPDATE", publicId).stream().findFirst();
    }

    /** The open negotiation of a pain and experience (null experience: a new one), if there is one. */
    public Optional<Row> openFor(String painRef, String experienceRef) {
        return rows("SELECT * FROM negotiation WHERE pain_ref = ? AND coalesce(experience_ref, '') = ? "
                + "AND state IN ('OFFERED', 'COUNTERED', 'REVISED')", painRef, experienceRef == null ? ""
                : experienceRef).stream().findFirst();
    }

    /** Newest first, narrowed by state and pain when given. */
    public List<Row> list(NegotiationState state, String painRef, int limit) {
        return list(state, painRef, limit, 0);
    }

    /** As {@link #list(NegotiationState, String, int)}, skipping the {@code offset} newest. */
    public List<Row> list(NegotiationState state, String painRef, int limit, long offset) {
        var sql = new StringBuilder("SELECT * FROM negotiation WHERE 1 = 1");
        var args = new ArrayList<Object>();
        if (state != null) {
            sql.append(" AND state = ?");
            args.add(state.name());
        }
        if (painRef != null && !painRef.isBlank()) {
            sql.append(" AND pain_ref = ?");
            args.add(painRef.strip());
        }
        sql.append(" ORDER BY opened_at DESC, public_id DESC LIMIT ? OFFSET ?");
        args.add(limit);
        args.add(offset);
        return rows(sql.toString(), args.toArray());
    }

    /** Every open negotiation one of whose parties is this agent. */
    public List<Row> openWithParty(String agentId) {
        return rows("SELECT * FROM negotiation WHERE state IN ('OFFERED', 'COUNTERED', 'REVISED', 'AGREED') "
                + "AND EXISTS (SELECT 1 FROM jsonb_array_elements(parties) p WHERE lower(p ->> 'agentId') = lower(?)) "
                + "ORDER BY opened_at", agentId);
    }

    /** Open negotiations opened before {@code before}: those whose wait for an unheard party may be over. */
    public List<String> openOpenedBefore(Instant before) {
        return jdbc.queryForList("SELECT public_id FROM negotiation WHERE state IN ('OFFERED', 'COUNTERED', "
                + "'REVISED') AND opened_at < ? ORDER BY opened_at", String.class, Timestamp.from(before));
    }

    /** Open negotiations nobody has moved since {@code before}. */
    public List<String> staleBefore(Instant before) {
        return jdbc.queryForList("SELECT public_id FROM negotiation WHERE state IN ('OFFERED', 'COUNTERED', "
                + "'REVISED') AND updated_at < ? ORDER BY updated_at", String.class, Timestamp.from(before));
    }

    public void addRound(UUID negotiationId, int round, CandidateDraft draft, List<NegotiationRevision.Outcome> applied,
                         List<NegotiationRevision.Outcome> notApplied, String composedBy, Instant now) {
        jdbc.update("""
                INSERT INTO negotiation_round (id, negotiation_id, round, draft, revises_round, applied, not_applied,
                    composed_by, created_at)
                VALUES (?, ?, ?, ?::jsonb, ?, ?::jsonb, ?::jsonb, ?, ?)
                """, UUID.randomUUID(), negotiationId, round, json.writeValueAsString(draft),
                round == 1 ? null : round - 1, json.writeValueAsString(applied == null ? List.of() : applied),
                json.writeValueAsString(notApplied == null ? List.of() : notApplied), composedBy, Timestamp.from(now));
    }

    public List<Round> rounds(UUID negotiationId) {
        return jdbc.query("SELECT * FROM negotiation_round WHERE negotiation_id = ? ORDER BY round",
                (rs, i) -> new Round(rs.getInt("round"), json.readValue(rs.getString("draft"), CandidateDraft.class),
                        rs.getObject("revises_round") == null ? null : rs.getInt("revises_round"),
                        json.readValue(rs.getString("applied"), OUTCOMES),
                        json.readValue(rs.getString("not_applied"), OUTCOMES), rs.getString("composed_by"),
                        ts(rs, "created_at")), negotiationId);
    }

    public Round round(UUID negotiationId, int round) {
        return rounds(negotiationId).stream().filter(r -> r.round() == round).findFirst().orElseThrow();
    }

    public void addMove(UUID negotiationId, int round, String kind, Party party, String sessionId,
                        List<NegotiationRevision.Change> changes, List<String> reasons, List<String> quotes,
                        Instant now) {
        jdbc.update("""
                INSERT INTO negotiation_move (id, negotiation_id, round, kind, party_role, agent_id, session_public_id,
                    changes, reasons, quotes, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?::jsonb, ?)
                """, UUID.randomUUID(), negotiationId, round, kind, party.role(), party.agentId(), sessionId,
                json.writeValueAsString(changes == null ? List.of() : changes),
                json.writeValueAsString(reasons == null ? List.of() : reasons),
                json.writeValueAsString(quotes == null ? List.of() : quotes), Timestamp.from(now));
    }

    public List<Move> moves(UUID negotiationId) {
        return jdbc.query("SELECT * FROM negotiation_move WHERE negotiation_id = ? ORDER BY round, created_at",
                (rs, i) -> new Move(rs.getInt("round"), rs.getString("kind"), rs.getString("party_role"),
                        rs.getString("agent_id"), rs.getString("session_public_id"),
                        json.readValue(rs.getString("changes"), CHANGES), json.readValue(rs.getString("reasons"), STRINGS),
                        json.readValue(rs.getString("quotes"), STRINGS), ts(rs, "created_at")), negotiationId);
    }

    /** Claims the notice for this party; false when it was already delivered (by this or another session). */
    public boolean claimNotice(UUID negotiationId, int round, String kind, String aboutAgentId, String agentId,
                               String sessionId, Instant now) {
        return jdbc.update("""
                INSERT INTO negotiation_notice (id, negotiation_id, round, kind, about_agent_id, agent_id,
                    session_public_id, delivered_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (negotiation_id, round, kind, about_agent_id, agent_id) DO NOTHING
                """, UUID.randomUUID(), negotiationId, round, kind, aboutAgentId == null ? "" : aboutAgentId,
                agentId.toLowerCase(java.util.Locale.ROOT), sessionId, Timestamp.from(now)) == 1;
    }

    public void noticeRaised(UUID negotiationId, int round, String kind, String aboutAgentId, String agentId,
                             String interventionId) {
        jdbc.update("UPDATE negotiation_notice SET intervention_id = ? WHERE negotiation_id = ? AND round = ? "
                        + "AND kind = ? AND about_agent_id = ? AND agent_id = ?", interventionId, negotiationId, round,
                kind, aboutAgentId == null ? "" : aboutAgentId, agentId.toLowerCase(java.util.Locale.ROOT));
    }

    public boolean noticed(UUID negotiationId, int round, String kind, String aboutAgentId, String agentId) {
        var n = jdbc.queryForObject("SELECT count(*) FROM negotiation_notice WHERE negotiation_id = ? AND round = ? "
                        + "AND kind = ? AND about_agent_id = ? AND agent_id = ?", Long.class, negotiationId, round, kind,
                aboutAgentId == null ? "" : aboutAgentId, agentId.toLowerCase(java.util.Locale.ROOT));
        return n != null && n > 0;
    }

    /** Whether any notice of this negotiation, of any kind or round, reached one of the agent's sessions. */
    public boolean heardAnything(UUID negotiationId, String agentId) {
        var n = jdbc.queryForObject("SELECT count(*) FROM negotiation_notice WHERE negotiation_id = ? AND agent_id = ?",
                Long.class, negotiationId, agentId.toLowerCase(java.util.Locale.ROOT));
        return n != null && n > 0;
    }

    public List<Notice> notices(UUID negotiationId) {
        return jdbc.query("SELECT * FROM negotiation_notice WHERE negotiation_id = ? ORDER BY round, delivered_at",
                (rs, i) -> new Notice(rs.getInt("round"), rs.getString("kind"), rs.getString("about_agent_id"),
                        rs.getString("agent_id"), rs.getString("session_public_id"), rs.getString("intervention_id"),
                        ts(rs, "delivered_at"), ts(rs, "acknowledged_at")), negotiationId);
    }

    /** A party acknowledged the OFFER intervention that carried a round: its receipt. */
    public int offerAcknowledged(String publicId, String agentId, Instant now) {
        return jdbc.update("UPDATE negotiation_notice n SET acknowledged_at = ? FROM negotiation g "
                + "WHERE g.id = n.negotiation_id AND g.public_id = ? AND n.kind = 'OFFER' AND n.agent_id = ? "
                + "AND n.acknowledged_at IS NULL", Timestamp.from(now), publicId,
                agentId == null ? "" : agentId.toLowerCase(java.util.Locale.ROOT));
    }

    public void moveTo(UUID id, NegotiationState state, int round, Instant now) {
        jdbc.update("UPDATE negotiation SET state = ?, current_round = ?, updated_at = ?, "
                + "record_version = record_version + 1 WHERE id = ?", state.name(), round, Timestamp.from(now), id);
    }

    public void agreed(UUID id, int round, Instant now) {
        jdbc.update("UPDATE negotiation SET state = 'AGREED', agreed_round = ?, updated_at = ?, "
                + "record_version = record_version + 1 WHERE id = ?", round, Timestamp.from(now), id);
    }

    public void proposed(UUID id, String experienceRef, Long version, String refused, Instant now) {
        jdbc.update("UPDATE negotiation SET proposed_experience_ref = ?, proposed_experience_version = ?, "
                + "proposal_refused = ?, updated_at = ?, record_version = record_version + 1 WHERE id = ?",
                experienceRef, version, refused, Timestamp.from(now), id);
    }

    /**
     * Who did not take part, as it now stands (an absence added, or cleared when the party moved after all).
     * Not a move: {@code updated_at} is left alone, so recording an absence does not put off the expiry.
     */
    public void absent(UUID id, List<Absence> absent) {
        jdbc.update("UPDATE negotiation SET absent_parties = ?::jsonb, record_version = record_version + 1 "
                + "WHERE id = ?", json.writeValueAsString(absent), id);
    }

    public void ended(UUID id, NegotiationState state, String by, String reason, Instant now) {
        jdbc.update("UPDATE negotiation SET state = ?, ended_at = ?, ended_by = ?, end_reason = ?, updated_at = ?, "
                + "record_version = record_version + 1 WHERE id = ?", state.name(), Timestamp.from(now), by, reason,
                Timestamp.from(now), id);
    }

    // ── mapping ───────────────────────────────────────────────────────────

    private List<Row> rows(String sql, Object... args) {
        return jdbc.query(sql, (rs, i) -> row(rs), args);
    }

    private Row row(ResultSet rs) throws SQLException {
        return new Row((UUID) rs.getObject("id"), rs.getString("public_id"), rs.getString("pain_ref"),
                rs.getString("experience_ref"), rs.getString("opportunity_ref"), rs.getString("domain_code"),
                NegotiationState.valueOf(rs.getString("state")), rs.getInt("current_round"),
                json.readValue(rs.getString("parties"), PARTIES), rs.getString("opened_by"),
                rs.getString("opened_via"), ts(rs, "opened_at"), ts(rs, "updated_at"),
                rs.getObject("agreed_round") == null ? null : rs.getInt("agreed_round"),
                rs.getString("proposed_experience_ref"),
                rs.getObject("proposed_experience_version") == null ? null : rs.getLong("proposed_experience_version"),
                rs.getString("proposal_refused"), ts(rs, "ended_at"), rs.getString("ended_by"),
                rs.getString("end_reason"), json.readValue(rs.getString("absent_parties"), ABSENCES));
    }

    private static String ts(ResultSet rs, String column) throws SQLException {
        var t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant().toString();
    }
}
