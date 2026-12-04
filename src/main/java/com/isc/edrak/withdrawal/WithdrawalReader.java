package com.isc.edrak.withdrawal;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

/**
 * Reads the withdrawal of one version for the version entities' own
 * {@code getWithdrawal()} (ADR-081), so every view built from an entity
 * carries it without each caller looking it up. An entity is not a bean, so
 * the reader is reached through the one instance the context made; where no
 * context made one (a unit test of an entity), a withdrawal reads as none.
 */
@Component
public class WithdrawalReader {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static volatile WithdrawalReader current;

    private final JdbcTemplate jdbc;

    public WithdrawalReader(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        current = this;
    }

    static WithdrawalReader current() {
        return current;
    }

    /** The withdrawal recorded for the version, or null. */
    public Withdrawal find(ProposalKind kind, String ref, long version) {
        var found = jdbc.query("""
                        SELECT agent_id, session_public_id, reason, quotes::text AS quotes, created_at,
                               superseded_by_version
                        FROM proposal_withdrawal WHERE kind = ? AND ref = ? AND version = ?
                        """, (rs, i) -> new Withdrawal(rs.getString("agent_id"), rs.getString("session_public_id"),
                        rs.getString("reason"), List.of(JSON.readValue(rs.getString("quotes"), Withdrawal.Quote[].class)),
                        rs.getTimestamp("created_at").toInstant(),
                        rs.getObject("superseded_by_version") == null ? null : rs.getLong("superseded_by_version")),
                kind.name(), ref, version);
        return found.isEmpty() ? null : found.getFirst();
    }
}
