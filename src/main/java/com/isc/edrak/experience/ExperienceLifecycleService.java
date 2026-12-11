package com.isc.edrak.experience;

import com.isc.edrak.common.PublicIdSequence;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.ValidationDecision;
import com.isc.edrak.governance.ValidationRecord;
import com.isc.edrak.governance.ValidationRecordRepository;
import com.isc.edrak.observability.CorrelationId;
import com.isc.edrak.outbox.EventType;
import com.isc.edrak.outbox.OutboxRecorder;
import com.isc.edrak.persona.PersonaService;
import com.isc.edrak.persona.UnresolvedPersonaException;
import com.isc.edrak.provenance.CitationService;
import com.isc.edrak.provenance.ObjectSourceRef;
import com.isc.edrak.provenance.UnresolvedEvidenceException;
import com.isc.edrak.security.CallerIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Governed experience lifecycle (specification sections 6.2 and 12).
 *
 * <p>An experience is governed exactly as knowledge is, and for a sharper
 * reason. Knowledge states what the enterprise believes; an experience states
 * how it intends to treat a person — which capabilities will run, what the
 * person is expected to do, and what they should be left with. An agent may
 * propose that. Only an authority may make it the enterprise's answer
 * (ADR-004).
 *
 * <p>The same supersession rule applies: a redesign is a new version, and
 * confirming it stands the incumbent down in the same transaction, so recall
 * never sees two current definitions of Merchant Onboarding.
 */
@Service
public class ExperienceLifecycleService {

    private static final Logger log = LoggerFactory.getLogger(ExperienceLifecycleService.class);

    static final String ACTION_PROPOSE = "EXPERIENCE_PROPOSED";
    static final String ACTION_CONFIRM = "EXPERIENCE_CONFIRMED";
    static final String ACTION_REJECT = "EXPERIENCE_REJECTED";
    static final String ACTION_SUPERSEDE = "EXPERIENCE_SUPERSEDED";
    static final String ACTION_ARCHIVE = "EXPERIENCE_ARCHIVED";
    public static final String ACTION_WITHDRAWN = "EXPERIENCE_WITHDRAWN";

    private final ExperienceRepository experienceRepository;
    private final com.isc.edrak.domain.DomainGuard domainGuard;
    private final ExperienceVersionRepository versionRepository;
    private final ValidationRecordRepository validationRepository;
    private final AuthorityService authorityService;
    private final PersonaService personaService;
    private final CitationService citations;
    private final AuditService auditService;
    private final OutboxRecorder outboxRecorder;
    private final PublicIdSequence publicIdSequence;
    private final com.isc.edrak.withdrawal.Withdrawals withdrawals;
    private final Clock clock;

    public ExperienceLifecycleService(com.isc.edrak.domain.DomainGuard domainGuard,
                                    ExperienceRepository experienceRepository,
                                      ExperienceVersionRepository versionRepository,
                                      ValidationRecordRepository validationRepository,
                                      AuthorityService authorityService,
                                      PersonaService personaService,
                                      CitationService citations,
                                      AuditService auditService,
                                      OutboxRecorder outboxRecorder,
                                      PublicIdSequence publicIdSequence,
                                      com.isc.edrak.withdrawal.Withdrawals withdrawals,
                                      Clock clock) {
        this.withdrawals = withdrawals;
        this.domainGuard = domainGuard;
        this.experienceRepository = experienceRepository;
        this.versionRepository = versionRepository;
        this.validationRepository = validationRepository;
        this.authorityService = authorityService;
        this.personaService = personaService;
        this.citations = citations;
        this.auditService = auditService;
        this.outboxRecorder = outboxRecorder;
        this.publicIdSequence = publicIdSequence;
        this.clock = clock;
    }

    /**
     * Creates a new experience identity with version 1 in PROPOSED state.
     *
     * <p>Proposing against a code that already exists adds a version to that
     * experience rather than creating a second one. Two rows for Merchant
     * Onboarding would split its memory in half: episodes recorded against one
     * would be invisible to anyone who found the other.
     */
    @Transactional
    public ExperienceVersion propose(ProposeExperienceCommand command, CallerIdentity caller) {
        requireProposeScope(caller);
        domainGuard.requireGoverned(command.domainCodes());
        requireNamedPersonasExist(command, caller);
        var existing = experienceRepository.findByCode(command.code());
        if (existing.isPresent()) {
            return proposeNewVersion(existing.get().getPublicId(), command, caller);
        }
        var now = clock.instant();
        var experience = experienceRepository.save(new Experience(
                publicIdSequence.nextExperiencePublicId(),
                command.code(),
                caller.subject(),
                now));
        return persistProposal(experience, 1L, null, command, caller, now);
    }

    /**
     * Proposes an experience an external agent suggested, as a new experience
     * of its own at {@link com.isc.edrak.common.ExternalSuggestion#CONFIDENCE}.
     *
     * <p>Never a new version of an existing experience: a suggestion added as
     * version 2 of something a person designed would sit in that design's
     * history as if it were a redesign. The caller is the person who asked, so
     * the proposal is theirs to answer for; the origin says whose words it is.
     * Confirming it later changes neither the origin nor the confidence.
     */
    @Transactional
    public ExperienceVersion proposeExternalSuggestion(ProposeExperienceCommand command,
                                                       com.isc.edrak.common.ExternalSuggestion suggestion,
                                                       CallerIdentity caller) {
        requireProposeScope(caller);
        domainGuard.requireGoverned(command.domainCodes());
        requireNamedPersonasExist(command, caller);
        if (experienceRepository.findByCode(command.code()).isPresent()) {
            throw new IllegalStateException(("An experience with code %s already exists; an external "
                    + "suggestion is proposed as a new experience, never as a version of another.")
                    .formatted(command.code()));
        }
        var now = clock.instant();
        var experience = experienceRepository.save(new Experience(
                publicIdSequence.nextExperiencePublicId(), command.code(), caller.subject(), now));
        var version = new ExperienceVersion(experience, 1L, command, null, caller.subject(), now);
        version.suggestedBy(suggestion);
        return persist(experience, version, caller, command.painRefs());
    }

    /**
     * Proposes what the agents agreed in a negotiation (fix 4, ADR-074): a new
     * PROPOSED version of the experience named, or a new experience when
     * {@code reference} is null, with origin {@link ExperienceOrigin#SYSTEM}
     * and the {@code NEG-} as its reference. EdrakQi composed it and Labeeb
     * and Nawaar agreed it; that is still a proposal. Confirming it is a
     * person's act, by the same path and authority as any other version.
     *
     * <p>{@code recordRefs} are the governed records EdrakQi's draft was composed from ({@code PAIN-},
     * {@code SOL-}, {@code SVC-}, {@code TXP-}, V106), kept on the version so its readiness reads the facets the
     * draft filled from those records as they stand, not the draft's words about them.
     */
    @Transactional
    public ExperienceVersion proposeNegotiated(String reference, ProposeExperienceCommand command,
                                               List<String> recordRefs, String negotiationRef,
                                               CallerIdentity caller) {
        requireProposeScope(caller);
        domainGuard.requireGoverned(command.domainCodes());
        requireNamedPersonasExist(command, caller);
        var now = clock.instant();
        ExperienceVersion candidate;
        Experience experience;
        if (reference == null) {
            if (experienceRepository.findByCode(command.code()).isPresent()) {
                throw new IllegalStateException(("An experience with code %s already exists; a new experience "
                        + "agreed in %s needs a code of its own.").formatted(command.code(), negotiationRef));
            }
            experience = experienceRepository.save(new Experience(
                    publicIdSequence.nextExperiencePublicId(), command.code(), caller.subject(), now));
            candidate = new ExperienceVersion(experience, 1L, command, null, caller.subject(), now);
        } else {
            experience = require(reference);
            var incumbent = versionRepository
                    .findByExperienceIdAndState(experience.getId(), LifecycleState.CONFIRMED)
                    .map(ExperienceVersion::getVersion)
                    .orElse(null);
            candidate = new ExperienceVersion(experience, versionRepository.highestVersion(experience.getId()) + 1,
                    command, incumbent, caller.subject(), now);
        }
        candidate.negotiatedIn(negotiationRef);
        candidate.composedFrom(recordRefs);
        return persist(experience, candidate, caller, command.painRefs());
    }

    /**
     * Proposes what EdrakQi composed from its kernels around a core pain (ADR-107): version 1 of a new experience
     * with the code given, or the next version of the experience that code already names. Origin
     * {@link ExperienceOrigin#COMPOSED}, the {@code CPS-} as its reference, and the governed records it was composed
     * from on the version. A proposal like any other: confirming it is an act of authority (ADR-107 stage 4 or a
     * person), never of this method.
     */
    @Transactional
    public ExperienceVersion proposeComposed(ProposeExperienceCommand command, List<String> recordRefs,
                                             String compositionRef, CallerIdentity caller) {
        requireProposeScope(caller);
        domainGuard.requireGoverned(command.domainCodes());
        requireNamedPersonasExist(command, caller);
        var now = clock.instant();
        var existing = experienceRepository.findByCode(command.code());
        Experience experience;
        ExperienceVersion candidate;
        if (existing.isEmpty()) {
            experience = experienceRepository.save(new Experience(
                    publicIdSequence.nextExperiencePublicId(), command.code(), caller.subject(), now));
            candidate = new ExperienceVersion(experience, 1L, command, null, caller.subject(), now);
        } else {
            experience = existing.get();
            experienceRepository.lockById(experience.getId());
            var incumbent = versionRepository
                    .findByExperienceIdAndState(experience.getId(), LifecycleState.CONFIRMED)
                    .map(ExperienceVersion::getVersion)
                    .orElse(null);
            candidate = new ExperienceVersion(experience, versionRepository.highestVersion(experience.getId()) + 1,
                    command, incumbent, caller.subject(), now);
        }
        candidate.composedIn(compositionRef);
        candidate.composedFrom(recordRefs);
        return persist(experience, candidate, caller, command.painRefs());
    }

    /**
     * As {@link #propose}, and, with {@code supersedes}, the correction in
     * one step (ADR-081, decision 2): the PROPOSED version named, of the
     * experience the code names, is withdrawn on the person's words, and this
     * wording becomes its next version, recording the one it superseded. Both
     * in this transaction, or neither. The session is the one the act is
     * performed in ({@link com.isc.edrak.session.OriginSession}).
     */
    @Transactional
    public ExperienceVersion propose(ProposeExperienceCommand command,
                                     com.isc.edrak.withdrawal.Supersedes supersedes, CallerIdentity caller) {
        if (supersedes == null) {
            return propose(command, caller);
        }
        requireProposeScope(caller);
        domainGuard.requireGoverned(command.domainCodes());
        requireNamedPersonasExist(command, caller);
        var experience = experienceRepository.findByCode(command.code())
                .orElseThrow(() -> com.isc.edrak.withdrawal.Supersedes.notPending(command.code(),
                        supersedes.version(), "no experience has the code " + command.code()));
        experienceRepository.lockById(experience.getId());
        var named = supersedes.requireFor(experience.getPublicId());
        var replaced = versionRepository.findByExperienceIdAndVersion(experience.getId(), named)
                .orElseThrow(() -> com.isc.edrak.withdrawal.Supersedes.notPending(experience.getPublicId(), named,
                        experience.getPublicId() + " has no version " + named));
        var nextVersion = versionRepository.highestVersion(experience.getId()) + 1;
        var word = withdrawals.require(proposal(experience, replaced), new com.isc.edrak.withdrawal.Withdrawals.Request(
                com.isc.edrak.session.OriginSession.current(), com.isc.edrak.withdrawal.Supersedes.reason(nextVersion),
                supersedes.sourceQuotes()), caller);
        withdrawVersion(experience, replaced, word, nextVersion, caller);
        var candidate = new ExperienceVersion(experience, nextVersion, command, named, caller.subject(),
                clock.instant());
        inheritedSuggestion(experience.getId()).ifPresent(candidate::suggestedBy);
        return persist(experience, candidate, caller, command.painRefs());
    }

    /**
     * PROPOSED → WITHDRAWN on the person's word (ADR-081, decision 1): only by
     * the agent that proposed the version, from the session it was proposed
     * in, quoting the person's turns synced after it
     * ({@link com.isc.edrak.withdrawal.Withdrawals}). Through the path
     * {@link #reject} takes — validation record, audit, outbox (here
     * EXPERIENCE_WITHDRAWN, which the projector reads as it reads a rejection)
     * — but not a judgement: nobody decided it. An experience is never
     * retired by a rejection, and is not by a withdrawal.
     */
    @Transactional
    public com.isc.edrak.withdrawal.Withdrawals.Withdrawn withdraw(String reference, long version,
                                                                    com.isc.edrak.withdrawal.Withdrawals.Request request,
                                                                    CallerIdentity caller) {
        var experience = require(reference);
        experienceRepository.lockById(experience.getId());
        var candidate = versionRepository.findByExperienceIdAndVersion(experience.getId(), version)
                .filter(v -> caller.mayRead(v.getClassification()))
                .orElseThrow(() -> new ExperienceNotFoundException(reference, version));
        var word = withdrawals.require(proposal(experience, candidate), request, caller);
        return withdrawVersion(experience, candidate, word, null, caller);
    }

    private com.isc.edrak.withdrawal.Withdrawals.Withdrawn withdrawVersion(
            Experience experience, ExperienceVersion candidate, com.isc.edrak.withdrawal.Withdrawals.PersonsWord word,
            Long supersededBy, CallerIdentity caller) {
        var now = clock.instant();
        var publicId = experience.getPublicId();
        candidate.transitionTo(LifecycleState.WITHDRAWN);
        versionRepository.saveAndFlush(candidate);
        validationRepository.save(new ValidationRecord(
                candidate.getId(), AuditService.OBJECT_EXPERIENCE_VERSION,
                ValidationDecision.WITHDRAW, word.reason(), caller.subject(), caller.function(),
                authorityService.authorityLevelOf(caller), now, CorrelationId.current()));
        var withdrawal = withdrawals.record(proposal(experience, candidate), word, supersededBy);
        auditService.recordAllowed(caller, ACTION_WITHDRAWN, AuditService.OBJECT_EXPERIENCE_VERSION,
                candidate.getId(), publicId, candidate.getVersion(), word.detail(supersededBy, false));
        recordProjectionEvent(EventType.EXPERIENCE_WITHDRAWN, candidate, publicId);
        return new com.isc.edrak.withdrawal.Withdrawals.Withdrawn(publicId, candidate.getVersion(),
                candidate.getState().name(), false, withdrawal);
    }

    private com.isc.edrak.withdrawal.Withdrawals.Proposal proposal(Experience experience, ExperienceVersion v) {
        return new com.isc.edrak.withdrawal.Withdrawals.Proposal(com.isc.edrak.withdrawal.ProposalKind.EXPERIENCE,
                experience.getPublicId(), v.getVersion(), experience.getId(), v.getState(), v.getCreatedBy(),
                v.getCreatedAt(), null, v.getName(), v.getDomainCodes(), v.getClassification());
    }

    /** Adds a PROPOSED version to an existing experience. */
    @Transactional
    public ExperienceVersion proposeNewVersion(String reference, ProposeExperienceCommand command,
                                               CallerIdentity caller) {
        requireProposeScope(caller);
        var experience = require(reference);
        var nextVersion = versionRepository.highestVersion(experience.getId()) + 1;
        var incumbent = versionRepository
                .findByExperienceIdAndState(experience.getId(), LifecycleState.CONFIRMED)
                .map(ExperienceVersion::getVersion)
                .orElse(null);
        var candidate = new ExperienceVersion(experience, nextVersion, command, incumbent, caller.subject(),
                clock.instant());
        inheritedSuggestion(experience.getId()).ifPresent(candidate::suggestedBy);
        return persist(experience, candidate, caller, command.painRefs());
    }

    /**
     * A new version that keeps the governed records the version it builds on was composed from (ADR-093): a person who
     * only names the principles an experience answers to has not changed what it was composed from, and its readiness
     * reads the pain and the transaction pattern through them.
     */
    @Transactional
    public ExperienceVersion proposeNewVersion(String reference, ProposeExperienceCommand command,
                                               List<String> recordRefs, CallerIdentity caller) {
        requireProposeScope(caller);
        var experience = require(reference);
        var nextVersion = versionRepository.highestVersion(experience.getId()) + 1;
        var incumbent = versionRepository
                .findByExperienceIdAndState(experience.getId(), LifecycleState.CONFIRMED)
                .map(ExperienceVersion::getVersion)
                .orElse(null);
        var candidate = new ExperienceVersion(experience, nextVersion, command, incumbent, caller.subject(),
                clock.instant());
        if (recordRefs != null && !recordRefs.isEmpty()) {
            candidate.composedFrom(recordRefs);
        }
        inheritedSuggestion(experience.getId()).ifPresent(candidate::suggestedBy);
        return persist(experience, candidate, caller, command.painRefs());
    }

    /**
     * The external suggestion a new version inherits, if the version it
     * builds on is one.
     *
     * <p>The owner's rule: the origin label and confidence 0.5 stay until
     * people's evidence raises it. A person who adds the personas an outside
     * agent's suggestion lacked has completed the suggestion, not replaced it
     * with their own knowledge, so the new version keeps EXTERNAL_AGENT, the
     * {@code ENR-} reference and 0.5 — whoever proposes it, by whichever path.
     * Held here rather than in a controller so REST, MCP and the conversation
     * all inherit alike. What it builds on is the latest live version: the
     * highest PROPOSED or CONFIRMED one.
     */
    private java.util.Optional<com.isc.edrak.common.ExternalSuggestion> inheritedSuggestion(java.util.UUID experienceId) {
        return versionRepository.findByExperienceIdOrderByVersionAsc(experienceId).stream()
                .filter(v -> v.getState() == LifecycleState.PROPOSED || v.getState() == LifecycleState.CONFIRMED)
                .max(java.util.Comparator.comparingLong(ExperienceVersion::getVersion))
                .filter(v -> v.getOrigin() == ExperienceOrigin.EXTERNAL_AGENT && v.getOriginRef() != null)
                .map(v -> new com.isc.edrak.common.ExternalSuggestion(v.getOriginRef()));
    }

    /** No experience without a pain (11 December 2026); absent only where no context wires it. */
    private PainFirst painFirst;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setPainFirst(PainFirst painFirst) {
        this.painFirst = painFirst;
    }

    /** A person never decides their own proposal (1 November 2026); absent only where no context wires it. */
    private com.isc.edrak.governance.OwnProposals ownProposals;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setOwnProposals(com.isc.edrak.governance.OwnProposals ownProposals) {
        this.ownProposals = ownProposals;
    }

    private void refuseOwn(CallerIdentity caller, String action, ExperienceVersion candidate) {
        if (ownProposals != null) {
            ownProposals.refuseOwn(caller, action, AuditService.OBJECT_EXPERIENCE_VERSION, candidate.getId(),
                    candidate.getExperience().getPublicId(), candidate.getVersion(), candidate.getCreatedBy(),
                    candidate.getDomainCodes());
        }
    }

    /**
     * Makes a proposed experience the enterprise's current definition. The
     * incumbent is superseded in the same transaction.
     */
    @Transactional
    public ExperienceVersion confirm(String reference, long version, String reason,
                                     CallerIdentity caller) {
        return confirm(reference, version, reason, false, caller);
    }

    /**
     * Makes a proposed experience the enterprise's current definition.
     *
     * <p>{@code acceptUnresolvedEvidence} is the citation gate's second press.
     * ADR-015 already put a gate on this exact act — an experience cannot be
     * confirmed for an audience nobody defined — and settled that the refusal
     * belongs at confirmation rather than proposal, as a 409: designing against
     * a world still being described is ordinary, making it the enterprise's
     * answer is not. Evidence is the same shape of argument, with one
     * difference that matters: the persona rule is unwaivable, and this one is
     * not. A quote is often unresolved only because the conversation it came
     * from has not been sealed yet, which is ordinary, and a validator may know
     * the evidence stands. So the second press is permitted, and recorded as
     * the deliberate act it is.
     *
     * <p>Why it was missing until now. The gate was written for knowledge on
     * 4 October and reached one path only, so on 6 October the first two
     * experiences ever confirmed — EXP-00000015 and EXP-00000016 — were signed
     * over ten quotes between them that resolve to nothing, and the record says
     * nothing about it. Every one of the 114 citations on experiences is
     * unresolved, so this gate will fire on every confirmation until
     * conversations are sealed. That is the honest state of the evidence, and
     * the detail below says which kind of unresolved it is rather than letting
     * one count stand for two different situations.
     */
    @Transactional
    public ExperienceVersion confirm(String reference, long version, String reason,
                                     boolean acceptUnresolvedEvidence, CallerIdentity caller) {
        return confirm(reference, version, reason, acceptUnresolvedEvidence, caller, true);
    }

    /**
     * Confirms a version the same act has just filed in the caller's name, where that act is itself the decision: an
     * area expert's ruling on the manufacturing desk (ADR-093, ruling A5). The rule that a person never decides their
     * own proposal is not asked here; everything else is, exactly as {@link #confirm}.
     */
    @Transactional
    public ExperienceVersion confirmFiled(String reference, long version, String reason, CallerIdentity caller) {
        return confirm(reference, version, reason, false, caller, false);
    }

    private ExperienceVersion confirm(String reference, long version, String reason,
                                      boolean acceptUnresolvedEvidence, CallerIdentity caller, boolean askOwn) {
        var candidate = requireVersion(reference, version);
        requireValidationAuthority(caller, candidate, ACTION_CONFIRM);
        if (askOwn) {
            refuseOwn(caller, ACTION_CONFIRM, candidate);
        }
        // The personas rule first, because it cannot be waived: no second press
        // may carry an experience past an audience nobody defined, and a
        // validator is never shown the evidence panel for a proposal that would
        // be refused on personas anyway.
        requireResolvablePersonas(candidate, caller);
        requireResolvableCapabilities(candidate, caller);
        // Held until its pain is found: no experience is confirmed with no pain on the record (11 December 2026).
        if (painFirst != null) {
            painFirst.requireForConfirm(candidate.getExperience());
        }

        var unresolved = citations.unresolvedFor(ObjectSourceRef.EXPERIENCE_VERSION, candidate.getId());
        var quotes = unresolved.stream().map(ObjectSourceRef::getQuote)
                .filter(java.util.Objects::nonNull).toList();
        // Two different situations, and a single count hides which one was
        // crossed. A quote whose seal looked and did not find it carries a
        // reason and has already been judged; a quote with no reason is simply
        // waiting for a conversation to be sealed. On staging today all 114 are
        // the second kind, which is exactly why the distinction has to be on
        // the record before anyone leans on this gate.
        var condemned = unresolved.stream().filter(ref -> ref.getUnresolvedReason() != null).count();
        var pending = quotes.size() - condemned;
        if (!quotes.isEmpty() && !acceptUnresolvedEvidence) {
            auditService.recordDenied(caller, ACTION_CONFIRM, AuditService.OBJECT_EXPERIENCE_VERSION,
                    candidate.getId(), candidate.getExperience().getPublicId(), version,
                    Map.of("reason", "evidence does not resolve",
                            "unresolvedQuotes", quotes.size(),
                            "unresolvedPending", pending,
                            "unresolvedCondemned", condemned));
            throw UnresolvedEvidenceException.forExperience(
                    candidate.getExperience().getPublicId(), version, quotes);
        }
        // The second press is recorded with why it was pressed (ADR-036 amendment 2).
        com.isc.edrak.provenance.EvidenceOverride.requireReason(reason, quotes.size(), auditService, caller,
                ACTION_CONFIRM, AuditService.OBJECT_EXPERIENCE_VERSION, candidate.getId(),
                candidate.getExperience().getPublicId(), version);

        var now = clock.instant();
        var today = LocalDate.ofInstant(now, ZoneOffset.UTC);
        var publicId = candidate.getExperience().getPublicId();

        var incumbent = versionRepository.findAndLockByExperienceIdAndState(
                candidate.getExperience().getId(), LifecycleState.CONFIRMED);
        incumbent.ifPresent(previous -> {
            var supersededFrom = candidate.getEffectiveFrom() == null
                    ? today
                    : candidate.getEffectiveFrom().minusDays(1);
            previous.markSuperseded(supersededFrom);
            // ux_experience_confirmed permits one CONFIRMED row per experience
            // and is not deferrable, so the incumbent must stand down in the
            // database before its successor takes over.
            versionRepository.saveAndFlush(previous);
            validationRepository.save(new ValidationRecord(
                    previous.getId(), AuditService.OBJECT_EXPERIENCE_VERSION, ValidationDecision.SUPERSEDE,
                    "Superseded by version %d.".formatted(version),
                    caller.subject(), caller.function(), authorityService.authorityLevelOf(caller),
                    now, CorrelationId.current()));
            auditService.recordAllowed(caller, ACTION_SUPERSEDE,
                    AuditService.OBJECT_EXPERIENCE_VERSION, previous.getId(), publicId,
                    previous.getVersion(), Map.of("supersededBy", version));
            recordProjectionEvent(EventType.EXPERIENCE_SUPERSEDED, previous, publicId);
        });

        // Older proposals of the same experience are overtaken: a person decides the latest, not each draft.
        for (var older : versionRepository.findByExperienceIdOrderByVersionAsc(candidate.getExperience().getId())) {
            if (older.getState() == LifecycleState.PROPOSED && older.getVersion() < version) {
                older.transitionTo(LifecycleState.REJECTED);
                older.recordValidation(caller.subject(), authorityService.authorityLevelOf(caller), now);
                validationRepository.save(new ValidationRecord(older.getId(), AuditService.OBJECT_EXPERIENCE_VERSION, ValidationDecision.REJECT,
                        "Overtaken by the confirmation of version %d.".formatted(version), caller.subject(), caller.function(),
                        authorityService.authorityLevelOf(caller), now, CorrelationId.current()));
                auditService.recordAllowed(caller, ACTION_REJECT, AuditService.OBJECT_EXPERIENCE_VERSION, older.getId(), publicId,
                        older.getVersion(), Map.of("overtakenBy", version));
                recordProjectionEvent(EventType.EXPERIENCE_REJECTED, older, publicId);
            }
        }

        candidate.transitionTo(LifecycleState.CONFIRMED);
        candidate.recordValidation(caller.subject(), authorityService.authorityLevelOf(caller), now);
        validationRepository.save(new ValidationRecord(
                candidate.getId(), AuditService.OBJECT_EXPERIENCE_VERSION,
                ValidationDecision.APPROVE, reason,
                caller.subject(), caller.function(), authorityService.authorityLevelOf(caller),
                now, CorrelationId.current()));

        var detail = new HashMap<String, Object>();
        detail.put("reason", reason);
        incumbent.ifPresent(previous -> detail.put("supersededVersion", previous.getVersion()));
        if (!quotes.isEmpty()) {
            // The crossing is the record's, not a log line's: a confirmation
            // signed over evidence that resolves to nothing has to be countable
            // afterwards, by cause.
            detail.put("acceptedUnresolvedEvidence", quotes.size());
            detail.put("acceptedPending", pending);
            detail.put("acceptedCondemned", condemned);
            log.warn("{} v{} confirmed by {} over {} quote(s) that no sealed statement contains "
                            + "({} pending a seal, {} already judged unfindable).",
                    publicId, version, caller.subject(), quotes.size(), pending, condemned);
        }
        auditService.recordAllowed(caller, ACTION_CONFIRM, AuditService.OBJECT_EXPERIENCE_VERSION,
                candidate.getId(), publicId, version, detail);
        recordProjectionEvent(EventType.EXPERIENCE_CONFIRMED, candidate, publicId);
        return candidate;
    }

    @Transactional
    public ExperienceVersion reject(String reference, long version, String reason,
                                    CallerIdentity caller) {
        var candidate = requireVersion(reference, version);
        requireValidationAuthority(caller, candidate, ACTION_REJECT);
        refuseOwn(caller, ACTION_REJECT, candidate);

        var now = clock.instant();
        var publicId = candidate.getExperience().getPublicId();
        candidate.transitionTo(LifecycleState.REJECTED);
        candidate.recordValidation(caller.subject(), authorityService.authorityLevelOf(caller), now);
        validationRepository.save(new ValidationRecord(
                candidate.getId(), AuditService.OBJECT_EXPERIENCE_VERSION,
                ValidationDecision.REJECT, reason,
                caller.subject(), caller.function(), authorityService.authorityLevelOf(caller),
                now, CorrelationId.current()));
        auditService.recordAllowed(caller, ACTION_REJECT, AuditService.OBJECT_EXPERIENCE_VERSION,
                candidate.getId(), publicId, version, Map.of("reason", String.valueOf(reason)));
        recordProjectionEvent(EventType.EXPERIENCE_REJECTED, candidate, publicId);
        return candidate;
    }

    /**
     * Withdraws a version automatic enrichment proposed, because it now lives
     * as a Helix suggestion (the owner, 18 October 2026; V100): PROPOSED →
     * REJECTED with the reason "Moved to Helix suggestions as SUG-…", through
     * the path {@link #reject} takes (validation record, audit, outbox
     * EXPERIENCE_REJECTED). Only the system withdraws, and only a version of
     * origin {@link ExperienceOrigin#EXTERNAL_AGENT} still PROPOSED; empty, and
     * nothing written, when it is no longer PROPOSED.
     */
    @Transactional
    public java.util.Optional<ExperienceVersion> withdrawAsSuggestion(String reference, long version,
                                                                      String suggestionRef, CallerIdentity caller) {
        if (caller.actorType() != com.isc.edrak.security.ActorType.SYSTEM) {
            auditService.recordDenied(caller, ACTION_REJECT, AuditService.OBJECT_EXPERIENCE_VERSION, null,
                    reference, version, Map.of("reason", "only the system withdraws a proposal moved to Helix suggestions"));
            throw new NotAuthorizedException("Only the system withdraws a proposal moved to Helix suggestions.");
        }
        if (suggestionRef == null || !suggestionRef.matches("^SUG-\\d{8}$")) {
            throw new IllegalArgumentException("A withdrawal names the SUG- it moved to, not " + suggestionRef + ".");
        }
        var candidate = requireVersion(reference, version);
        if (candidate.getState() != LifecycleState.PROPOSED) {
            return java.util.Optional.empty();
        }
        if (candidate.getOrigin() != ExperienceOrigin.EXTERNAL_AGENT) {
            throw new IllegalStateException(("%s version %d is not an outside agent's suggestion; it is never moved "
                    + "to Helix suggestions.").formatted(reference, version));
        }
        var reason = com.isc.edrak.suggestion.SuggestionMove.reason(suggestionRef);
        var now = clock.instant();
        var level = authorityService.authorityLevelOf(caller);
        var publicId = candidate.getExperience().getPublicId();
        candidate.transitionTo(LifecycleState.REJECTED);
        candidate.recordValidation(caller.subject(), level, now);
        validationRepository.save(new ValidationRecord(
                candidate.getId(), AuditService.OBJECT_EXPERIENCE_VERSION,
                ValidationDecision.REJECT, reason, caller.subject(), caller.function(), level,
                now, CorrelationId.current()));
        auditService.recordAllowed(caller, ACTION_REJECT, AuditService.OBJECT_EXPERIENCE_VERSION,
                candidate.getId(), publicId, version, Map.of("reason", reason, "movedTo", suggestionRef));
        recordProjectionEvent(EventType.EXPERIENCE_REJECTED, candidate, publicId);
        return java.util.Optional.of(candidate);
    }

    @Transactional
    public ExperienceVersion archive(String reference, long version, String reason,
                                     CallerIdentity caller) {
        var candidate = requireVersion(reference, version);
        requireValidationAuthority(caller, candidate, ACTION_ARCHIVE);

        var now = clock.instant();
        var publicId = candidate.getExperience().getPublicId();
        candidate.transitionTo(LifecycleState.ARCHIVED);
        validationRepository.save(new ValidationRecord(
                candidate.getId(), AuditService.OBJECT_EXPERIENCE_VERSION,
                ValidationDecision.ARCHIVE, reason,
                caller.subject(), caller.function(), authorityService.authorityLevelOf(caller),
                now, CorrelationId.current()));
        auditService.recordAllowed(caller, ACTION_ARCHIVE, AuditService.OBJECT_EXPERIENCE_VERSION,
                candidate.getId(), publicId, version, Map.of("reason", String.valueOf(reason)));
        recordProjectionEvent(EventType.EXPERIENCE_ARCHIVED, candidate, publicId);
        return candidate;
    }

    /**
     * The domains of an experience's current confirmed version.
     *
     * <p>An assembly inherits these: it is a statement about how that
     * experience is delivered, so the function that owns the experience is the
     * one that may commit to a composition of it. An experience with no
     * confirmed version yields no domains, which no function can validate —
     * the correct answer, since there is nothing yet to compose against.
     */
    @Transactional(readOnly = true)
    public java.util.List<String> domainsOf(java.util.UUID experienceId) {
        return versionRepository.findByExperienceIdAndState(experienceId, LifecycleState.CONFIRMED)
                .map(ExperienceVersion::getDomainCodes)
                .orElseGet(java.util.List::of);
    }

    /** ADR-086: what ISC's register says about the capabilities an experience names. */
    private com.isc.edrak.capabilitycontext.CapabilityStandings capabilityStandings;

    @org.springframework.beans.factory.annotation.Autowired
    void setCapabilityStandings(com.isc.edrak.capabilitycontext.CapabilityStandings capabilityStandings) {
        this.capabilityStandings = capabilityStandings;
    }

    /**
     * ADR-086: an experience is confirmed only naming capabilities ISC's register holds (ISC or a builder block, not
     * retired) or declared gaps ({@code gap.<id>}). Refused as CAPABILITY_REF_UNRESOLVED otherwise, and audited.
     */
    private void requireResolvableCapabilities(ExperienceVersion candidate, CallerIdentity caller) {
        if (capabilityStandings == null) {
            return;
        }
        try {
            capabilityStandings.requireResolvable(candidate.getCapabilityRefs(),
                    candidate.getExperience().getPublicId() + " v" + candidate.getVersion());
        } catch (com.isc.edrak.governance.RefusedException refused) {
            auditService.recordDenied(caller, ACTION_CONFIRM, AuditService.OBJECT_EXPERIENCE_VERSION,
                    candidate.getId(), candidate.getExperience().getPublicId(), candidate.getVersion(),
                    Map.of("reason", refused.code(), "capabilityRefs", candidate.getCapabilityRefs()));
            throw refused;
        }
    }

    /** Accepts the Edrak public id or the business code (section 14). */
    @Transactional(readOnly = true)
    public Experience require(String reference) {
        return experienceRepository.findByPublicId(reference)
                .or(() -> experienceRepository.findByCode(reference))
                .orElseThrow(() -> new ExperienceNotFoundException(reference));
    }

    private ExperienceVersion persistProposal(Experience experience, long version, Long supersedes,
                                              ProposeExperienceCommand command,
                                              CallerIdentity caller, java.time.Instant now) {
        return persist(experience, new ExperienceVersion(
                experience, version, command, supersedes, caller.subject(), now), caller, command.painRefs());
    }

    private ExperienceVersion persist(Experience experience, ExperienceVersion candidate, CallerIdentity caller,
                                      List<String> painRefs) {
        var saved = versionRepository.save(candidate);
        // No experience without a pain (the owner's rule, 11 December 2026): refused here, before it is announced.
        if (painFirst != null) {
            painFirst.require(experience, saved, painRefs, caller);
        }
        var detail = new HashMap<String, Object>();
        detail.put("code", experience.getCode());
        detail.put("classification", saved.getClassification().name());
        detail.put("domains", saved.getDomainCodes());
        detail.put("capabilities", saved.getCapabilityRefs());
        if (saved.getOrigin() != null) {
            detail.put("origin", saved.getOrigin().name());
            detail.put("originRef", saved.getOriginRef());
            if (saved.getConfidence() != null) {
                // An outside agent's 0.5; EdrakQi's own negotiated composition carries none (ADR-074).
                detail.put("confidence", saved.getConfidence().doubleValue());
            }
        }
        auditService.recordAllowed(caller, ACTION_PROPOSE, AuditService.OBJECT_EXPERIENCE_VERSION,
                saved.getId(), experience.getPublicId(), saved.getVersion(), detail);
        outboxRecorder.record(EventType.EXPERIENCE_PROPOSED, OutboxRecorder.AGGREGATE_EXPERIENCE,
                experience.getId(), experience.getPublicId(), saved.getVersion(),
                Map.of("code", experience.getCode()));
        return saved;
    }

    /**
     * Events address the experience, not the version: the projector reprojects
     * current canonical state, so it needs the stable identity.
     */
    private void recordProjectionEvent(EventType eventType, ExperienceVersion version,
                                       String publicId) {
        outboxRecorder.record(eventType, OutboxRecorder.AGGREGATE_EXPERIENCE,
                version.getExperience().getId(), publicId, version.getVersion(),
                Map.of("state", version.getState().name(),
                        "contentHash", version.getContentHash()));
    }

    private void requireProposeScope(CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            auditService.recordDenied(caller, ACTION_PROPOSE,
                    AuditService.OBJECT_EXPERIENCE_VERSION, null, null, null,
                    Map.of("reason", "missing scope " + CallerIdentity.SCOPE_PROPOSE));
            throw new NotAuthorizedException(
                    "Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE));
        }
    }

    /**
     * Every persona an experience names must be one the enterprise has
     * confirmed (CC-2, section 12).
     *
     * <p>Checked at confirmation rather than at proposal, deliberately.
     * Designing an experience for an audience that is still being defined is
     * ordinary and useful; making it the enterprise's answer while it points at
     * an audience nobody has agreed on is not. It is the same line section 6.2
     * draws everywhere else: propose freely, confirm only what holds together.
     *
     * <p>Section 12 lists actors/personas as required, so a confirmed
     * experience that names nobody is refused too. An experience serving no
     * one cannot be critiqued against Identity First, cannot be found by
     * "what do we offer this audience", and is almost always an omission
     * rather than a design.
     */
    /**
     * Every persona code named in a proposal must be one the enterprise defined.
     *
     * <p>This used to be checked only at confirmation, which meant a human
     * reviewer was the first thing to notice that an agent had invented a
     * persona — days or weeks after the agent could have fixed it, and long
     * after it had designed an experience around someone who does not exist.
     * The FMCG validation did exactly that, against two codes no persona
     * defines, and nothing told it.
     *
     * <p>Now that {@code get_definitions} exists there is a supported way to
     * find them, so naming one that does not exist is a mistake the caller can
     * correct immediately — and the refusal says where to look.
     *
     * <p>Deliberately narrower than the confirmation check, in two ways. It asks
     * only that the codes named exist <em>at all</em>, not that they are
     * confirmed: designing for an audience whose definition is still in flight
     * is ordinary work, and CC-2 was right that only making such a design the
     * enterprise's answer has to wait. And it does not ask whether the
     * experience names <em>enough</em> personas — an unfinished draft is
     * allowed to be unfinished, while an experience serving nobody is not
     * allowed to become the enterprise's answer.
     *
     * <p>What is left is exactly the case an agent can act on: a code that
     * names nothing is a typo, and a typo should not survive until a reviewer
     * meets it.
     */
    private void requireNamedPersonasExist(ProposeExperienceCommand command,
                                           CallerIdentity caller) {
        var unresolved = personaService.unknownCodes(command.personaCodes());
        if (unresolved.isEmpty()) {
            return;
        }
        auditService.recordDenied(caller, ACTION_PROPOSE,
                AuditService.OBJECT_EXPERIENCE_VERSION, null, command.code(), null,
                Map.of("reason", "unresolved personas", "personaCodes", unresolved));
        throw new UnresolvedPersonaException(command.code(), unresolved);
    }

    private void requireResolvablePersonas(ExperienceVersion candidate, CallerIdentity caller) {
        var codes = candidate.getPersonaCodes();
        if (codes.isEmpty()) {
            auditService.recordDenied(caller, ACTION_CONFIRM,
                    AuditService.OBJECT_EXPERIENCE_VERSION, candidate.getId(),
                    candidate.getExperience().getPublicId(), candidate.getVersion(),
                    Map.of("reason", "no personas named"));
            throw new UnresolvedPersonaException(
                    candidate.getExperience().getPublicId(), List.of());
        }
        var unresolved = personaService.unresolvedCodes(codes);
        if (unresolved.isEmpty()) {
            return;
        }
        auditService.recordDenied(caller, ACTION_CONFIRM, AuditService.OBJECT_EXPERIENCE_VERSION,
                candidate.getId(), candidate.getExperience().getPublicId(),
                candidate.getVersion(),
                Map.of("reason", "unresolved personas", "personaCodes", unresolved));
        throw new UnresolvedPersonaException(
                candidate.getExperience().getPublicId(), unresolved);
    }

    private void requireValidationAuthority(CallerIdentity caller, ExperienceVersion version,
                                            String action) {
        if (authorityService.canValidate(caller, version.getDomainCodes())) {
            return;
        }
        auditService.recordDenied(caller, action, AuditService.OBJECT_EXPERIENCE_VERSION,
                version.getId(), version.getExperience().getPublicId(), version.getVersion(),
                Map.of("function", String.valueOf(caller.function()),
                        "actorType", caller.actorType().name(),
                        "domains", version.getDomainCodes()));
        if (caller.isAgent()) {
            throw new NotAuthorizedException(
                    "Agent callers may propose experiences but never confirm them "
                            + "(agent-write-mode is PROPOSE_ONLY).");
        }
        throw new NotAuthorizedException(
                "Function %s holds no validation authority over domains %s."
                        .formatted(caller.function(), version.getDomainCodes()));
    }

    private ExperienceVersion requireVersion(String reference, long version) {
        var experience = require(reference);
        return versionRepository.findByExperienceIdAndVersion(experience.getId(), version)
                .orElseThrow(() -> new ExperienceNotFoundException(reference, version));
    }
}
