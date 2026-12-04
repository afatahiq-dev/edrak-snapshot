package com.isc.edrak.decision;

import com.isc.edrak.common.PublicIdSequence;
import com.isc.edrak.experience.ExperienceLifecycleService;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.ValidationDecision;
import com.isc.edrak.governance.ValidationRecord;
import com.isc.edrak.governance.ValidationRecordRepository;
import com.isc.edrak.observability.CorrelationId;
import com.isc.edrak.provenance.CitationService;
import com.isc.edrak.provenance.ObjectSourceRef;
import com.isc.edrak.provenance.UnresolvedEvidenceException;
import com.isc.edrak.outbox.EventType;
import com.isc.edrak.outbox.OutboxRecorder;
import com.isc.edrak.security.CallerIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Governed decision records (specification section 6.1, MCP
 * {@code edrak.record_decision}).
 *
 * <p>Recording is proposing. A decision an agent asserts was taken is a claim
 * about what the enterprise chose, and confirming it is what makes it the
 * record — the same rule as everywhere else (ADR-004), and the one that stops
 * an agent from manufacturing a justification for its own design.
 */
@Service
public class DecisionService {

    static final String ACTION_RECORD = "DECISION_RECORDED";
    static final String ACTION_CONFIRM = "DECISION_CONFIRMED";
    static final String ACTION_REJECT = "DECISION_REJECTED";

    private static final Logger log = LoggerFactory.getLogger(DecisionService.class);

    private final DecisionRecordRepository decisionRepository;
    private final com.isc.edrak.domain.DomainGuard domainGuard;
    private final ExperienceLifecycleService experienceService;
    private final ValidationRecordRepository validationRepository;
    private final AuthorityService authorityService;
    private final CitationService citations;
    private final AuditService auditService;
    private final OutboxRecorder outboxRecorder;
    private final PublicIdSequence publicIdSequence;
    private final Clock clock;

    public DecisionService(com.isc.edrak.domain.DomainGuard domainGuard,
                           CitationService citations,
                                    DecisionRecordRepository decisionRepository,
                           ExperienceLifecycleService experienceService,
                           ValidationRecordRepository validationRepository,
                           AuthorityService authorityService,
                           AuditService auditService,
                           OutboxRecorder outboxRecorder,
                           PublicIdSequence publicIdSequence,
                           Clock clock) {
        this.domainGuard = domainGuard;
        this.decisionRepository = decisionRepository;
        this.experienceService = experienceService;
        this.validationRepository = validationRepository;
        this.authorityService = authorityService;
        this.citations = citations;
        this.auditService = auditService;
        this.outboxRecorder = outboxRecorder;
        this.publicIdSequence = publicIdSequence;
        this.clock = clock;
    }

    @Transactional
    public DecisionRecord record(RecordDecisionCommand command, CallerIdentity caller) {
        domainGuard.requireGoverned(command.domainCodes());
        if (!caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            auditService.recordDenied(caller, ACTION_RECORD, AuditService.OBJECT_DECISION_RECORD,
                    null, null, null,
                    Map.of("reason", "missing scope " + CallerIdentity.SCOPE_PROPOSE));
            throw new NotAuthorizedException(
                    "Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE));
        }
        var now = clock.instant();

        // Resolved rather than stored as given: a decision pointing at an
        // experience that does not exist would be untraceable in exactly the
        // way section 13 forbids.
        UUID experienceId = command.experienceRef() == null
                ? null
                : experienceService.require(command.experienceRef()).getId();
        UUID supersedes = command.supersedesDecisionRef() == null
                ? null
                : require(command.supersedesDecisionRef()).getId();

        var saved = decisionRepository.save(new DecisionRecord(
                publicIdSequence.nextDecisionPublicId(), command, experienceId, supersedes,
                caller.subject(), now));

        auditService.recordAllowed(caller, ACTION_RECORD, AuditService.OBJECT_DECISION_RECORD,
                saved.getId(), saved.getPublicId(), null,
                Map.of("title", saved.getTitle(),
                        "alternativesConsidered", saved.getAlternatives().size(),
                        "domains", saved.getDomainCodes()));
        outboxRecorder.record(EventType.DECISION_RECORDED, OutboxRecorder.AGGREGATE_DECISION,
                saved.getId(), saved.getPublicId(), null, Map.of("title", saved.getTitle()));
        return saved;
    }

    /** A person never decides their own proposal (1 November 2026); absent only where no context wires it. */
    private com.isc.edrak.governance.OwnProposals ownProposals;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setOwnProposals(com.isc.edrak.governance.OwnProposals ownProposals) {
        this.ownProposals = ownProposals;
    }

    private void refuseOwn(CallerIdentity caller, String action, DecisionRecord candidate) {
        if (ownProposals != null) {
            ownProposals.refuseOwn(caller, action, AuditService.OBJECT_DECISION_RECORD, candidate.getId(),
                    candidate.getPublicId(), null, candidate.getCreatedBy(), candidate.getDomainCodes());
        }
    }

    @Transactional
    public DecisionRecord confirm(String publicId, String reason, CallerIdentity caller) {
        return confirm(publicId, reason, false, caller);
    }

    /**
     * Makes a proposed decision the enterprise's. {@code acceptUnresolvedEvidence}
     * is the citation gate's second press.
     *
     * <p>The gate reached knowledge on 4 October and experiences on 6 October,
     * and stopped there. Meanwhile six decisions had already been confirmed over
     * ten quotes that resolve to nothing, so the one object that records what
     * the enterprise <em>chose</em> was the one object whose stated evidence
     * nobody checked.
     *
     * <p>Two constants are in play here and they are not the same string, which
     * is the whole reason this method is worth reading twice.
     * {@code ObjectSourceRef.DECISION} is {@code "DECISION"} — what the citation
     * rows actually hold — while {@code AuditService.OBJECT_DECISION_RECORD} is
     * {@code "DECISION_RECORD"}. For knowledge and experiences the two coincide,
     * so the knowledge gate passes the audit constant to the citation lookup and
     * gets away with it. Copying that line here would query a type no row has
     * ever carried, find nothing, and leave a gate that cannot fire and cannot
     * be seen not firing. So the lookup takes the citation constant and the
     * audit takes the audit one, and neither is a copy of the other.
     *
     * <p>A decision is unversioned by design, so there is no version to cite
     * and {@code null} is passed where other objects pass one.
     */
    @Transactional
    public DecisionRecord confirm(String publicId, String reason,
                                  boolean acceptUnresolvedEvidence, CallerIdentity caller) {
        var candidate = require(publicId);
        requireValidationAuthority(caller, candidate, ACTION_CONFIRM);
        refuseOwn(caller, ACTION_CONFIRM, candidate);

        var unresolved = citations.unresolvedFor(ObjectSourceRef.DECISION, candidate.getId());
        var quotes = unresolved.stream().map(ObjectSourceRef::getQuote)
                .filter(java.util.Objects::nonNull).toList();
        var condemned = unresolved.stream().filter(ref -> ref.getUnresolvedReason() != null).count();
        var pending = quotes.size() - condemned;
        if (!quotes.isEmpty() && !acceptUnresolvedEvidence) {
            auditService.recordDenied(caller, ACTION_CONFIRM, AuditService.OBJECT_DECISION_RECORD,
                    candidate.getId(), publicId, null,
                    Map.of("reason", "evidence does not resolve",
                            "unresolvedQuotes", quotes.size(),
                            "unresolvedPending", pending,
                            "unresolvedCondemned", condemned));
            throw UnresolvedEvidenceException.forDecision(publicId, quotes);
        }
        // The second press is recorded with why it was pressed (ADR-036 amendment 2).
        com.isc.edrak.provenance.EvidenceOverride.requireReason(reason, quotes.size(), auditService, caller,
                ACTION_CONFIRM, AuditService.OBJECT_DECISION_RECORD, candidate.getId(), publicId, null);

        var now = clock.instant();
        candidate.transitionTo(LifecycleState.CONFIRMED);
        candidate.recordValidation(caller.subject(), authorityService.authorityLevelOf(caller), now);
        validationRepository.save(new ValidationRecord(
                candidate.getId(), AuditService.OBJECT_DECISION_RECORD,
                ValidationDecision.APPROVE, reason,
                caller.subject(), caller.function(), authorityService.authorityLevelOf(caller),
                now, CorrelationId.current()));
        var detail = new HashMap<String, Object>();
        detail.put("reason", String.valueOf(reason));
        if (!quotes.isEmpty()) {
            detail.put("acceptedUnresolvedEvidence", quotes.size());
            detail.put("acceptedPending", pending);
            detail.put("acceptedCondemned", condemned);
            log.warn("Decision {} confirmed by {} over {} quote(s) that no sealed statement "
                            + "contains ({} pending a seal, {} already judged unfindable).",
                    publicId, caller.subject(), quotes.size(), pending, condemned);
        }
        auditService.recordAllowed(caller, ACTION_CONFIRM, AuditService.OBJECT_DECISION_RECORD,
                candidate.getId(), publicId, null, detail);
        outboxRecorder.record(EventType.DECISION_CONFIRMED, OutboxRecorder.AGGREGATE_DECISION,
                candidate.getId(), publicId, null, Map.of("state", candidate.getState().name()));
        return candidate;
    }

    @Transactional
    public DecisionRecord reject(String publicId, String reason, CallerIdentity caller) {
        var candidate = require(publicId);
        requireValidationAuthority(caller, candidate, ACTION_REJECT);
        refuseOwn(caller, ACTION_REJECT, candidate);

        var now = clock.instant();
        candidate.transitionTo(LifecycleState.REJECTED);
        candidate.recordValidation(caller.subject(), authorityService.authorityLevelOf(caller), now);
        validationRepository.save(new ValidationRecord(
                candidate.getId(), AuditService.OBJECT_DECISION_RECORD,
                ValidationDecision.REJECT, reason,
                caller.subject(), caller.function(), authorityService.authorityLevelOf(caller),
                now, CorrelationId.current()));
        auditService.recordAllowed(caller, ACTION_REJECT, AuditService.OBJECT_DECISION_RECORD,
                candidate.getId(), publicId, null, Map.of("reason", String.valueOf(reason)));
        outboxRecorder.record(EventType.DECISION_REJECTED, OutboxRecorder.AGGREGATE_DECISION,
                candidate.getId(), publicId, null, Map.of("state", candidate.getState().name()));
        return candidate;
    }

    /**
     * ADR-093, amendment of 31 October 2026: EdrakQi takes back a decision it drafted itself (the composition decision
     * beside a journey it drafts anew). Only the system subject that recorded it, and only while it is PROPOSED:
     * PROPOSED → REJECTED with the reason, through the path {@link #reject} takes. A decision a person recorded or
     * decided is never touched; empty, and nothing written, when it is no longer PROPOSED.
     */
    @Transactional
    public java.util.Optional<DecisionRecord> withdrawOwnDraft(String publicId, String reason, CallerIdentity caller) {
        var candidate = require(publicId);
        if (caller.actorType() != com.isc.edrak.security.ActorType.SYSTEM
                || !caller.subject().equals(candidate.getCreatedBy())) {
            auditService.recordDenied(caller, ACTION_REJECT, AuditService.OBJECT_DECISION_RECORD, candidate.getId(),
                    publicId, null, Map.of("reason", "only the system that drafted it takes back its own draft"));
            throw new NotAuthorizedException("Only the system that drafted a decision takes it back.");
        }
        if (candidate.getState() != LifecycleState.PROPOSED) {
            return java.util.Optional.empty();
        }
        var now = clock.instant();
        var level = authorityService.authorityLevelOf(caller);
        candidate.transitionTo(LifecycleState.REJECTED);
        candidate.recordValidation(caller.subject(), level, now);
        validationRepository.save(new ValidationRecord(candidate.getId(), AuditService.OBJECT_DECISION_RECORD,
                ValidationDecision.REJECT, reason, caller.subject(), caller.function(), level, now,
                CorrelationId.current()));
        auditService.recordAllowed(caller, ACTION_REJECT, AuditService.OBJECT_DECISION_RECORD, candidate.getId(),
                publicId, null, Map.of("reason", String.valueOf(reason), "withdrawnBy", caller.subject()));
        outboxRecorder.record(EventType.DECISION_REJECTED, OutboxRecorder.AGGREGATE_DECISION, candidate.getId(),
                publicId, null, Map.of("state", candidate.getState().name()));
        return java.util.Optional.of(candidate);
    }

    /** The confirmed decisions behind one experience. */
    @Transactional(readOnly = true)
    public List<DecisionRecord> confirmedForExperience(UUID experienceId) {
        return decisionRepository.findConfirmedForExperience(experienceId);
    }

    /** The decisions proposed about an experience and not yet confirmed (ADR-033). */
    @Transactional(readOnly = true)
    public List<DecisionRecord> proposedForExperience(UUID experienceId) {
        return decisionRepository.findProposedForExperience(experienceId);
    }

    @Transactional(readOnly = true)
    public DecisionRecord require(String publicId) {
        return decisionRepository.findByPublicId(publicId)
                .orElseThrow(() -> new DecisionNotFoundException(publicId));
    }

    private void requireValidationAuthority(CallerIdentity caller, DecisionRecord decision,
                                            String action) {
        if (authorityService.canValidate(caller, decision.getDomainCodes())) {
            return;
        }
        auditService.recordDenied(caller, action, AuditService.OBJECT_DECISION_RECORD,
                decision.getId(), decision.getPublicId(), null,
                Map.of("function", String.valueOf(caller.function()),
                        "domains", decision.getDomainCodes()));
        if (caller.isAgent()) {
            throw new NotAuthorizedException(
                    "Agent callers may record decisions but never confirm them "
                            + "(agent-write-mode is PROPOSE_ONLY).");
        }
        throw new NotAuthorizedException(
                "Function %s holds no validation authority over domains %s."
                        .formatted(caller.function(), decision.getDomainCodes()));
    }
}
