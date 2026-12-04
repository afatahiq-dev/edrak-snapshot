package com.isc.edrak.knowledge;

import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.common.PublicIdSequence;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.ValidationDecision;
import com.isc.edrak.governance.ValidationRecord;
import com.isc.edrak.governance.ValidationRecordRepository;
import com.isc.edrak.observability.CorrelationId;
import com.isc.edrak.outbox.EventType;
import com.isc.edrak.outbox.OutboxRecorder;
import com.isc.edrak.provenance.ProvenanceService;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;

/**
 * Governed knowledge lifecycle: propose, confirm, reject, supersede, archive
 * (Sprint 1 item 7, specification section 6.2).
 *
 * <p>Two rules shape every method here:
 *
 * <ul>
 *   <li>Section 2 - no agent writes corporate truth. An agent may propose; only
 *       an authorized validator may confirm.</li>
 *   <li>Section 6.4 - confirmed content is never rewritten. A change is a new
 *       version, and confirming it supersedes the incumbent rather than
 *       replacing its content.</li>
 * </ul>
 */
@Service
public class KnowledgeLifecycleService {

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(KnowledgeLifecycleService.class);

    static final String ACTION_PROPOSE = "KNOWLEDGE_PROPOSED";
    static final String ACTION_CONFIRM = "KNOWLEDGE_CONFIRMED";
    static final String ACTION_REJECT = "KNOWLEDGE_REJECTED";
    static final String ACTION_SUPERSEDE = "KNOWLEDGE_SUPERSEDED";
    static final String ACTION_ARCHIVE = "KNOWLEDGE_ARCHIVED";
    public static final String ACTION_WITHDRAWN = "KNOWLEDGE_WITHDRAWN";

    private final KnowledgeEntryRepository entryRepository;
    private final com.isc.edrak.domain.DomainGuard domainGuard;
    private final KnowledgeVersionRepository versionRepository;
    private final ValidationRecordRepository validationRepository;
    private final AuthorityService authorityService;
    private final ProvenanceService provenanceService;
    private final AuditService auditService;
    private final OutboxRecorder outboxRecorder;
    private final PublicIdSequence publicIdSequence;
    /**
     * The receiving dock's far end, optional so knowledge still works where
     * acquisition is absent — and so this aggregate does not depend on it.
     */
    private final org.springframework.beans.factory.ObjectProvider<
            com.isc.edrak.acquisition.AcquisitionRequestService> acquisitions;
    /** The citation gate's reader, optional for the same reason as the dock. */
    private final org.springframework.beans.factory.ObjectProvider<
            com.isc.edrak.provenance.CitationService> citations;
    /** The standing rules on the record (ADR-075), re-read at the moment of a confirmation under one. */
    private final org.springframework.beans.factory.ObjectProvider<
            com.isc.edrak.standingrule.StandingRuleRecords> standingRules;
    private final com.isc.edrak.withdrawal.Withdrawals withdrawals;
    private final Clock clock;

    public KnowledgeLifecycleService(com.isc.edrak.domain.DomainGuard domainGuard,
                                    KnowledgeEntryRepository entryRepository,
                                     KnowledgeVersionRepository versionRepository,
                                     ValidationRecordRepository validationRepository,
                                     AuthorityService authorityService,
                                     ProvenanceService provenanceService,
                                     AuditService auditService,
                                     OutboxRecorder outboxRecorder,
                                     PublicIdSequence publicIdSequence,
                                     org.springframework.beans.factory.ObjectProvider<
                                             com.isc.edrak.acquisition.AcquisitionRequestService> acquisitions,
                                     org.springframework.beans.factory.ObjectProvider<
                                             com.isc.edrak.provenance.CitationService> citations,
                                     org.springframework.beans.factory.ObjectProvider<
                                             com.isc.edrak.standingrule.StandingRuleRecords> standingRules,
                                     com.isc.edrak.withdrawal.Withdrawals withdrawals,
                                     Clock clock) {
        this.withdrawals = withdrawals;
        this.domainGuard = domainGuard;
        this.entryRepository = entryRepository;
        this.versionRepository = versionRepository;
        this.validationRepository = validationRepository;
        this.authorityService = authorityService;
        this.provenanceService = provenanceService;
        this.auditService = auditService;
        this.outboxRecorder = outboxRecorder;
        this.publicIdSequence = publicIdSequence;
        this.acquisitions = acquisitions;
        this.citations = citations;
        this.standingRules = standingRules;
        this.clock = clock;
    }

    /** A person never decides their own proposal (1 November 2026); absent only where no context wires it. */
    private com.isc.edrak.governance.OwnProposals ownProposals;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setOwnProposals(com.isc.edrak.governance.OwnProposals ownProposals) {
        this.ownProposals = ownProposals;
    }

    private void refuseOwn(CallerIdentity caller, String action, KnowledgeVersion candidate, String publicId) {
        if (ownProposals != null) {
            ownProposals.refuseOwn(caller, action, AuditService.OBJECT_KNOWLEDGE_VERSION, candidate.getId(), publicId,
                    candidate.getVersion(), candidate.getCreatedBy(), candidate.getDomainCodes());
        }
    }

    /**
     * Creates a new knowledge identity with version 1 in PROPOSED state.
     * Anyone holding the propose scope may call this, agents included: that is
     * the whole point of PROPOSE_ONLY.
     */
    @Transactional
    public KnowledgeVersion propose(ProposeKnowledgeCommand command, CallerIdentity caller) {
        domainGuard.requireGoverned(command.domainCodes());
        requireProposeScope(caller);
        var now = clock.instant();
        var entry = entryRepository.save(new KnowledgeEntry(
                publicIdSequence.nextKnowledgePublicId(),
                command.type(),
                caller.subject(),
                now));
        return persistProposal(entry, 1L, null, command, null, caller, now);
    }

    /**
     * Proposes knowledge an external agent suggested (ADR-053 amendment 1):
     * a new item of its own, origin EXTERNAL_AGENT, the {@code ENR-} request as
     * its reference, confidence
     * {@link com.isc.edrak.common.ExternalSuggestion#CONFIDENCE}. The caller is
     * whoever the request was made for, so the proposal is theirs to answer
     * for; the origin says whose words it is. Confirming it later changes
     * neither the origin nor the confidence.
     */
    @Transactional
    public KnowledgeVersion proposeExternalSuggestion(ProposeKnowledgeCommand command,
                                                      com.isc.edrak.common.ExternalSuggestion suggestion,
                                                      CallerIdentity caller) {
        domainGuard.requireGoverned(command.domainCodes());
        requireProposeScope(caller);
        var now = clock.instant();
        var entry = entryRepository.save(new KnowledgeEntry(
                publicIdSequence.nextKnowledgePublicId(), command.type(), caller.subject(), now));
        return persistProposal(entry, 1L, null, command, suggestion, caller, now);
    }

    /**
     * Adds a new PROPOSED version to existing knowledge. The proposal records
     * which confirmed version it intends to supersede, but supersession only
     * takes effect on confirmation.
     */
    @Transactional
    public KnowledgeVersion proposeNewVersion(String publicId, ProposeKnowledgeCommand command,
                                              CallerIdentity caller) {
        requireProposeScope(caller);
        var entry = requireEntry(publicId);
        var nextVersion = versionRepository.highestVersion(entry.getId()) + 1;
        var incumbent = versionRepository
                .findByEntryIdAndState(entry.getId(), LifecycleState.CONFIRMED)
                .map(KnowledgeVersion::getVersion)
                .orElse(null);
        return persistProposal(entry, nextVersion, incumbent, command, inheritedSuggestion(entry.getId()).orElse(null),
                caller, clock.instant());
    }

    /**
     * The external suggestion a new version inherits, if the version it builds
     * on is one — the rule experiences and pains follow: the origin label and
     * 0.5 stay until people's evidence raises it, whoever proposes the new
     * wording and by whichever path. What it builds on is the latest live
     * version, the highest PROPOSED or CONFIRMED one.
     */
    private java.util.Optional<com.isc.edrak.common.ExternalSuggestion> inheritedSuggestion(java.util.UUID entryId) {
        return versionRepository.findByEntryIdOrderByVersionAsc(entryId).stream()
                .filter(v -> v.getState() == LifecycleState.PROPOSED || v.getState() == LifecycleState.CONFIRMED)
                .max(java.util.Comparator.comparingLong(KnowledgeVersion::getVersion))
                .filter(v -> v.getOrigin() == KnowledgeOrigin.EXTERNAL_AGENT && v.getOriginRef() != null)
                .map(v -> new com.isc.edrak.common.ExternalSuggestion(v.getOriginRef()));
    }

    /**
     * Turns a proposal into enterprise truth. The incumbent confirmed version,
     * if any, becomes SUPERSEDED in the same transaction so that recall never
     * observes two current versions of one knowledge entry.
     */
    @Transactional
    public KnowledgeVersion confirm(String publicId, long version, String reason,
                                    CallerIdentity caller) {
        return confirm(publicId, version, reason, false, caller);
    }

    /**
     * The same, with the citation gate.
     *
     * <p>A claim that cites the speaker's words is only as good as the check
     * that they said them, and until 4 October 2026 nothing performed that
     * check at the one moment it mattered. {@code confirm} asked
     * {@code requireValidationAuthority} and nothing else — the word "citation"
     * did not appear in it. Measured the same day: an agent carrying an answer
     * for the enterprise cited a quote resolving to nothing, the seal recorded
     * <em>"No statement of the sealed transcript contains this quote"</em>, and
     * a validator confirmed it anyway, because nothing showed them. That claim
     * is now returned by recall at full authority above knowledge that was
     * earned.
     *
     * <p>A gate, not a wall. An unresolved quote often means only that its
     * conversation has not been sealed yet, which is ordinary; refusing
     * outright would make the honest case unservable. So the validator is told
     * what rests on nothing, and may sign anyway — and that is recorded as the
     * deliberate act it is, against their name.
     *
     * @param acceptUnresolvedEvidence the validator has been told the evidence
     *                                 does not resolve and is signing regardless
     */
    @Transactional
    public KnowledgeVersion confirm(String publicId, long version, String reason,
                                    boolean acceptUnresolvedEvidence, CallerIdentity caller) {
        var candidate = requireVersion(publicId, version);
        requireValidationAuthority(caller, candidate, ACTION_CONFIRM);
        refuseOwn(caller, ACTION_CONFIRM, candidate, publicId);
        return confirmVersion(candidate, publicId, version, reason, acceptUnresolvedEvidence, caller,
                Signer.of(caller));
    }

    /**
     * Confirms a version the same act has just filed in the caller's name, where that act is itself the decision:
     * a person promoting EdrakQi's extraction ({@code ProposalService}: the proposal was the extractor's, the version
     * only its vehicle), and an area expert's ruling on the manufacturing desk (ADR-093, ruling A5: the expert
     * accepts or words a facet and confirms it in one act). The rule that a person never decides their own proposal
     * is not asked here; everything else is, exactly as {@link #confirm(String, long, String, CallerIdentity)}.
     */
    @Transactional
    public KnowledgeVersion confirmFiled(String publicId, long version, String reason, CallerIdentity caller) {
        var candidate = requireVersion(publicId, version);
        requireValidationAuthority(caller, candidate, ACTION_CONFIRM);
        return confirmVersion(candidate, publicId, version, reason, false, caller, Signer.of(caller));
    }

    /**
     * Confirms a proposal as one readiness aspect of an experience, under the
     * authority {@link com.isc.edrak.aspectauthority.AspectAuthorityService}
     * found for this caller and this version (ADR-068).
     *
     * <p>A separate door rather than a widening of the ordinary one: the
     * ordinary confirmation still asks {@code canValidate} and nothing else, so
     * nobody gains or loses anything there. The grant is the authority; the
     * validation record names whom the grant says signed — a capability's
     * registry id and its function, or the fallback person. The citation gate
     * applies exactly as it does to a person: unresolved evidence is refused,
     * and an aspect authority cannot sign over it.
     */
    @Transactional
    public KnowledgeVersion confirmAsAspect(String publicId, long version, String reason,
                                            com.isc.edrak.aspectauthority.AspectGrant grant, CallerIdentity caller) {
        var candidate = requireVersion(publicId, version);
        requireGrant(grant, candidate, caller, ACTION_CONFIRM);
        return confirmVersion(candidate, publicId, version, reason, false, caller,
                new Signer(grant.signatorySubject(), grant.signatoryFunction()));
    }

    /** Refuses a proposal as one readiness aspect, under the same authority as {@link #confirmAsAspect}. */
    @Transactional
    public KnowledgeVersion rejectAsAspect(String publicId, long version, String reason,
                                           com.isc.edrak.aspectauthority.AspectGrant grant, CallerIdentity caller) {
        var candidate = requireVersion(publicId, version);
        requireGrant(grant, candidate, caller, ACTION_REJECT);
        return rejectVersion(candidate, publicId, version, reason, caller,
                new Signer(grant.signatorySubject(), grant.signatoryFunction()));
    }

    /**
     * Who a validation record names: the caller, whom an aspect grant says signed, or EdrakQi under a standing rule.
     *
     * @param authority the level to stamp; null for the caller's own
     * @param underRule the standing rule the decision was taken under; null when it was not
     */
    private record Signer(String subject, String function, Integer authority, RuleAttribution underRule) {

        Signer(String subject, String function) {
            this(subject, function, null, null);
        }

        static Signer of(CallerIdentity caller) {
            return new Signer(caller.subject(), caller.function());
        }

        ValidationRecord record(java.util.UUID versionId, ValidationDecision decision, String reason, int level,
                                java.time.Instant at) {
            return underRule == null
                    ? new ValidationRecord(versionId, AuditService.OBJECT_KNOWLEDGE_VERSION, decision, reason, subject,
                            function, level, at, CorrelationId.current())
                    : new ValidationRecord(versionId, AuditService.OBJECT_KNOWLEDGE_VERSION, decision, reason, subject,
                            function, level, at, CorrelationId.current(), underRule.ref(), underRule.approvedBy(),
                            underRule.approvedOn());
        }
    }

    /** The rule a confirmation was taken under, as the validation record names it (ADR-075). */
    private record RuleAttribution(String ref, String approvedBy, LocalDate approvedOn) {
    }

    private void requireGrant(com.isc.edrak.aspectauthority.AspectGrant grant, KnowledgeVersion candidate,
                              CallerIdentity caller, String action) {
        if (grant != null && grant.authorizes(candidate.getId(), caller)) {
            return;
        }
        auditService.recordDenied(caller, action, AuditService.OBJECT_KNOWLEDGE_VERSION,
                candidate.getId(), candidate.getEntry().getPublicId(), candidate.getVersion(),
                Map.of("reason", "no aspect grant for this caller and version",
                        "actorType", caller.actorType().name()));
        throw new NotAuthorizedException("No aspect authority was found for this caller and this version.");
    }

    private KnowledgeVersion confirmVersion(KnowledgeVersion candidate, String publicId, long version, String reason,
                                            boolean acceptUnresolvedEvidence, CallerIdentity caller, Signer signer) {
        var citationService = citations.getIfAvailable();
        var citationRows = citationService == null
                ? java.util.List.<com.isc.edrak.provenance.ObjectSourceRef>of()
                : citationService.unresolvedFor(AuditService.OBJECT_KNOWLEDGE_VERSION, candidate.getId());
        var unresolved = citationRows.stream()
                .map(com.isc.edrak.provenance.ObjectSourceRef::getQuote)
                .filter(java.util.Objects::nonNull).toList();
        // The same split the experience and decision gates record. It was added
        // there and not here, so this gate — the first one built — was the only
        // one that could not tell a quote awaiting a seal from one a seal looked
        // for and did not find. Those are different findings about the evidence
        // and the record has to be able to count them apart.
        var condemned = citationRows.stream()
                .filter(ref -> ref.getUnresolvedReason() != null).count();
        var pending = unresolved.size() - condemned;
        if (!unresolved.isEmpty() && !acceptUnresolvedEvidence) {
            auditService.recordDenied(caller, ACTION_CONFIRM, AuditService.OBJECT_KNOWLEDGE_VERSION,
                    candidate.getId(), publicId, version,
                    Map.of("reason", "evidence does not resolve",
                            "unresolvedQuotes", unresolved.size(),
                            "unresolvedPending", pending,
                            "unresolvedCondemned", condemned));
            throw new com.isc.edrak.provenance.UnresolvedEvidenceException(publicId, version, unresolved);
        }
        // The second press is recorded with why it was pressed (ADR-036 amendment 2).
        com.isc.edrak.provenance.EvidenceOverride.requireReason(reason, unresolved.size(), auditService, caller,
                ACTION_CONFIRM, AuditService.OBJECT_KNOWLEDGE_VERSION, candidate.getId(), publicId, version);

        var now = clock.instant();
        var today = LocalDate.ofInstant(now, ZoneOffset.UTC);
        var level = signer.authority() != null ? signer.authority() : authorityService.authorityLevelOf(caller);

        var incumbent = versionRepository
                .findAndLockByEntryIdAndState(candidate.getEntry().getId(), LifecycleState.CONFIRMED);
        incumbent.ifPresent(previous -> {
            // The outgoing version stops being effective the moment its
            // successor starts, so no date range covers both.
            var supersededFrom = candidate.getEffectiveFrom() == null
                    ? today
                    : candidate.getEffectiveFrom().minusDays(1);
            previous.markSuperseded(supersededFrom);
            // ux_knowledge_version_single_confirmed permits exactly one
            // CONFIRMED row per entry and is not deferrable, so the incumbent
            // must be stood down in the database before its successor takes
            // over. Hibernate does not order the two updates on its own.
            versionRepository.saveAndFlush(previous);
            validationRepository.save(signer.record(previous.getId(), ValidationDecision.SUPERSEDE,
                    "Superseded by version %d.".formatted(version), level, now));
            auditService.recordAllowed(caller, ACTION_SUPERSEDE, AuditService.OBJECT_KNOWLEDGE_VERSION,
                    previous.getId(), publicId, previous.getVersion(),
                    Map.of("supersededBy", version));
            recordProjectionEvent(EventType.KNOWLEDGE_SUPERSEDED, previous, publicId);
        });

        // Older proposals of the same entry are overtaken: a person decides the latest, not each draft.
        for (var older : versionRepository.findByEntryIdOrderByVersionAsc(candidate.getEntry().getId())) {
            if (older.getState() == LifecycleState.PROPOSED && older.getVersion() < version) {
                older.transitionTo(LifecycleState.REJECTED);
                older.recordValidation(signer.subject(), level, now);
                validationRepository.save(signer.record(older.getId(), ValidationDecision.REJECT,
                        "Overtaken by the confirmation of version %d.".formatted(version), level, now));
                auditService.recordAllowed(caller, ACTION_REJECT, AuditService.OBJECT_KNOWLEDGE_VERSION, older.getId(), publicId,
                        older.getVersion(), Map.of("overtakenBy", version));
                recordProjectionEvent(EventType.KNOWLEDGE_REJECTED, older, publicId);
            }
        }

        candidate.transitionTo(LifecycleState.CONFIRMED);
        candidate.recordValidation(signer.subject(), level, now);
        validationRepository.save(signer.record(candidate.getId(), ValidationDecision.APPROVE, reason, level, now));

        var detail = new HashMap<String, Object>();
        detail.put("reason", reason);
        incumbent.ifPresent(previous -> detail.put("supersededVersion", previous.getVersion()));
        if (signer.underRule() != null) {
            // ADR-075: the act is EdrakQi's, the authority the rule's and its approver's; the audit names all three.
            detail.put("underRule", signer.underRule().ref());
            detail.put("ruleApprovedBy", signer.underRule().approvedBy());
            detail.put("ruleApprovedOn", signer.underRule().approvedOn().toString());
        }
        if (!unresolved.isEmpty()) {
            // Signed over evidence that rests on nothing. On the record as a
            // decision, not as an absence: whoever reads this later can see
            // that the validator was told and chose.
            detail.put("acceptedUnresolvedEvidence", unresolved.size());
            detail.put("acceptedPending", pending);
            detail.put("acceptedCondemned", condemned);
            log.warn("{} v{} confirmed by {} over {} quote(s) that no sealed statement contains.",
                    publicId, version, caller.subject(), unresolved.size());
        }
        auditService.recordAllowed(caller, ACTION_CONFIRM, AuditService.OBJECT_KNOWLEDGE_VERSION,
                candidate.getId(), publicId, version, detail);
        // Section 18: the event commits with the canonical change, never after
        // it. If this transaction rolls back the event goes with it.
        recordProjectionEvent(EventType.KNOWLEDGE_CONFIRMED, candidate, publicId);
        // The far end of the receiving dock. A request that this proposal
        // answered is now closed - by success, by this person, in this
        // transaction. Called here rather than from an event listener precisely
        // so the closure carries the validator who signed it: a request closed
        // by "edrakqi" would record the system taking a decision a human took.
        var dock = acquisitions.getIfAvailable();
        if (dock != null) {
            dock.confirmed(publicId, caller);
        }
        return candidate;
    }

    /**
     * Confirms a proposed version under a confirmed standing rule (owner, 18 October 2026): EdrakQi acts, in the
     * name of the person who confirmed the rule and the rule's; the citation gate stays in force.
     *
     * <p>The rule handed in is a claim; the record decides (as ADR-068's gate reads its verdict back before acting).
     * Refused, with the refusal audited, unless every one of these holds now:
     *
     * <ul>
     *   <li>the caller is the system (EdrakQi), never a person and never an agent;</li>
     *   <li>the rule, at that version, is CONFIRMED on the record and says what the caller says it does;</li>
     *   <li>the person who confirmed it still holds validate authority over its area;</li>
     *   <li>every area of the knowledge is the rule's area, and it is not kept manual: a rule speaks for the one
     *       area its approver answers for, so knowledge spanning several stays a person's;</li>
     *   <li>the knowledge is PROPOSED, at or below the rule's ceiling, and no confirmed version of the same entry
     *       stands (superseding confirmed truth stays a person's);</li>
     *   <li>its evidence resolves: an unresolved quote is refused, never signed over.</li>
     * </ul>
     *
     * <p>The rule's conditions on the evidence itself (from the person, corroborated, uncontradicted, the daily cap)
     * are the evaluator's ({@link com.isc.edrak.standingrule.StandingRuleEvaluator}), which calls this only when they
     * all held. The validation record names EdrakQi as signer with function STANDING_RULE, the rule, the approver and
     * the day they confirmed it, and stamps the approver's authority level.
     */
    @Transactional
    public KnowledgeVersion confirmUnderRule(String publicId, long version,
                                             com.isc.edrak.standingrule.StandingRule rule, CallerIdentity system) {
        var candidate = requireVersion(publicId, version);
        var refusal = whyNotUnderRule(candidate, rule, system);
        if (refusal != null) {
            auditService.recordDenied(system, ACTION_CONFIRM, AuditService.OBJECT_KNOWLEDGE_VERSION,
                    candidate.getId(), publicId, version,
                    Map.of("reason", refusal, "underRule", rule == null ? "none" : rule.ref() + " v" + rule.version(),
                            "actorType", system.actorType().name()));
            if (system.actorType() != com.isc.edrak.security.ActorType.SYSTEM) {
                throw new NotAuthorizedException("Only EdrakQi confirms under a standing rule: " + refusal + ".");
            }
            throw new com.isc.edrak.governance.RefusedException("NOT_UNDER_RULE", 409,
                    "%s v%d is not confirmed under %s: %s.".formatted(publicId, version,
                            rule == null ? "no rule" : rule.ref() + " v" + rule.version(), refusal),
                    "It waits for a person with authority over its area, as any proposal does.");
        }
        var stored = standingRules.getObject().find(rule.ref(), rule.version()).orElseThrow();
        var approvedOn = LocalDate.ofInstant(stored.confirmedAt(), ZoneOffset.UTC);
        var reason = "Confirmed under rule %s approved by %s on %s".formatted(stored.citation(), stored.confirmedBy(),
                approvedOn);
        var level = authorityService.authorityLevelOf(approver(stored.confirmedBy(), stored.confirmedByFunction()));
        return confirmVersion(candidate, publicId, version, reason, false, system,
                new Signer(system.subject(), STANDING_RULE_SIGNER_FUNCTION, level,
                        new RuleAttribution(stored.citation(), stored.confirmedBy(), approvedOn)));
    }

    /** The function a confirmation under a standing rule is signed with (ADR-075). */
    public static final String STANDING_RULE_SIGNER_FUNCTION = "STANDING_RULE";

    /** Why this version may not be confirmed under this rule now, or null when it may. */
    private String whyNotUnderRule(KnowledgeVersion candidate, com.isc.edrak.standingrule.StandingRule rule,
                                   CallerIdentity system) {
        if (system.actorType() != com.isc.edrak.security.ActorType.SYSTEM) {
            return system.isAgent() ? "an agent never confirms" : "a person confirms directly, not under a rule";
        }
        if (rule == null) {
            return "no rule was named";
        }
        var records = standingRules.getIfAvailable();
        if (records == null) {
            return "standing rules are not available here";
        }
        var stored = records.find(rule.ref(), rule.version()).orElse(null);
        if (stored == null) {
            return rule.ref() + " v" + rule.version() + " is not on the record";
        }
        if (stored.state() != com.isc.edrak.standingrule.StandingRuleState.CONFIRMED) {
            return stored.citation() + " is " + stored.state() + ", not confirmed";
        }
        if (!stored.rule().equals(rule)) {
            return "the rule named differs from " + stored.citation() + " as it stands on the record";
        }
        var approver = approver(stored.confirmedBy(), stored.confirmedByFunction());
        if (approver == null || !authorityService.canValidate(approver, java.util.List.of(stored.domainCode()))) {
            return stored.confirmedBy() + ", who confirmed " + stored.citation() + ", no longer holds authority over "
                    + stored.domainCode();
        }
        var domains = candidate.getDomainCodes();
        if (domains == null || domains.isEmpty() || !domains.stream().allMatch(stored.domainCode()::equals)) {
            return "its areas " + domains + " are not " + stored.domainCode() + " alone";
        }
        if (records.excluded(stored.domainCode())) {
            return "area " + stored.domainCode() + " is kept manual";
        }
        if (candidate.getState() != LifecycleState.PROPOSED) {
            return "it is " + candidate.getState() + ", not proposed";
        }
        // Agents propose, a person confirms: evidence the constitutional gate reads (vision:, principle:) is never
        // confirmed under a rule, whatever else it carries (ADR-068 §3.1, vision statements §6).
        var constitutional = com.isc.edrak.aspectauthority.AspectAuthorityService.constitutionalTags(
                candidate.getConceptCodes());
        if (!constitutional.isEmpty()) {
            return "it carries " + String.join(", ", constitutional) + ": evidence for EdrakQi's constitutional gate "
                    + "is confirmed only by a person";
        }
        if (!stored.ceiling().isAtLeastAsSensitiveAs(candidate.getClassification())) {
            return "it is " + candidate.getClassification() + ", above the rule's ceiling " + stored.ceiling();
        }
        if (versionRepository.findByEntryIdAndState(candidate.getEntry().getId(), LifecycleState.CONFIRMED).isPresent()) {
            return "a confirmed version of the same entry stands; superseding it is a person's decision";
        }
        return null;
    }

    /** The rule's approver as the authority gate sees a person of their function. */
    private static CallerIdentity approver(String subject, String function) {
        if (subject == null || function == null) {
            return null;
        }
        return new CallerIdentity(subject, com.isc.edrak.security.ActorType.HUMAN, null, function,
                com.isc.edrak.common.Classification.RESTRICTED, java.util.Set.of(CallerIdentity.SCOPE_VALIDATE));
    }

    /** Refuses a proposal. A rejected version is terminal and never recalled. */
    @Transactional
    public KnowledgeVersion reject(String publicId, long version, String reason,
                                   CallerIdentity caller) {
        var candidate = requireVersion(publicId, version);
        requireValidationAuthority(caller, candidate, ACTION_REJECT);
        refuseOwn(caller, ACTION_REJECT, candidate, publicId);
        return rejectVersion(candidate, publicId, version, reason, caller, Signer.of(caller));
    }

    /**
     * Withdraws knowledge automatic enrichment proposed, now that it lives on as a Helix suggestion (the owner,
     * 18 October 2026): REJECTED through the ordinary path, with the reason naming the {@code SUG-}. Only the
     * system does this, only to an outside agent's PROPOSED version; one already decided is left as it is.
     */
    @Transactional
    public java.util.Optional<KnowledgeVersion> withdrawAsSuggestion(String publicId, long version,
                                                                     String suggestionRef, CallerIdentity caller) {
        if (caller.actorType() != com.isc.edrak.security.ActorType.SYSTEM) {
            auditService.recordDenied(caller, ACTION_REJECT, AuditService.OBJECT_KNOWLEDGE_VERSION, null,
                    publicId, version, Map.of("reason", "only the system withdraws a proposal moved to Helix suggestions"));
            throw new NotAuthorizedException(
                    "Only the system withdraws a proposal moved to Helix suggestions.");
        }
        if (suggestionRef == null || !suggestionRef.matches("^SUG-\\d{8}$")) {
            throw new IllegalArgumentException("A withdrawal names the SUG- it moved to, not " + suggestionRef + ".");
        }
        var candidate = requireVersion(publicId, version);
        if (candidate.getState() != LifecycleState.PROPOSED) {
            return java.util.Optional.empty();
        }
        if (candidate.getOrigin() != KnowledgeOrigin.EXTERNAL_AGENT) {
            throw new IllegalStateException(("%s version %d is not an outside agent's suggestion; it is never moved "
                    + "to Helix suggestions.").formatted(publicId, version));
        }
        var reason = com.isc.edrak.suggestion.SuggestionMove.reason(suggestionRef);
        return java.util.Optional.of(rejectVersion(candidate, publicId, version, reason, caller, Signer.of(caller)));
    }

    /**
     * PROPOSED → WITHDRAWN on the person's word (ADR-081, decision 3): the
     * rule services, patterns, solutions, pains and experiences follow — only
     * the agent that proposed the version, from the session it was proposed
     * in, quoting the person's turns synced after it
     * ({@link com.isc.edrak.withdrawal.Withdrawals}). Validation record, audit,
     * outbox KNOWLEDGE_WITHDRAWN; not a judgement, and not recalled, as a
     * rejected version is not. Knowledge has no {@code supersedes}: withdraw,
     * then propose what the person says now.
     */
    @Transactional
    public com.isc.edrak.withdrawal.Withdrawals.Withdrawn withdraw(String publicId, long version,
                                                                    com.isc.edrak.withdrawal.Withdrawals.Request request,
                                                                    CallerIdentity caller) {
        var entry = requireEntry(publicId);
        entryRepository.lockById(entry.getId());
        var candidate = versionRepository.findByEntryIdAndVersion(entry.getId(), version)
                .filter(v -> caller.mayRead(v.getClassification()))
                .orElseThrow(() -> new KnowledgeNotFoundException(publicId, version));
        var proposal = new com.isc.edrak.withdrawal.Withdrawals.Proposal(com.isc.edrak.withdrawal.ProposalKind.KNOWLEDGE,
                entry.getPublicId(), candidate.getVersion(), entry.getId(), candidate.getState(),
                candidate.getCreatedBy(), candidate.getCreatedAt(), null, candidate.getTitle(),
                candidate.getDomainCodes(), candidate.getClassification());
        var word = withdrawals.require(proposal, request, caller);
        var now = clock.instant();
        candidate.transitionTo(LifecycleState.WITHDRAWN);
        versionRepository.saveAndFlush(candidate);
        validationRepository.save(new ValidationRecord(
                candidate.getId(), AuditService.OBJECT_KNOWLEDGE_VERSION,
                ValidationDecision.WITHDRAW, word.reason(), caller.subject(), caller.function(),
                authorityService.authorityLevelOf(caller), now, CorrelationId.current()));
        var withdrawal = withdrawals.record(proposal, word, null);
        auditService.recordAllowed(caller, ACTION_WITHDRAWN, AuditService.OBJECT_KNOWLEDGE_VERSION,
                candidate.getId(), entry.getPublicId(), version, word.detail(null, false));
        recordProjectionEvent(EventType.KNOWLEDGE_WITHDRAWN, candidate, entry.getPublicId());
        return new com.isc.edrak.withdrawal.Withdrawals.Withdrawn(entry.getPublicId(), version,
                candidate.getState().name(), false, withdrawal);
    }

    private KnowledgeVersion rejectVersion(KnowledgeVersion candidate, String publicId, long version, String reason,
                                           CallerIdentity caller, Signer signer) {
        var now = clock.instant();
        candidate.transitionTo(LifecycleState.REJECTED);
        candidate.recordValidation(signer.subject(), authorityService.authorityLevelOf(caller), now);
        validationRepository.save(new ValidationRecord(
                candidate.getId(), AuditService.OBJECT_KNOWLEDGE_VERSION,
                ValidationDecision.REJECT, reason,
                signer.subject(), signer.function(), authorityService.authorityLevelOf(caller),
                now, CorrelationId.current()));
        auditService.recordAllowed(caller, ACTION_REJECT, AuditService.OBJECT_KNOWLEDGE_VERSION,
                candidate.getId(), publicId, version, Map.of("reason", String.valueOf(reason)));
        recordProjectionEvent(EventType.KNOWLEDGE_REJECTED, candidate, publicId);
        return candidate;
    }

    /**
     * Retires a version from the active corpus. History is retained: archiving
     * changes visibility, it does not delete the record.
     */
    @Transactional
    public KnowledgeVersion archive(String publicId, long version, String reason,
                                    CallerIdentity caller) {
        var candidate = requireVersion(publicId, version);
        requireValidationAuthority(caller, candidate, ACTION_ARCHIVE);

        var now = clock.instant();
        candidate.transitionTo(LifecycleState.ARCHIVED);
        validationRepository.save(new ValidationRecord(
                candidate.getId(), AuditService.OBJECT_KNOWLEDGE_VERSION,
                ValidationDecision.ARCHIVE, reason,
                caller.subject(), caller.function(), authorityService.authorityLevelOf(caller),
                now, CorrelationId.current()));
        auditService.recordAllowed(caller, ACTION_ARCHIVE, AuditService.OBJECT_KNOWLEDGE_VERSION,
                candidate.getId(), publicId, version, Map.of("reason", String.valueOf(reason)));
        recordProjectionEvent(EventType.KNOWLEDGE_ARCHIVED, candidate, publicId);
        return candidate;
    }

    private KnowledgeVersion persistProposal(KnowledgeEntry entry, long version, Long supersedes,
                                             ProposeKnowledgeCommand command,
                                             com.isc.edrak.common.ExternalSuggestion suggestion,
                                             CallerIdentity caller, java.time.Instant now) {
        var proposal = new KnowledgeVersion(
                entry,
                version,
                command.title(),
                command.content(),
                command.structuredContent(),
                command.domainCodes(),
                command.conceptCodes(),
                command.classification(),
                command.effectiveFrom(),
                command.effectiveTo(),
                command.confidence(),
                supersedes,
                command.ownerFunction(),
                caller.subject(),
                now);
        if (suggestion != null) {
            proposal.suggestedBy(suggestion);
        }
        var saved = versionRepository.save(proposal);
        provenanceService.attachEvidence(saved, command.sourceFragmentIds());
        var detail = new java.util.HashMap<String, Object>();
        detail.put("classification", saved.getClassification().name());
        detail.put("domains", saved.getDomainCodes());
        detail.put("evidenceCount", saved.getSourceRefs().size());
        if (saved.getOrigin() != null) {
            detail.put("origin", saved.getOrigin().name());
            detail.put("originRef", saved.getOriginRef());
            detail.put("confidence", saved.getConfidence().doubleValue());
        }
        auditService.recordAllowed(caller, ACTION_PROPOSE, AuditService.OBJECT_KNOWLEDGE_VERSION,
                saved.getId(), entry.getPublicId(), version, detail);
        // Not memory and not projected (ADR-004) — but a published fact, so the
        // session that made the proposal is told where it went (ARP-001 §7.1).
        recordProjectionEvent(EventType.KNOWLEDGE_PROPOSED, saved, entry.getPublicId());
        return saved;
    }

    /**
     * Events are addressed to the knowledge <em>entry</em>, not the version:
     * the projector reprojects the entry's current state, so it needs the
     * stable identity rather than the version that happened to change.
     */
    private void recordProjectionEvent(EventType eventType, KnowledgeVersion version,
                                       String publicId) {
        outboxRecorder.record(eventType, OutboxRecorder.AGGREGATE_KNOWLEDGE,
                version.getEntry().getId(), publicId, version.getVersion(),
                Map.of("state", version.getState().name(),
                        "contentHash", version.getContentHash()));
    }

    private void requireProposeScope(CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            auditService.recordDenied(caller, ACTION_PROPOSE, AuditService.OBJECT_KNOWLEDGE_VERSION,
                    null, null, null, Map.of("reason", "missing scope " + CallerIdentity.SCOPE_PROPOSE));
            throw new NotAuthorizedException(
                    "Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE));
        }
    }

    /**
     * The single authority gate for every state change. A refusal is audited
     * before the exception unwinds the transaction, which is why the denial
     * audit runs in its own transaction.
     */
    private void requireValidationAuthority(CallerIdentity caller, KnowledgeVersion version,
                                            String action) {
        if (authorityService.canValidate(caller, version.getDomainCodes())) {
            return;
        }
        auditService.recordDenied(caller, action, AuditService.OBJECT_KNOWLEDGE_VERSION,
                version.getId(), version.getEntry().getPublicId(), version.getVersion(),
                Map.of("function", String.valueOf(caller.function()),
                        "actorType", caller.actorType().name(),
                        "domains", version.getDomainCodes()));
        if (caller.isAgent()) {
            throw new NotAuthorizedException(
                    "Agent callers may propose knowledge but never validate it (agent-write-mode "
                            + "is PROPOSE_ONLY).");
        }
        throw new NotAuthorizedException(
                "Function %s holds no validation authority over domains %s."
                        .formatted(caller.function(), version.getDomainCodes()));
    }

    private KnowledgeEntry requireEntry(String publicId) {
        return entryRepository.findByPublicId(publicId)
                .orElseThrow(() -> new KnowledgeNotFoundException(publicId));
    }

    private KnowledgeVersion requireVersion(String publicId, long version) {
        var entry = requireEntry(publicId);
        return versionRepository.findByEntryIdAndVersion(entry.getId(), version)
                .orElseThrow(() -> new KnowledgeNotFoundException(publicId, version));
    }
}
