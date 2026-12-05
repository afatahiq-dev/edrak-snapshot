package com.isc.edrak.session.governance;

import com.isc.edrak.common.Classification;
import com.isc.edrak.decision.DecisionRecordRepository;
import com.isc.edrak.experience.ExperienceRepository;
import com.isc.edrak.experience.ExperienceVersionRepository;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.graph.KnowledgeRelationship;
import com.isc.edrak.graph.RelationshipService;
import com.isc.edrak.graph.RelationshipType;
import com.isc.edrak.knowledge.KnowledgeEntryRepository;
import com.isc.edrak.knowledge.KnowledgeLifecycleService;
import com.isc.edrak.knowledge.KnowledgeNotFoundException;
import com.isc.edrak.knowledge.KnowledgeVersion;
import com.isc.edrak.knowledge.KnowledgeVersionRepository;
import com.isc.edrak.outbox.EventType;
import com.isc.edrak.outbox.OutboxRecorder;
import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.AgentClass;
import com.isc.edrak.session.AgentSession;
import com.isc.edrak.session.AgentSessionRepository;
import com.isc.edrak.session.AgentSessionService;
import com.isc.edrak.session.SessionNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Governance inside the live session (ARP-001 v1.1 §7, §7.5) — WP4.
 *
 * <p><b>The pen and the signature.</b> A human-mediated agent may execute a
 * confirmation, rejection, deferral or resolution for the human it acts for
 * — under an execution grant that human issued with their own authenticated
 * credential, for this session, for a short time. The act is performed as
 * the human: their function is what authority is checked against, their
 * subject is what the record names as validator; the agent is recorded as
 * executor on a second audit row. No grant, no act. The agent's own
 * credential never carries the validate scope, and this service never
 * widens it.
 *
 * <p><b>DEFER is a disposition.</b> The proposal stays PROPOSED; a
 * {@link ReviewDisposition} says a validator looked, why they waited, and
 * when it should come back. Salience surfaces it when due.
 */
@Service
public class GovernanceInSessionService {

    static final String OBJECT_GRANT = "SESSION_EXECUTION_GRANT";
    static final String ACTION_GRANT_ISSUED = "EXECUTION_GRANT_ISSUED";
    static final String ACTION_GRANT_REVOKED = "EXECUTION_GRANT_REVOKED";
    static final String ACTION_EXECUTED = "GOVERNANCE_EXECUTED_BY_AGENT";
    static final String ACTION_DEFERRED = "PROPOSAL_DEFERRED";
    static final Duration DEFAULT_GRANT = Duration.ofMinutes(30);
    static final Duration MAX_GRANT = Duration.ofHours(4);

    public record Execution(AgentSession session, SessionExecutionGrant grant, CallerIdentity human) {
    }

    /** What an execution produced, and for whom it was done. */
    public record Executed<T>(T result, Execution execution) {
    }

    private final AgentSessionRepository sessions;
    private final AgentSessionService sessionService;
    private final SessionExecutionGrantRepository grants;
    private final ReviewDispositionRepository dispositions;
    private final KnowledgeLifecycleService knowledge;
    private final KnowledgeEntryRepository knowledgeEntries;
    private final KnowledgeVersionRepository knowledgeVersions;
    private final ExperienceRepository experiences;
    private final ExperienceVersionRepository experienceVersions;
    private final DecisionRecordRepository decisions;
    private final RelationshipService relationships;
    private final AuthorityService authority;
    private final OutboxRecorder outbox;
    private final AuditService audit;
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.session.intervention.InterventionTriggers> triggers;
    private final Clock clock;

    public GovernanceInSessionService(AgentSessionRepository sessions, AgentSessionService sessionService,
                                      SessionExecutionGrantRepository grants, ReviewDispositionRepository dispositions,
                                      KnowledgeLifecycleService knowledge, KnowledgeEntryRepository knowledgeEntries,
                                      KnowledgeVersionRepository knowledgeVersions, ExperienceRepository experiences,
                                      ExperienceVersionRepository experienceVersions, DecisionRecordRepository decisions,
                                      RelationshipService relationships, AuthorityService authority, OutboxRecorder outbox,
                                      AuditService audit, Clock clock,
                                      org.springframework.beans.factory.ObjectProvider<com.isc.edrak.session.intervention.InterventionTriggers> triggers) {
        this.triggers = triggers;
        this.sessions = sessions;
        this.sessionService = sessionService;
        this.grants = grants;
        this.dispositions = dispositions;
        this.knowledge = knowledge;
        this.knowledgeEntries = knowledgeEntries;
        this.knowledgeVersions = knowledgeVersions;
        this.experiences = experiences;
        this.experienceVersions = experienceVersions;
        this.decisions = decisions;
        this.relationships = relationships;
        this.authority = authority;
        this.outbox = outbox;
        this.audit = audit;
        this.clock = clock;
    }

    // ── grants: the human's authenticated presence ───────────────────────

    @Transactional
    public SessionExecutionGrant issueGrant(String sessionPublicId, Duration ttl, CallerIdentity human) {
        if (human.isAgent() || !human.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            throw new NotAuthorizedException("An execution grant is issued by a human holding the validate scope — the signature is theirs.");
        }
        var session = sessions.findByPublicId(sessionPublicId).orElseThrow(() -> new SessionNotFoundException(sessionPublicId));
        if (session.getAgentClass() != AgentClass.HUMAN_MEDIATED_AGENT) {
            throw new NotAuthorizedException("Only a HUMAN_MEDIATED_AGENT may execute for a human (§7.5); session " + sessionPublicId
                    + " is a " + session.getAgentClass() + ".");
        }
        if (!human.subject().equals(session.getActingForId())) {
            throw new NotAuthorizedException("Session " + sessionPublicId + " acts for " + session.getActingForId()
                    + "; only that principal may let it execute on their behalf.");
        }
        if (!session.getState().isOpen()) {
            throw new com.isc.edrak.session.SessionRefusedException(sessionPublicId, session.getState(),
                    "Session " + sessionPublicId + " is " + session.getState() + ".");
        }
        var life = ttl == null ? DEFAULT_GRANT : ttl;
        if (life.isNegative() || life.isZero() || life.compareTo(MAX_GRANT) > 0) {
            throw new IllegalArgumentException("A grant lives between one minute and four hours.");
        }
        var now = clock.instant();
        var grant = grants.save(new SessionExecutionGrant("GRT-%08d".formatted(grants.count() + 1), session.getId(),
                human.subject(), human.function(), human.clearance(), now, now.plus(life)));
        audit.recordAllowed(human, ACTION_GRANT_ISSUED, OBJECT_GRANT, grant.getId(), grant.getPublicId(), null,
                Map.of("session", sessionPublicId, "expiresAt", grant.getExpiresAt().toString(), "function", human.function()));
        sessionService.pushGovernanceAction(sessionPublicId, Map.of("action", "EXECUTION_GRANTED", "grant", grant.getPublicId(),
                "byFunction", human.function(), "expiresAt", grant.getExpiresAt().toString(),
                "note", "You may confirm, reject, defer and resolve on this person's behalf until then; every act is recorded as theirs, executed by you."),
                null, List.of());
        return grant;
    }

    @Transactional
    public SessionExecutionGrant revokeGrant(String grantPublicId, String reason, CallerIdentity caller) {
        var grant = grants.findByPublicId(grantPublicId).orElseThrow(() -> new IllegalArgumentException("No grant " + grantPublicId + "."));
        if (caller.isAgent() || (!caller.subject().equals(grant.getHumanSubject()) && !caller.hasScope(CallerIdentity.SCOPE_VALIDATE))) {
            throw new NotAuthorizedException("A grant is revoked by the human who issued it or by a validator.");
        }
        var now = clock.instant();
        grant.revoke(now, reason);
        audit.recordAllowed(caller, ACTION_GRANT_REVOKED, OBJECT_GRANT, grant.getId(), grant.getPublicId(), null,
                Map.of("reason", reason == null ? "" : reason));
        var session = sessions.findById(grant.getSessionId()).orElse(null);
        if (session != null && session.getState().isOpen()) {
            sessionService.pushGovernanceAction(session.getPublicId(), Map.of("action", "EXECUTION_REVOKED", "grant", grant.getPublicId()), null, List.of());
        }
        return grant;
    }

    @Transactional(readOnly = true)
    public List<SessionExecutionGrant> grantsOf(String sessionPublicId, CallerIdentity caller) {
        var session = sessionService.get(sessionPublicId, caller);
        return grants.findBySessionIdOrderByIssuedAtDesc(session.getId());
    }

    /**
     * The agent asks to act for its human: the session must be theirs and
     * human-mediated, and a usable grant from the principal it acts for
     * must exist. Returns the human's identity, which the act is performed as.
     */
    @Transactional
    public Execution executeAs(String sessionPublicId, CallerIdentity agent) {
        var session = sessions.findByPublicId(sessionPublicId).orElseThrow(() -> new SessionNotFoundException(sessionPublicId));
        if (!agent.isAgent() || !session.getAgentId().equals(agent.agentId())) {
            throw new NotAuthorizedException("Session " + sessionPublicId + " belongs to another agent.");
        }
        if (session.getAgentClass() != AgentClass.HUMAN_MEDIATED_AGENT || session.getActingForId() == null) {
            throw new NotAuthorizedException("Only a HUMAN_MEDIATED_AGENT acting for a named human may execute a governance decision (§7.5). "
                    + "Propose instead; a human with authority decides.");
        }
        var now = clock.instant();
        var grant = grants.findBySessionIdOrderByIssuedAtDesc(session.getId()).stream()
                .filter(g -> g.isUsable(now) && g.getHumanSubject().equals(session.getActingForId()))
                .findFirst()
                .orElseThrow(() -> new NotAuthorizedException("No execution grant is in force for session " + sessionPublicId
                        + ". The person you act for must issue one with their own credential (POST /api/v1/sessions/"
                        + sessionPublicId + "/grants); an agent never confirms on its own."));
        var human = new CallerIdentity(grant.getHumanSubject(), ActorType.HUMAN, null, grant.getFunction(), grant.getClearance(),
                Set.of(CallerIdentity.SCOPE_READ, CallerIdentity.SCOPE_PROPOSE, CallerIdentity.SCOPE_VALIDATE));
        return new Execution(session, grant, human);
    }

    /**
     * executeAs, and when it refuses for a session that exists and is the
     * agent's, an AUTHORITY_REQUIRED intervention into that session — the
     * refusal is itself the deterministic signal of §6 (activation step).
     */
    private Execution executeFor(String sessionPublicId, String objectPublicId, CallerIdentity agent) {
        try {
            return executeAs(sessionPublicId, agent);
        } catch (NotAuthorizedException refused) {
            var session = sessions.findByPublicId(sessionPublicId).orElse(null);
            if (session != null && agent.isAgent() && session.getAgentId().equals(agent.agentId())) {
                var domains = domainsOf(objectPublicId);
                triggers.ifAvailable(t -> t.onAuthorityRefused(sessionPublicId, objectPublicId, domains, refused.getMessage()));
            }
            throw refused;
        }
    }

    /**
     * The domains a refused act's object belongs to, so AUTHORITY_REQUIRED is routed to the function that owns them:
     * a knowledge entry's newest version, or a relationship's own domains (a contradiction being resolved). Before
     * 4 December 2026 a relationship was routed with none, and so to nobody in particular (F-013).
     */
    private List<String> domainsOf(String publicId) {
        try {
            if (publicId != null && publicId.startsWith("KN-")) {
                return knowledgeEntries.findByPublicId(publicId)
                        .flatMap(e -> knowledgeVersions.findByEntryIdOrderByVersionAsc(e.getId()).stream().reduce((a, b) -> b))
                        .map(KnowledgeVersion::getDomainCodes).orElse(List.of());
            }
            if (publicId != null && publicId.startsWith("REL-")) {
                return relationships.require(publicId).getDomainCodes();
            }
        } catch (RuntimeException ignored) {
            // routing without domains is still routing
        }
        return List.of();
    }

    private void recordExecution(Execution exec, CallerIdentity agent, String action, String objectType, UUID objectId,
                                 String publicId, Long version, String reason) {
        exec.grant().executed();
        audit.recordAllowed(exec.human(), ACTION_EXECUTED, objectType, objectId, publicId, version,
                Map.of("action", action, "executedBy", agent.subject(), "grant", exec.grant().getPublicId(),
                        "session", exec.session().getPublicId(), "reason", reason == null ? "" : reason));
        sessionService.pushGovernanceAction(exec.session().getPublicId(), Map.of("action", "EXECUTED_" + action,
                "objectType", objectType, "publicId", publicId, "version", version == null ? "" : version,
                "asFunction", exec.human().function(), "executedBy", agent.subject(), "grant", exec.grant().getPublicId()),
                null, List.of(publicId));
    }

    // ── the acts, executed for a human ───────────────────────────────────

    @Transactional
    public Executed<KnowledgeVersion> confirmKnowledge(String sessionPublicId, String publicId, long version, String reason, CallerIdentity agent) {
        var exec = executeFor(sessionPublicId, publicId, agent);
        var confirmed = knowledge.confirm(publicId, version, reason, exec.human());
        clearDispositions("KNOWLEDGE", confirmed.getEntry().getId());
        recordExecution(exec, agent, "CONFIRM", AuditService.OBJECT_KNOWLEDGE_VERSION, confirmed.getId(), publicId, version, reason);
        return new Executed<>(confirmed, exec);
    }

    @Transactional
    public Executed<KnowledgeVersion> rejectKnowledge(String sessionPublicId, String publicId, long version, String reason, CallerIdentity agent) {
        var exec = executeFor(sessionPublicId, publicId, agent);
        var rejected = knowledge.reject(publicId, version, reason, exec.human());
        clearDispositions("KNOWLEDGE", rejected.getEntry().getId());
        recordExecution(exec, agent, "REJECT", AuditService.OBJECT_KNOWLEDGE_VERSION, rejected.getId(), publicId, version, reason);
        return new Executed<>(rejected, exec);
    }

    @Transactional
    public ReviewDisposition deferKnowledge(String sessionPublicId, String publicId, long version, String reason,
                                            Instant nextReviewAt, CallerIdentity agent) {
        var exec = executeFor(sessionPublicId, publicId, agent);
        var disposition = defer("KNOWLEDGE", publicId, version, reason, nextReviewAt, exec.human(), agent.subject());
        recordExecution(exec, agent, "DEFER", AuditService.OBJECT_KNOWLEDGE_VERSION, disposition.getObjectId(), publicId, version, reason);
        return disposition;
    }

    @Transactional
    public KnowledgeRelationship resolveContradiction(String sessionPublicId, String relationshipPublicId, String finding,
                                                      String reason, String survivorPublicId, CallerIdentity agent) {
        var exec = executeFor(sessionPublicId, relationshipPublicId, agent);
        var fullReason = (finding == null || finding.isBlank() ? "" : "[" + finding.trim().toLowerCase() + "] ") + reason;
        var resolved = relationships.resolve(relationshipPublicId, fullReason, survivorPublicId, exec.human());
        recordExecution(exec, agent, "RESOLVE", "RELATIONSHIP", resolved.getId(), relationshipPublicId, null, fullReason);
        return resolved;
    }

    /** Raising a contradiction is a proposal — the agent's own act, no grant needed (§7.2, ADR-038). */
    @Transactional
    public KnowledgeRelationship raiseContradiction(String leftPublicId, String rightPublicId, String rationale,
                                                    List<String> domainCodes, List<String> sourceFragmentIds,
                                                    List<String> sourceQuotes, CallerIdentity caller) {
        return relationships.propose(RelationshipType.CONTRADICTS, leftPublicId, rightPublicId,
                domainCodes == null ? List.of() : domainCodes, BigDecimal.ONE, rationale,
                sourceFragmentIds == null ? List.of() : sourceFragmentIds, sourceQuotes == null ? List.of() : sourceQuotes, caller);
    }

    // ── DEFER, the disposition ───────────────────────────────────────────

    /** A human validator defers directly (console, REST). */
    @Transactional
    public ReviewDisposition deferDirectly(String objectType, String publicId, Long version, String reason,
                                           Instant nextReviewAt, CallerIdentity human) {
        if (human.isAgent() || !human.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            throw new NotAuthorizedException("Deferring a proposal is a validator's disposition; an agent proposes, it does not defer.");
        }
        return defer(objectType, publicId, version, reason, nextReviewAt, human, null);
    }

    private ReviewDisposition defer(String objectType, String publicId, Long version, String reason, Instant nextReviewAt,
                                    CallerIdentity human, String executedBy) {
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("Deferring needs a reason; it is on the record.");
        }
        var now = clock.instant();
        if (nextReviewAt != null && !nextReviewAt.isAfter(now)) {
            throw new IllegalArgumentException("next_review_at must be in the future.");
        }
        UUID objectId;
        List<String> domains;
        String aggregateType;
        switch (objectType.toUpperCase()) {
            case "KNOWLEDGE" -> {
                var entry = knowledgeEntries.findByPublicId(publicId).orElseThrow(() -> new KnowledgeNotFoundException(publicId));
                var v = version == null ? null : knowledgeVersions.findByEntryIdAndVersion(entry.getId(), version)
                        .orElseThrow(() -> new KnowledgeNotFoundException(publicId + " v" + version));
                if (v == null || v.getState() != LifecycleState.PROPOSED) {
                    throw new IllegalArgumentException("Only a PROPOSED version can be deferred; " + publicId + " v" + version + " is "
                            + (v == null ? "unspecified" : v.getState()) + ".");
                }
                objectId = entry.getId();
                domains = v.getDomainCodes();
                aggregateType = OutboxRecorder.AGGREGATE_KNOWLEDGE;
            }
            case "EXPERIENCE" -> {
                var e = experiences.findByPublicId(publicId).orElseThrow(() -> new IllegalArgumentException("No experience " + publicId + "."));
                var v = version == null ? null : experienceVersions.findByExperienceIdAndVersion(e.getId(), version).orElse(null);
                if (v == null || v.getState() != LifecycleState.PROPOSED) {
                    throw new IllegalArgumentException("Only a PROPOSED experience version can be deferred.");
                }
                objectId = e.getId();
                domains = v.getDomainCodes();
                aggregateType = OutboxRecorder.AGGREGATE_EXPERIENCE;
            }
            case "DECISION" -> {
                var d = decisions.findByPublicId(publicId).orElseThrow(() -> new IllegalArgumentException("No decision " + publicId + "."));
                if (d.getState() != LifecycleState.PROPOSED) {
                    throw new IllegalArgumentException("Only a PROPOSED decision can be deferred.");
                }
                objectId = d.getId();
                domains = d.getDomainCodes();
                aggregateType = OutboxRecorder.AGGREGATE_DECISION;
            }
            default -> throw new IllegalArgumentException("Deferral applies to KNOWLEDGE, EXPERIENCE or DECISION proposals.");
        }
        if (!authority.canValidate(human, domains)) {
            audit.recordDenied(human, ACTION_DEFERRED, objectType.toUpperCase(), objectId, publicId, version,
                    Map.of("function", String.valueOf(human.function()), "domains", domains));
            throw new NotAuthorizedException("Function " + human.function() + " holds no authority over " + domains + "; it cannot defer this proposal.");
        }
        dispositions.findByObjectTypeAndObjectIdAndVersionAndClearedAtIsNull(objectType.toUpperCase(), objectId, version)
                .ifPresent(open -> open.clear(now));
        // The partial unique index sees the insert before the update unless the clearing is flushed first.
        dispositions.flush();
        var disposition = dispositions.save(new ReviewDisposition(objectType.toUpperCase(), objectId, publicId, version, reason.strip(),
                nextReviewAt, human.subject(), human.function(), executedBy, now));
        audit.recordAllowed(human, ACTION_DEFERRED, objectType.toUpperCase(), objectId, publicId, version,
                Map.of("reason", reason.strip(), "nextReviewAt", nextReviewAt == null ? "" : nextReviewAt.toString(),
                        "executedBy", executedBy == null ? "" : executedBy));
        var payload = new LinkedHashMap<String, Object>();
        payload.put("reason", reason.strip());
        payload.put("nextReviewAt", nextReviewAt == null ? "" : nextReviewAt.toString());
        payload.put("byFunction", human.function());
        outbox.record(EventType.REVIEW_DEFERRED, aggregateType, objectId, publicId, version, payload);
        return disposition;
    }

    @Transactional
    public void clearDispositions(String objectType, UUID objectId) {
        var now = clock.instant();
        dispositions.findByObjectTypeAndObjectIdAndClearedAtIsNull(objectType, objectId).forEach(d -> d.clear(now));
    }

    @Transactional(readOnly = true)
    public List<ReviewDisposition> openDispositions() {
        return dispositions.findByClearedAtIsNullOrderByDecidedAtDesc();
    }

    /** Who should decide a proposal in these domains — the routing of §7.1, read from the registry. */
    public List<String> routing(List<String> domainCodes) {
        return authority.owningFunction(domainCodes).map(List::of).orElse(List.of());
    }

    static Classification clearanceOf(CallerIdentity c) {
        return c.clearance();
    }
}
