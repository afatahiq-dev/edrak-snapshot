package com.isc.edrak.ingestion;

import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.knowledge.KnowledgeLifecycleService;
import com.isc.edrak.knowledge.KnowledgeVersion;
import com.isc.edrak.knowledge.ProposeKnowledgeCommand;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The validation queue and the decisions taken on it (specification
 * sections 8 and 8.3).
 *
 * <p>This is the boundary between ingestion and canonical memory. Confirming a
 * proposal is the only way a document becomes knowledge, and it always runs
 * through {@link KnowledgeLifecycleService}, so ingested knowledge is subject
 * to exactly the same lifecycle, authority and audit rules as knowledge entered
 * by hand. There is no faster path for machine-produced claims — that is the
 * point of ADR-004.
 */
@Service
public class ProposalService {

    static final String ACTION_PROPOSAL_ASSIGNED = "PROPOSAL_OWNER_ASSIGNED";
    static final String ACTION_PROPOSAL_CONFIRMED = "PROPOSAL_CONFIRMED";
    static final String ACTION_PROPOSAL_REJECTED = "PROPOSAL_REJECTED";
    static final String OBJECT_PROPOSAL = "EXTRACTION_PROPOSAL";

    private final ExtractionProposalRepository proposalRepository;
    private final ProposalFindingRepository findingRepository;
    private final KnowledgeLifecycleService lifecycleService;
    private final AuthorityService authorityService;
    private final AuditService auditService;
    private final Clock clock;

    public ProposalService(ExtractionProposalRepository proposalRepository,
                           ProposalFindingRepository findingRepository,
                           KnowledgeLifecycleService lifecycleService,
                           AuthorityService authorityService,
                           AuditService auditService,
                           Clock clock) {
        this.proposalRepository = proposalRepository;
        this.findingRepository = findingRepository;
        this.lifecycleService = lifecycleService;
        this.authorityService = authorityService;
        this.auditService = auditService;
        this.clock = clock;
    }

    /** The validation queue: what is waiting, optionally for one function. */
    @Transactional(readOnly = true)
    public List<ExtractionProposal> queue(ProposalState state, String ownerFunction,
                                          CallerIdentity caller) {
        return proposalRepository.queue(state, ownerFunction).stream()
                // Section 17: the queue is a read of governed content, so it is
                // filtered by clearance exactly like any other read.
                .filter(proposal -> caller.mayRead(proposal.getClassification()))
                .toList();
    }

    @Transactional(readOnly = true)
    public ExtractionProposal require(String publicId) {
        return proposalRepository.findByPublicId(publicId)
                .orElseThrow(() -> new IngestionNotFoundException("proposal " + publicId));
    }

    @Transactional(readOnly = true)
    public List<ProposalFinding> findingsOf(ExtractionProposal proposal) {
        return findingRepository.findByProposalIdOrderByDetectedAtAsc(proposal.getId());
    }

    /**
     * Manual authority routing (section 8.3). Needed whenever automatic routing
     * found no single owning function, which is the normal case for a claim
     * spanning several domains.
     */
    @Transactional
    public ExtractionProposal assignOwner(String publicId, String ownerFunction,
                                          CallerIdentity caller) {
        var proposal = require(publicId);
        requireValidationAuthority(caller, proposal, ACTION_PROPOSAL_ASSIGNED);
        if (proposal.getState().isTerminal()) {
            throw new IllegalProposalTransitionException(
                    publicId, proposal.getState(), ProposalState.ROUTED);
        }
        proposal.assignOwner(ownerFunction.trim().toUpperCase(), caller.subject(), clock.instant());
        auditService.recordAllowed(caller, ACTION_PROPOSAL_ASSIGNED, OBJECT_PROPOSAL,
                proposal.getId(), proposal.getPublicId(), null,
                Map.of("ownerFunction", proposal.getAssignedOwnerFunction()));
        return proposal;
    }

    /**
     * Promotes a proposal into canonical memory: creates a knowledge version
     * and confirms it in one transaction.
     *
     * <p>The evidence the extractor cited travels with it, so the resulting
     * knowledge is traceable to the document span it came from without any
     * further step.
     */
    @Transactional
    public KnowledgeVersion confirm(String publicId, String reason, CallerIdentity caller) {
        var proposal = require(publicId);
        requireValidationAuthority(caller, proposal, ACTION_PROPOSAL_CONFIRMED);

        var fragmentIds = proposal.getSourceRefs().stream()
                .map(fragment -> fragment.getId().toString())
                .toList();
        var proposed = lifecycleService.propose(new ProposeKnowledgeCommand(
                proposal.getKnowledgeType(),
                proposal.getTitle(),
                proposal.getContent(),
                proposal.getStructuredContent(),
                proposal.getDomainCodes(),
                proposal.getConceptCodes(),
                proposal.getClassification(),
                LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC),
                null,
                proposal.getConfidence(),
                proposal.getAssignedOwnerFunction() == null
                        ? caller.function()
                        : proposal.getAssignedOwnerFunction(),
                fragmentIds), caller);

        var confirmed = lifecycleService.confirmFiled(
                proposed.getEntry().getPublicId(), proposed.getVersion(), reason, caller);

        proposal.recordPromotion(confirmed.getEntry().getId(), confirmed.getVersion(),
                caller.subject(), reason, clock.instant());

        var detail = new HashMap<String, Object>();
        detail.put("knowledgePublicId", confirmed.getEntry().getPublicId());
        detail.put("knowledgeVersion", confirmed.getVersion());
        detail.put("ingestionJob", proposal.getJob().getPublicId());
        detail.put("extractionClass", proposal.getExtractionClass().name());
        detail.put("reason", reason);
        auditService.recordAllowed(caller, ACTION_PROPOSAL_CONFIRMED, OBJECT_PROPOSAL,
                proposal.getId(), proposal.getPublicId(), null, detail);
        return confirmed;
    }

    @Transactional
    public ExtractionProposal reject(String publicId, String reason, CallerIdentity caller) {
        var proposal = require(publicId);
        requireValidationAuthority(caller, proposal, ACTION_PROPOSAL_REJECTED);
        proposal.recordRejection(caller.subject(), reason, clock.instant());
        auditService.recordAllowed(caller, ACTION_PROPOSAL_REJECTED, OBJECT_PROPOSAL,
                proposal.getId(), proposal.getPublicId(), null,
                Map.of("reason", String.valueOf(reason),
                        "ingestionJob", proposal.getJob().getPublicId()));
        return proposal;
    }

    /**
     * The same authority gate the knowledge lifecycle uses, applied one step
     * earlier so a caller without authority is refused before any knowledge is
     * created rather than part-way through promotion.
     */
    private void requireValidationAuthority(CallerIdentity caller, ExtractionProposal proposal,
                                            String action) {
        if (authorityService.canValidate(caller, proposal.getDomainCodes())) {
            return;
        }
        auditService.recordDenied(caller, action, OBJECT_PROPOSAL,
                proposal.getId(), proposal.getPublicId(), null,
                Map.of("function", String.valueOf(caller.function()),
                        "actorType", caller.actorType().name(),
                        "domains", proposal.getDomainCodes()));
        if (caller.isAgent()) {
            throw new NotAuthorizedException(
                    "Agent callers may produce proposals but never decide them (agent-write-mode "
                            + "is PROPOSE_ONLY).");
        }
        throw new NotAuthorizedException(
                "Function %s holds no validation authority over domains %s."
                        .formatted(caller.function(), proposal.getDomainCodes()));
    }
}
