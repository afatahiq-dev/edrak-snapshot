package com.isc.edrak.withdrawal;

import com.isc.edrak.common.Classification;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Array;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * A point that kept changing, waiting for a person (ADR-081, decision 6).
 *
 * <p>The fourth withdrawal or supersession of one object in one session is
 * refused {@code ASK_A_PERSON}, and the object is put here, with every quote
 * of the session it was taken back on: what needs a person is the point, not
 * another wording. Written in a transaction of its own, so the refusal that
 * rolls the agent's call back leaves it standing; one row per object and
 * session, renewed when it is asked again.
 *
 * <p>Listed on What needs you while the version it names is still PROPOSED:
 * once a person decides that version, it is answered.
 */
@Component
public class WithdrawalAsks {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /**
     * What waits for a person.
     *
     * @param quotes the session's quotes on the object, oldest first, the refused call's last
     */
    public record Ask(ProposalKind kind, String ref, long version, String sessionId, String agentId, String title,
                      List<String> domainCodes, Classification classification, List<Withdrawal.Quote> quotes,
                      Instant askedAt) {
    }

    /** For each kind, whether a version of the ref is still PROPOSED: the ask is answered once it is not. */
    private static final String STILL_PROPOSED = """
            (a.kind = 'SERVICE' AND EXISTS (SELECT 1 FROM business_service_version v
                JOIN business_service o ON o.id = v.service_id
                WHERE o.public_id = a.ref AND v.version = a.version AND v.state = 'PROPOSED'))
            OR (a.kind = 'TRANSACTION_PATTERN' AND EXISTS (SELECT 1 FROM transaction_pattern_version v
                JOIN transaction_pattern o ON o.id = v.pattern_id
                WHERE o.public_id = a.ref AND v.version = a.version AND v.state = 'PROPOSED'))
            OR (a.kind = 'SOLUTION' AND EXISTS (SELECT 1 FROM solution_version v
                JOIN solution o ON o.id = v.solution_id
                WHERE o.public_id = a.ref AND v.version = a.version AND v.state = 'PROPOSED'))
            OR (a.kind = 'PAIN' AND EXISTS (SELECT 1 FROM pain_version v
                JOIN pain o ON o.id = v.pain_id
                WHERE o.public_id = a.ref AND v.version = a.version AND v.state = 'PROPOSED'))
            OR (a.kind = 'EXPERIENCE' AND EXISTS (SELECT 1 FROM experience_version v
                JOIN experience o ON o.id = v.experience_id
                WHERE o.public_id = a.ref AND v.version = a.version AND v.state = 'PROPOSED'))
            OR (a.kind = 'KNOWLEDGE' AND EXISTS (SELECT 1 FROM knowledge_version v
                JOIN knowledge_entry o ON o.id = v.knowledge_id
                WHERE o.public_id = a.ref AND v.version = a.version AND v.state = 'PROPOSED'))
            """;

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public WithdrawalAsks(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** Puts the object on What needs you, or renews what this session already put there. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void ask(Withdrawals.Proposal p, String sessionId, String agentId, List<Withdrawal.Quote> quotes) {
        var now = Timestamp.from(clock.instant());
        var domains = p.domainCodes() == null ? new String[0] : p.domainCodes().toArray(String[]::new);
        jdbc.update("""
                        INSERT INTO proposal_withdrawal_ask (id, kind, ref, version, session_public_id, agent_id, title,
                                                             domain_codes, classification, quotes, asked_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?)
                        ON CONFLICT (kind, ref, session_public_id) DO UPDATE
                        SET version = EXCLUDED.version, agent_id = EXCLUDED.agent_id, title = EXCLUDED.title,
                            domain_codes = EXCLUDED.domain_codes, classification = EXCLUDED.classification,
                            quotes = EXCLUDED.quotes, asked_at = EXCLUDED.asked_at
                        """, UUID.randomUUID(), p.kind().name(), p.ref(), p.version(), sessionId, agentId,
                p.title() == null || p.title().isBlank() ? p.ref() : p.title(), domains,
                (p.classification() == null ? Classification.INTERNAL : p.classification()).name(),
                Withdrawals.json(quotes), now);
    }

    /** What still waits: asks whose version is PROPOSED, that the caller may read, oldest first. */
    @Transactional(readOnly = true)
    public List<Ask> open(CallerIdentity caller) {
        if (!caller.mayReadProposals()) {
            return List.of();
        }
        return jdbc.query("SELECT a.* FROM proposal_withdrawal_ask a WHERE " + STILL_PROPOSED + " ORDER BY a.asked_at",
                        (rs, i) -> new Ask(ProposalKind.valueOf(rs.getString("kind")), rs.getString("ref"),
                                rs.getLong("version"), rs.getString("session_public_id"), rs.getString("agent_id"),
                                rs.getString("title"), strings(rs.getArray("domain_codes")),
                                Classification.valueOf(rs.getString("classification")),
                                List.of(JSON.readValue(rs.getString("quotes"), Withdrawal.Quote[].class)),
                                rs.getTimestamp("asked_at").toInstant()))
                .stream().filter(a -> caller.mayRead(a.classification())).toList();
    }

    private static List<String> strings(Array array) throws SQLException {
        return array == null ? List.of() : Arrays.stream((Object[]) array.getArray()).map(String::valueOf).toList();
    }
}
