package com.isc.edrak.withdrawal;

import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.pain.PainRegister;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.AgentSessionRepository;
import com.isc.edrak.session.AgentSessionService;
import com.isc.edrak.session.OriginSession;
import com.isc.edrak.session.SessionNotFoundException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A test run is withdrawn, not judged (ADR-082; the manufacturing audit of 25
 * October 2026, finding 1). A validator says a conversation was an integration
 * test, and in one act:
 * <ol>
 *   <li>the session is marked a test run ({@link AgentSessionService#markTestRun}),
 *       sealed or not, and closed unsealed if it is still open: it stops being
 *       a source, demand, a line on What needs you or a reason to ask Helix;</li>
 *   <li>every version it proposed that still waits, of the six kinds an agent
 *       may withdraw, goes PROPOSED → WITHDRAWN through its own register's
 *       withdrawal (validation record WITHDRAW, audit, {@code <KIND>_WITHDRAWN}),
 *       with {@code proposal_withdrawal.test_run_by} naming the validator;</li>
 *   <li>every pain relationship it proposed that still waits is archived.</li>
 * </ol>
 * WITHDRAWN rather than REJECTED: nobody judged what a test said, and Helix is
 * never told its ideas were rejected because a test repeated them. What a
 * person already decided stays decided. Where it was proposed is the session
 * its {@code <KIND>_PROPOSED} event carries ({@link OriginSession}), the record
 * the agents' own withdrawals go by.
 */
@Service
public class TestRunWithdrawal {

    /** The six kinds and the pain relationship, as the act counts them. */
    public static final String PAIN_RELATIONSHIP = "PAIN_RELATIONSHIP";

    /**
     * What the act would do, or did: the session, and per kind how many versions are still PROPOSED (or were
     * withdrawn) and how many a person already decided (left as they are).
     */
    public record Outcome(String sessionId, String agentId, String state, boolean sealed, boolean testRun,
                          String testRunBy, String testRunReason, Map<String, Integer> pending,
                          Map<String, Integer> decided) {

        public int pendingTotal() {
            return pending.values().stream().mapToInt(Integer::intValue).sum();
        }
    }

    private record Proposed(String kind, String ref, long version) {
    }

    private final AgentSessionService sessions;
    private final AgentSessionRepository sessionRepository;
    private final ProposalWithdrawals withdrawals;
    private final PainRegister pains;
    private final JdbcTemplate jdbc;

    public TestRunWithdrawal(AgentSessionService sessions, AgentSessionRepository sessionRepository,
                             ProposalWithdrawals withdrawals, PainRegister pains, JdbcTemplate jdbc) {
        this.sessions = sessions;
        this.sessionRepository = sessionRepository;
        this.withdrawals = withdrawals;
        this.pains = pains;
        this.jdbc = jdbc;
    }

    /** What withdrawing {@code sessionId} as a test run would do. Writes nothing. */
    @Transactional(readOnly = true)
    public Outcome preview(String sessionId, CallerIdentity caller) {
        requireValidator(caller);
        var id = normalise(sessionId);
        var session = sessionRepository.findByPublicId(id).orElseThrow(() -> new SessionNotFoundException(id));
        var pending = new LinkedHashMap<String, Integer>();
        var decided = new LinkedHashMap<String, Integer>();
        for (var p : proposedIn(id)) {
            if (stillProposed(p)) {
                pending.merge(p.kind(), 1, Integer::sum);
            } else {
                decided.merge(p.kind(), 1, Integer::sum);
            }
        }
        return new Outcome(id, session.getAgentId(), session.getState().name(), session.getSealedArtifactId() != null,
                session.isTestRun(), session.getTestRunBy(), session.getTestRunReason(), pending, decided);
    }

    /**
     * Marks {@code sessionId} a test run and withdraws what it proposed that
     * still waits, in one transaction: all of it, or, on any refusal, none.
     */
    @Transactional
    public Outcome withdraw(String sessionId, String reason, CallerIdentity caller) {
        requireValidator(caller);
        var id = normalise(sessionId);
        var why = reason == null ? "" : reason.strip();
        var session = sessions.markTestRun(id, why, caller);
        var said = "Integration test output (ADR-082): " + why;
        var withdrawn = new LinkedHashMap<String, Integer>();
        var decided = new LinkedHashMap<String, Integer>();
        for (var p : proposedIn(id)) {
            if (!stillProposed(p)) {
                decided.merge(p.kind(), 1, Integer::sum);
                continue;
            }
            if (PAIN_RELATIONSHIP.equals(p.kind())) {
                pains.archiveRelationshipOfTestRun(p.ref(), said, caller);
            } else {
                withdrawals.withdrawTestRun(id, p.ref(), p.version(), said, caller);
            }
            withdrawn.merge(p.kind(), 1, Integer::sum);
        }
        return new Outcome(id, session.getAgentId(), session.getState().name(), session.getSealedArtifactId() != null,
                true, session.getTestRunBy(), session.getTestRunReason(), withdrawn, decided);
    }

    /**
     * Every version the session proposed, of the six kinds and the pain
     * relationship, oldest first: one per PROPOSED event naming the session as
     * its origin. A version proposed twice in it is counted once.
     */
    private List<Proposed> proposedIn(String sessionId) {
        var out = new ArrayList<Proposed>();
        var kinds = new ArrayList<String>();
        for (var k : ProposalKind.values()) {
            kinds.add(k.proposedEvent().name());
        }
        kinds.add(PAIN_RELATIONSHIP + "_PROPOSED");
        jdbc.query("""
                        SELECT DISTINCT ON (event_type, aggregate_id, aggregate_version)
                               event_type, aggregate_public_id, aggregate_version, occurred_at
                        FROM outbox_event
                        WHERE payload ->> 'originSession' = ? AND event_type = any(?)
                          AND aggregate_public_id IS NOT NULL
                        ORDER BY event_type, aggregate_id, aggregate_version, occurred_at
                        """, rs -> {
                    var type = rs.getString("event_type");
                    var kind = type.substring(0, type.length() - "_PROPOSED".length());
                    out.add(new Proposed(kind, rs.getString("aggregate_public_id"),
                            rs.getObject("aggregate_version") == null ? 0 : rs.getLong("aggregate_version")));
                }, sessionId, kinds.toArray(String[]::new));
        return out;
    }

    /** Whether the version still waits for a person; the state read from its own table. */
    private boolean stillProposed(Proposed p) {
        var sql = switch (p.kind()) {
            case "SERVICE" -> "SELECT v.state FROM business_service_version v JOIN business_service o "
                    + "ON o.id = v.service_id WHERE o.public_id = ? AND v.version = ?";
            case "TRANSACTION_PATTERN" -> "SELECT v.state FROM transaction_pattern_version v JOIN transaction_pattern o "
                    + "ON o.id = v.pattern_id WHERE o.public_id = ? AND v.version = ?";
            case "SOLUTION" -> "SELECT v.state FROM solution_version v JOIN solution o "
                    + "ON o.id = v.solution_id WHERE o.public_id = ? AND v.version = ?";
            case "PAIN" -> "SELECT v.state FROM pain_version v JOIN pain o "
                    + "ON o.id = v.pain_id WHERE o.public_id = ? AND v.version = ?";
            case "EXPERIENCE" -> "SELECT v.state FROM experience_version v JOIN experience o "
                    + "ON o.id = v.experience_id WHERE o.public_id = ? AND v.version = ?";
            case "KNOWLEDGE" -> "SELECT v.state FROM knowledge_version v JOIN knowledge_entry o "
                    + "ON o.id = v.knowledge_id WHERE o.public_id = ? AND v.version = ?";
            case PAIN_RELATIONSHIP -> "SELECT state FROM pain_relationship WHERE public_id = ? AND ? >= 0";
            default -> throw new IllegalStateException("Not a kind a test run withdraws: " + p.kind());
        };
        var states = jdbc.queryForList(sql, String.class, p.ref(), p.version());
        return !states.isEmpty() && "PROPOSED".equals(states.getFirst());
    }

    private static void requireValidator(CallerIdentity caller) {
        if (caller.isAgent() || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            throw new NotAuthorizedException("Withdrawing a test run is a human validator's act (ADR-082).");
        }
    }

    private static String normalise(String sessionId) {
        return sessionId == null ? "" : sessionId.strip().toUpperCase(Locale.ROOT);
    }
}
