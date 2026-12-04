package com.isc.edrak.withdrawal;

import com.isc.edrak.experience.ExperienceLifecycleService;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.knowledge.KnowledgeLifecycleService;
import com.isc.edrak.pain.PainRegister;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.OriginSession;
import com.isc.edrak.solution.SolutionRegister;
import com.isc.edrak.transaction.ServiceRegister;
import com.isc.edrak.transaction.TransactionPatternRegister;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;

/**
 * {@code edrak.withdraw_proposal} (ADR-081, decisions 1 and 3): the one door
 * an agent withdraws its own pending proposal through, routed by the
 * reference's prefix to the register that owns it. Every rule is the
 * register's and {@link Withdrawals}'; this only names which register, binds
 * the session as the act's origin ({@link OriginSession}, so the
 * {@code <KIND>_WITHDRAWN} event carries it), and reads back what a
 * conversation took back.
 */
@Service
public class ProposalWithdrawals {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /**
     * One withdrawal of a session, as the conversation's reader sees it: which
     * proposal, why, and the turns the person took it back in.
     */
    public record InSession(String kind, String ref, Long version, String reason, List<Withdrawal.Quote> quotes,
                            String agentId, Long supersededByVersion, Instant at) {
    }

    private final ObjectProvider<ServiceRegister> services;
    private final ObjectProvider<TransactionPatternRegister> patterns;
    private final ObjectProvider<SolutionRegister> solutions;
    private final ObjectProvider<PainRegister> pains;
    private final ObjectProvider<ExperienceLifecycleService> experiences;
    private final ObjectProvider<KnowledgeLifecycleService> knowledge;
    private final JdbcTemplate jdbc;

    public ProposalWithdrawals(ObjectProvider<ServiceRegister> services,
                               ObjectProvider<TransactionPatternRegister> patterns,
                               ObjectProvider<SolutionRegister> solutions, ObjectProvider<PainRegister> pains,
                               ObjectProvider<ExperienceLifecycleService> experiences,
                               ObjectProvider<KnowledgeLifecycleService> knowledge, JdbcTemplate jdbc) {
        this.services = services;
        this.patterns = patterns;
        this.solutions = solutions;
        this.pains = pains;
        this.experiences = experiences;
        this.knowledge = knowledge;
        this.jdbc = jdbc;
    }

    /** Withdraws {@code ref} version {@code version} on the person's words, or refuses with the code that says why. */
    public Withdrawals.Withdrawn withdraw(String sessionId, String ref, Long version, String reason,
                                         List<String> sourceQuotes, CallerIdentity caller) {
        var kind = ProposalKind.of(ref);
        if (version == null || version < 1) {
            throw new RefusedException("VERSION_REQUIRED", 422, "A withdrawal names the pending version the person "
                    + "took back.", "Send the version the propose tool gave you.", "version");
        }
        var normalised = ProposalKind.normalise(ref);
        var request = new Withdrawals.Request(sessionId, reason, sourceQuotes);
        return OriginSession.in(sessionId == null ? null : sessionId.strip(), () -> switch (kind) {
            case SERVICE -> services.getObject().withdraw(normalised, version, request, caller);
            case TRANSACTION_PATTERN -> patterns.getObject().withdraw(normalised, version, request, caller);
            case SOLUTION -> solutions.getObject().withdraw(normalised, version, request, caller);
            case PAIN -> pains.getObject().withdraw(normalised, version, request, caller);
            case EXPERIENCE -> experiences.getObject().withdraw(normalised, version, request, caller);
            case KNOWLEDGE -> knowledge.getObject().withdraw(normalised, version, request, caller);
        });
    }

    /**
     * A test run's pending proposal withdrawn with it by a validator (ADR-082; {@link TestRunWithdrawal}): through
     * the same register path as an agent's withdrawal, with {@link Withdrawals#require} checking the test run instead
     * of the person's word.
     */
    public Withdrawals.Withdrawn withdrawTestRun(String sessionId, String ref, long version, String reason,
                                                CallerIdentity caller) {
        var kind = ProposalKind.of(ref);
        var normalised = ProposalKind.normalise(ref);
        var request = Withdrawals.Request.testRun(sessionId, reason);
        return OriginSession.in(sessionId, () -> switch (kind) {
            case SERVICE -> services.getObject().withdraw(normalised, version, request, caller);
            case TRANSACTION_PATTERN -> patterns.getObject().withdraw(normalised, version, request, caller);
            case SOLUTION -> solutions.getObject().withdraw(normalised, version, request, caller);
            case PAIN -> pains.getObject().withdraw(normalised, version, request, caller);
            case EXPERIENCE -> experiences.getObject().withdraw(normalised, version, request, caller);
            case KNOWLEDGE -> knowledge.getObject().withdraw(normalised, version, request, caller);
        });
    }

    /** What was taken back in a session, oldest first: the turns its quotes came from are where it was said. */
    @Transactional(readOnly = true)
    public List<InSession> inSession(String sessionPublicId) {
        return jdbc.query("""
                        SELECT kind, ref, version, reason, quotes::text AS quotes, agent_id, superseded_by_version,
                               created_at
                        FROM proposal_withdrawal WHERE session_public_id = ? ORDER BY created_at
                        """, (rs, i) -> new InSession(rs.getString("kind"), rs.getString("ref"),
                        rs.getObject("version") == null ? null : rs.getLong("version"), rs.getString("reason"),
                        List.of(JSON.readValue(rs.getString("quotes"), Withdrawal.Quote[].class)),
                        rs.getString("agent_id"),
                        rs.getObject("superseded_by_version") == null ? null : rs.getLong("superseded_by_version"),
                        rs.getTimestamp("created_at").toInstant()),
                sessionPublicId.strip().toUpperCase(java.util.Locale.ROOT));
    }
}
