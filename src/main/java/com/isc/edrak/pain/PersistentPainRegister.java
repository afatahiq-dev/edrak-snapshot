package com.isc.edrak.pain;

import com.isc.edrak.common.PublicIdSequence;
import com.isc.edrak.domain.DomainGuard;
import com.isc.edrak.experience.Experience;
import com.isc.edrak.experience.ExperienceNotFoundException;
import com.isc.edrak.experience.ExperienceRepository;
import com.isc.edrak.experience.ExperienceVersion;
import com.isc.edrak.experience.ExperienceVersionRepository;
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
import com.isc.edrak.provenance.CitationService;
import com.isc.edrak.security.CallerIdentity;
import org.hibernate.Hibernate;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The Pain register over PostgreSQL (ADR-046 amendment 1). The contract is
 * {@link PainRegister}'s; what this class decides where the contract left a
 * choice:
 *
 * <ul>
 *   <li><strong>Visibility.</strong> A version is visible when the caller is
 *       cleared for its classification and, if it is PROPOSED, may read
 *       proposals ({@link CallerIdentity#mayReadProposals()}). A pain is
 *       visible when the caller is cleared for its <em>current</em> version
 *       (CONFIRMED, else the latest) and at least one version is visible. An
 *       invisible pain throws exactly what a missing one throws. An edge is
 *       visible when its pain is, the caller is cleared for its experience,
 *       and, while PROPOSED, the caller may read proposals.</li>
 *   <li><strong>Area is identity.</strong> A new version keeps its pain's
 *       area: a statement filed in another area is another pain (§3). A
 *       mis-filed pain is archived and proposed again.</li>
 *   <li><strong>Personas.</strong> At proposal every code must name a persona
 *       (a typo is refused, 400, as experiences do); at confirmation every code
 *       must be confirmed (409), which is the contract's "must be confirmed
 *       personas" applied where the act makes the pain institutional.</li>
 *   <li><strong>Archive and merge of a PROPOSED wording.</strong> The lifecycle
 *       has no PROPOSED → ARCHIVED move, so a pending wording of a pain being
 *       archived or merged away is REJECTED with the archive's reason.</li>
 *   <li><strong>Experience areas.</strong> An edge's {@code affectedAreaCodes}
 *       is the pain's area followed by the domains of the experience's
 *       CONFIRMED version, or of its latest version when none is confirmed; an
 *       experience whose latest version is REJECTED or ARCHIVED with nothing
 *       confirmed is not a live end and is refused.</li>
 *   <li><strong>Self-confirmation.</strong> A person who proposed an edge may
 *       confirm it for an area they hold, as with every other governed object
 *       here (knowledge, experience, persona): authority, not authorship, is
 *       the bar. Agents never confirm.</li>
 *   <li><strong>Merging across areas.</strong> A re-pointed edge keeps its
 *       areas and adds the survivor's area if it is new. When the edge was
 *       CONFIRMED, the merger (who holds authority over both areas) is recorded
 *       as that new area's confirmer, so a CONFIRMED edge still has one row per
 *       affected area. When the survivor already holds the same live edge and
 *       it is PROPOSED, a CONFIRMED source edge's confirmations are carried onto
 *       it (for the areas it names) and it is CONFIRMED if that completes it.</li>
 *   <li><strong>Sensitivity only goes up.</strong> A new wording may not be
 *       less sensitive than the confirmed one (declassifying is a decision of
 *       its own, not a rewording), and a pain is never merged into a less
 *       sensitive one, which would carry its words and evidence down.</li>
 *   <li><strong>Origin.</strong> SEED is the seed migrations' alone. An agent
 *       proposes from a conversation, CONVERSATION (the console chat, acting
 *       for a person) or AGENT_CONVERSATION; REVIEW is a person's page.
 *       EXTERNAL_AGENT is the enrichment path's alone.</li>
 *   <li><strong>Merged pains</strong> send a reader to the end of the
 *       merged-into chain, and name it only to a caller who may read it.</li>
 *   <li><strong>Concurrency.</strong> Deciding an edge locks its row; merge
 *       locks both pains' rows in id order; archive, a new wording and
 *       proposing an edge lock the pain's row. Each re-reads under the lock
 *       before checking liveness, so racing deciders serialise and the loser
 *       is refused (409) rather than committing a contradiction.</li>
 * </ul>
 */
@Service
public class PersistentPainRegister implements PainRegister {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(PersistentPainRegister.class);

    private static final EnumSet<PainRelationshipState> LIVE =
            EnumSet.of(PainRelationshipState.PROPOSED, PainRelationshipState.CONFIRMED);
    private static final int LIST_PAGE = 200;

    private final PainRepository painRepository;
    private final PainVersionRepository versionRepository;
    private final PainRelationshipRepository relationshipRepository;
    private final PainRelationshipConfirmationRepository confirmationRepository;
    private final ExperienceRepository experienceRepository;
    private final ExperienceVersionRepository experienceVersionRepository;
    private final ValidationRecordRepository validationRepository;
    private final AuthorityService authorityService;
    private final DomainGuard domainGuard;
    private final PersonaService personaService;
    private final CitationService citations;
    private final AuditService auditService;
    private final OutboxRecorder outboxRecorder;
    private final PublicIdSequence publicIds;
    private final com.isc.edrak.withdrawal.Withdrawals withdrawals;
    private final Clock clock;

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    /** Where a confirmation held back by an unconfirmed persona is announced ({@link PersonaHeld}); null in a hand-built register. */
    private org.springframework.context.ApplicationEventPublisher events;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setEvents(org.springframework.context.ApplicationEventPublisher events) {
        this.events = events;
    }

    public PersistentPainRegister(PainRepository painRepository,
                                  PainVersionRepository versionRepository,
                                  PainRelationshipRepository relationshipRepository,
                                  PainRelationshipConfirmationRepository confirmationRepository,
                                  ExperienceRepository experienceRepository,
                                  ExperienceVersionRepository experienceVersionRepository,
                                  ValidationRecordRepository validationRepository,
                                  AuthorityService authorityService,
                                  DomainGuard domainGuard,
                                  PersonaService personaService,
                                  CitationService citations,
                                  AuditService auditService,
                                  OutboxRecorder outboxRecorder,
                                  PublicIdSequence publicIds,
                                  com.isc.edrak.withdrawal.Withdrawals withdrawals,
                                  Clock clock) {
        this.withdrawals = withdrawals;
        this.painRepository = painRepository;
        this.versionRepository = versionRepository;
        this.relationshipRepository = relationshipRepository;
        this.confirmationRepository = confirmationRepository;
        this.experienceRepository = experienceRepository;
        this.experienceVersionRepository = experienceVersionRepository;
        this.validationRepository = validationRepository;
        this.authorityService = authorityService;
        this.domainGuard = domainGuard;
        this.personaService = personaService;
        this.citations = citations;
        this.auditService = auditService;
        this.outboxRecorder = outboxRecorder;
        this.publicIds = publicIds;
        this.clock = clock;
    }

    // =========================================================================
    // pains: writes
    // =========================================================================

    @Override
    @Transactional
    public PainVersion propose(ProposePainCommand command, CallerIdentity caller) {
        requireProposeScope(caller, ACTION_PROPOSED, OBJECT_PAIN_VERSION, null);
        requireOrigin(command.origin(), caller, ACTION_PROPOSED, OBJECT_PAIN_VERSION, null);
        requireWellFiled(command, caller, null);
        var now = clock.instant();
        var pain = painRepository.save(new Pain(publicIds.nextPainPublicId(), caller.subject(), now));
        return persistProposal(pain, 1L, null, command, caller, now);
    }

    @Override
    @Transactional
    public PainVersion proposeExternalSuggestion(ProposePainCommand command,
                                                 com.isc.edrak.common.ExternalSuggestion suggestion,
                                                 CallerIdentity caller) {
        requireProposeScope(caller, ACTION_PROPOSED, OBJECT_PAIN_VERSION, null);
        if (command.origin() != PainOrigin.EXTERNAL_AGENT
                || !suggestion.enrichmentRef().equals(command.originRef())) {
            throw new IllegalArgumentException(
                    "An external suggestion is proposed with origin EXTERNAL_AGENT and its own ENR- reference.");
        }
        requireWellFiled(command, caller, null);
        var now = clock.instant();
        var pain = painRepository.save(new Pain(publicIds.nextPainPublicId(), caller.subject(), now));
        return persistProposal(pain, 1L, null, command, suggestion, caller, now);
    }

    @Override
    @Transactional
    public PainVersion proposeNewVersion(String painRef, ProposePainCommand command, CallerIdentity caller) {
        return newVersion(painRef, command, null, caller);
    }

    @Override
    @Transactional
    public PainVersion proposeSuperseding(String painRef, ProposePainCommand command,
                                          com.isc.edrak.withdrawal.Supersedes supersedes, CallerIdentity caller) {
        if (supersedes == null) {
            throw new IllegalArgumentException("A supersession names the version it supersedes.");
        }
        return newVersion(painRef, command, supersedes, caller);
    }

    private PainVersion newVersion(String painRef, ProposePainCommand command,
                                   com.isc.edrak.withdrawal.Supersedes supersedes, CallerIdentity caller) {
        requireProposeScope(caller, ACTION_PROPOSED, OBJECT_PAIN_VERSION, painRef);
        requireOrigin(command.origin(), caller, ACTION_PROPOSED, OBJECT_PAIN_VERSION, painRef);
        var pain = lock(requireVisiblePain(painRef, caller));
        requireLive(pain, caller);
        var all = versionRepository.findByPainIdOrderByVersionDesc(pain.getId());
        PainVersion replaced = null;
        if (supersedes != null) {
            var named = supersedes.requireFor(pain.getPublicId());
            replaced = all.stream().filter(v -> v.getVersion() == named).findFirst()
                    .orElseThrow(() -> com.isc.edrak.withdrawal.Supersedes.notPending(pain.getPublicId(), named,
                            pain.getPublicId() + " has no version " + named));
        } else if (all.stream().anyMatch(v -> v.getState() == LifecycleState.PROPOSED)) {
            throw new IllegalStateException(
                    ("%s already has a wording awaiting a decision; one pending wording per pain. When the person "
                            + "corrected it, propose the correction with supersedes {version, sourceQuotes}.")
                            .formatted(pain.getPublicId()));
        }
        var area = current(all).getAreaCode();
        if (!area.equals(command.areaCode())) {
            throw new IllegalArgumentException(
                    ("A new wording keeps its pain's area (%s): the area is half of what makes it this pain. "
                            + "A pain in %s is a different pain; propose it as one.")
                            .formatted(area, command.areaCode()));
        }
        var confirmed = all.stream().filter(v -> v.getState() == LifecycleState.CONFIRMED).findFirst();
        if (confirmed.isPresent()
                && !command.classification().isAtLeastAsSensitiveAs(confirmed.get().getClassification())) {
            throw new IllegalStateException(
                    ("%s is confirmed as %s; a new wording cannot be %s. A pain is not declassified by "
                            + "rewording it: declassifying is a decision of its own.")
                            .formatted(pain.getPublicId(), confirmed.get().getClassification(),
                                    command.classification()));
        }
        requireWellFiled(command, caller, pain.getPublicId());
        var incumbent = confirmed.map(PainVersion::getVersion).orElse(null);
        var next = versionRepository.highestVersion(pain.getId()) + 1;
        if (replaced != null) {
            // Checked after every rule of the new wording, so a refused correction leaves the pending one as it was.
            var word = withdrawals.require(proposal(pain, replaced), new com.isc.edrak.withdrawal.Withdrawals.Request(
                    command.originRef(), com.isc.edrak.withdrawal.Supersedes.reason(next),
                    supersedes.sourceQuotes()), caller);
            withdrawVersion(pain, replaced, word, next, caller);
            incumbent = replaced.getVersion();
        }
        // The owner's rule: an outside agent's label and 0.5 stay until people's evidence raises them, so a
        // rewording of a live EXTERNAL_AGENT wording inherits both, whoever writes it and from wherever.
        var inherited = all.stream()
                .filter(v -> v.getState() == LifecycleState.CONFIRMED || v.getState() == LifecycleState.PROPOSED)
                .max(java.util.Comparator.comparingLong(PainVersion::getVersion))
                .filter(v -> v.getOrigin() == PainOrigin.EXTERNAL_AGENT && v.getOriginRef() != null)
                .map(v -> new com.isc.edrak.common.ExternalSuggestion(v.getOriginRef()))
                .orElse(null);
        return persistProposal(pain, next, incumbent, command, inherited, caller, clock.instant());
    }

    /** A person never decides their own proposal (1 November 2026); absent only where no context wires it. */
    private com.isc.edrak.governance.OwnProposals ownProposals;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setOwnProposals(com.isc.edrak.governance.OwnProposals ownProposals) {
        this.ownProposals = ownProposals;
    }

    /** Who holds domain authority in an area (ADR-103 amendment 2, Q1/Q2); absent where no context wires it. */
    private DomainAuthority domainAuthority;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setDomainAuthority(DomainAuthority domainAuthority) {
        this.domainAuthority = domainAuthority;
    }

    /**
     * On what authority {@code caller} decides {@code subject} (confirm or reject): a domain expert, a person or an
     * agent named with {@link DomainAuthority#VALIDATE_PAIN} in every area (ruling Q1/Q2), else a person's area grant
     * as before. Refused as {@link #requireDecider} refuses when neither holds.
     */
    private Map<String, Object> requireValidator(CallerIdentity caller, String action, PainVersion subject,
                                                 List<String> areas) {
        var named = domainAuthority == null ? java.util.Optional.<DomainAuthority.Authorization>empty()
                : domainAuthority.authorizes(caller, areas, DomainAuthority.VALIDATE_PAIN);
        if (named.isPresent()) {
            // A domain actor validates independently of what it validates, whatever the own-proposal switch says:
            // never the version it proposed, its own agent filed, or that records its testimony (goal §5.6).
            if (caller.subject() != null && (caller.subject().equals(subject.getProposedBy()) || (ownProposals != null
                    && ownProposals.isOwn(caller, OBJECT_PAIN_VERSION, subject.getId(), subject.getProposedBy())))) {
                auditService.recordDenied(caller, action, OBJECT_PAIN_VERSION, subject.getId(),
                        subject.getPain().getPublicId(), subject.getVersion(),
                        Map.of("code", "DOMAIN_VALIDATION_NOT_INDEPENDENT", "areas", areas));
                throw new com.isc.edrak.governance.RefusedException("DOMAIN_VALIDATION_NOT_INDEPENDENT", 403,
                        subject.getPain().getPublicId() + " version " + subject.getVersion() + " is your own: you "
                                + "proposed it, your own agent filed it, or it records your testimony.",
                        "Another domain expert, or a person with authority over " + areas + ", validates it.");
            }
            var held = new java.util.LinkedHashMap<String, Object>();
            held.put("basis", caller.isAgent() ? ConfirmationBasis.DOMAIN_EXPERT_AGENT : ConfirmationBasis.DOMAIN_EXPERT);
            held.putAll(named.get().provenance());
            return held;
        }
        requireDecider(caller, action, subject, areas);
        return Map.of("basis", ConfirmationBasis.PERSON_AREA_AUTHORITY);
    }

    private void refuseOwn(CallerIdentity caller, String action, PainVersion candidate) {
        if (ownProposals != null) {
            ownProposals.refuseOwn(caller, action, OBJECT_PAIN_VERSION, candidate.getId(),
                    candidate.getPain().getPublicId(), candidate.getVersion(), candidate.getProposedBy(),
                    java.util.Collections.singletonList(candidate.getAreaCode()));
        }
    }

    @Override
    @Transactional
    public PainVersion confirm(String painRef, long version, String reason, CallerIdentity caller) {
        var candidate = requireVisibleVersion(painRef, version, caller);
        var authority = requireValidator(caller, ACTION_CONFIRMED, candidate, List.of(candidate.getAreaCode()));
        refuseOwn(caller, ACTION_CONFIRMED, candidate);
        // ADR-103 amendment 2, P1: every confirmation says on what authority it stands (and, for a domain expert,
        // which naming).
        return confirmed(candidate, reason, caller, authority);
    }

    /**
     * The owner's ruling of 9 November 2026 (ADR-103 amendment 1): a pain Labeeb or Nawaar brought from a
     * conversation, which Helix weighed real and core, is confirmed on that weighing — no person of ISC confirms it.
     * EdrakQi records the confirmation in its own name ({@link #HELIX_CONFIRMER}, function {@link #HELIX_BASIS}),
     * citing the weighing, so it stays distinct from a person's and a person may still confirm, reject or contest the
     * pain as before. Only the newest version, still PROPOSED, of a live pain brought from an agent conversation;
     * everything else a confirmation checks (named personas confirmed) holds as for a person.
     *
     * @param enrichmentRef the weighing's {@code ENR-}
     * @param suggestionRef the weight's {@code SUG-} row, when known
     * @return the version confirmed; empty when it is not one Helix's weighing confirms (said in the log)
     */
    @Override
    @Transactional
    public Optional<PainVersion> confirmOnHelixWeight(String painRef, long version, String enrichmentRef,
                                                      String suggestionRef) {
        var pain = painRepository.findByPublicId(painRef).orElse(null);
        var candidate = pain == null ? null
                : versionRepository.findByPainIdAndVersion(pain.getId(), version).orElse(null);
        String skip = null;
        if (candidate == null) {
            skip = "no such version";
        } else if (pain.isMerged() || pain.isArchived()) {
            skip = "the pain is " + (pain.isMerged() ? "merged" : "archived");
        } else if (candidate.getState() != LifecycleState.PROPOSED) {
            skip = "the version is " + candidate.getState();
        } else if (candidate.getOrigin() != PainOrigin.AGENT_CONVERSATION
                && candidate.getOrigin() != PainOrigin.AGENT_REPORT) {
            skip = "it was not brought by an agent (" + candidate.getOrigin() + ")";
        } else if (versionRepository.findByPainIdOrderByVersionDesc(pain.getId()).stream()
                .anyMatch(v -> v.getVersion() > version)) {
            skip = "a newer version stands";
        }
        if (skip != null) {
            log.debug("{} v{}: Helix's weighing {} confirms nothing: {}.", painRef, version, enrichmentRef, skip);
            return Optional.empty();
        }
        var notTheirs = notThePersonsWords(candidate);
        if (notTheirs.isPresent()) {
            var held = new LinkedHashMap<String, Object>();
            held.put("reason", "QUOTE_NOT_THE_PERSONS");
            held.put("detail", notTheirs.get());
            held.put("basis", HELIX_BASIS);
            held.put("enrichmentRef", String.valueOf(enrichmentRef));
            auditService.recordDenied(CallerIdentity.system(HELIX_CONFIRMER), ACTION_CONFIRMED, OBJECT_PAIN_VERSION,
                    candidate.getId(), pain.getPublicId(), version, held);
            return Optional.empty();
        }
        var unconfirmed = personaService.unresolvedCodes(candidate.getPersonaCodes());
        if (!unconfirmed.isEmpty()) {
            var system = CallerIdentity.system(HELIX_CONFIRMER);
            var held = new LinkedHashMap<String, Object>();
            held.put("reason", "unconfirmed personas");
            held.put("personaCodes", unconfirmed);
            held.put("basis", HELIX_BASIS);
            held.put("enrichmentRef", String.valueOf(enrichmentRef));
            auditService.recordDenied(system, ACTION_CONFIRMED, OBJECT_PAIN_VERSION, candidate.getId(),
                    pain.getPublicId(), version, held);
            if (events != null) {
                // The owner, 9 November 2026: Helix suggests each persona held back, heard after this commits.
                for (var code : unconfirmed) {
                    events.publishEvent(new PersonaHeld(code, pain.getPublicId(), version, candidate.getAreaCode()));
                }
            }
            return Optional.empty();
        }
        var extra = new LinkedHashMap<String, Object>();
        extra.put("basis", HELIX_BASIS);
        extra.put("enrichmentRef", String.valueOf(enrichmentRef));
        if (suggestionRef != null) {
            extra.put("suggestionRef", suggestionRef);
        }
        extra.put("ownerRuling", OWNER_RULING);
        return Optional.of(confirmed(candidate, "Helix weighed it real and core (" + enrichmentRef
                + (suggestionRef == null ? "" : ", " + suggestionRef) + "): confirmed on that weighing under the "
                + "owner's ruling of 9 November 2026 (ADR-103 amendment 1): delegated confirmation on Helix's "
                + "weighing, not a person's.",
                CallerIdentity.system(HELIX_CONFIRMER), extra));
    }

    private com.isc.edrak.session.SpokenWords spokenWords;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSpokenWords(com.isc.edrak.session.SpokenWords spokenWords) {
        this.spokenWords = spokenWords;
    }

    /**
     * C-08 at the confirmation: a pain an agent brought from its conversation with a person is that person's
     * testimony only if its statement is found, word for word, in a person's turn of that conversation. The intake
     * checked it when it was brought; this holds it whichever way it came in. It applies when the conversation named is
     * the proposer's own (its agent brought the words); an agent's own report (AGENT_REPORT) claims no one's words,
     * and a person's own proposal is theirs.
     */
    private Optional<String> notThePersonsWords(PainVersion candidate) {
        if (spokenWords == null || candidate.getOrigin() != PainOrigin.AGENT_CONVERSATION) {
            return Optional.empty();
        }
        return spokenWords.notSpokenIn(candidate.getOriginRef(), candidate.getProposedBy(), candidate.getStatement());
    }

    /** The subject a confirmation on Helix's weighing is recorded under: EdrakQi, acting on the owner's ruling. */
    public static final String HELIX_CONFIRMER = "edrakqi";
    /** The function such a confirmation (and core ruling) is recorded with: its basis, never a person's function. */
    public static final String HELIX_BASIS = "HELIX_WEIGHT";
    /** The ruling such a confirmation cites. */
    public static final String OWNER_RULING = "owner, 9 November 2026: a pain Labeeb or Nawaar brought and Helix "
            + "weighed real and core is confirmed; no person of ISC confirms it";

    /** PROPOSED → CONFIRMED, the incumbent superseded; the checks of who may are the caller's. */
    private PainVersion confirmed(PainVersion candidate, String reason, CallerIdentity caller,
                                  Map<String, Object> extra) {
        var pain = candidate.getPain();
        var version = candidate.getVersion();
        requireLive(pain, caller);
        if (candidate.getState() != LifecycleState.PROPOSED) {
            throw new IllegalStateException("%s version %d is %s, not PROPOSED."
                    .formatted(pain.getPublicId(), version, candidate.getState()));
        }
        var unconfirmed = personaService.unresolvedCodes(candidate.getPersonaCodes());
        if (!unconfirmed.isEmpty()) {
            auditService.recordDenied(caller, ACTION_CONFIRMED, OBJECT_PAIN_VERSION, candidate.getId(),
                    pain.getPublicId(), version, Map.of("reason", "unconfirmed personas",
                            "personaCodes", unconfirmed));
            throw new IllegalStateException(
                    "%s version %d names personas with no confirmed definition: %s. Confirm them first."
                            .formatted(pain.getPublicId(), version, unconfirmed));
        }
        var notTheirs = notThePersonsWords(candidate);
        if (notTheirs.isPresent()) {
            auditService.recordDenied(caller, ACTION_CONFIRMED, OBJECT_PAIN_VERSION, candidate.getId(),
                    pain.getPublicId(), version, Map.of("reason", "QUOTE_NOT_THE_PERSONS", "detail", notTheirs.get()));
            throw new com.isc.edrak.governance.RefusedException("QUOTE_NOT_THE_PERSONS", 422, pain.getPublicId()
                    + " v" + version + " was brought by an agent as a person's words, and they are not found word for "
                    + "word in what the person said: " + notTheirs.get(),
                    "Reject it, or have the agent bring the pain again in the person's own words.");
        }
        var now = clock.instant();
        var domain = ConfirmationBasis.byDomainExpert(String.valueOf(extra.get("basis")));
        var level = HELIX_BASIS.equals(extra.get("basis")) || domain ? null : authorityService.authorityLevelOf(caller);
        // A domain expert's validation is recorded as theirs, never as the function's grant (ruling Q1).
        var function = HELIX_BASIS.equals(extra.get("basis")) ? HELIX_BASIS
                : domain ? String.valueOf(extra.get("basis")) : caller.function();
        var detail = new HashMap<String, Object>(extra);
        detail.put("reason", String.valueOf(reason));
        detail.put("areaCode", candidate.getAreaCode());

        var incumbent = versionRepository.findByPainIdAndState(pain.getId(), LifecycleState.CONFIRMED);
        incumbent.ifPresent(previous -> {
            previous.transitionTo(LifecycleState.SUPERSEDED);
            // ux_pain_confirmed is not deferrable: the incumbent stands down first.
            versionRepository.saveAndFlush(previous);
            validationRepository.save(new ValidationRecord(previous.getId(), OBJECT_PAIN_VERSION,
                    ValidationDecision.SUPERSEDE, "Superseded by version %d.".formatted(version),
                    caller.subject(), function, level, now, CorrelationId.current()));
            auditService.recordAllowed(caller, ACTION_SUPERSEDED, OBJECT_PAIN_VERSION, previous.getId(),
                    pain.getPublicId(), previous.getVersion(), Map.of("supersededBy", version));
            event(EventType.PAIN_SUPERSEDED, previous);
            detail.put("supersededVersion", previous.getVersion());
        });

        candidate.transitionTo(LifecycleState.CONFIRMED);
        candidate.recordValidation(caller.subject(), now);
        // Flushed: who confirmed it, on what authority, is read back by SQL in the same transaction (ADR-103
        // amendment 2: the pain's read, the gate, the feedback to Helix).
        validationRepository.saveAndFlush(new ValidationRecord(candidate.getId(), OBJECT_PAIN_VERSION,
                ValidationDecision.APPROVE, reason, caller.subject(), function, level, now,
                CorrelationId.current()));
        auditService.recordAllowed(caller, ACTION_CONFIRMED, OBJECT_PAIN_VERSION, candidate.getId(),
                pain.getPublicId(), version, detail);
        event(EventType.PAIN_CONFIRMED, candidate);
        return initialized(candidate);
    }

    @Override
    @Transactional
    public PainVersion reject(String painRef, long version, String reason, CallerIdentity caller) {
        requireReason(reason, "Rejecting a pain");
        var candidate = requireVisibleVersion(painRef, version, caller);
        var authority = requireValidator(caller, ACTION_REJECTED, candidate, List.of(candidate.getAreaCode()));
        refuseOwn(caller, ACTION_REJECTED, candidate);
        if (candidate.getState() != LifecycleState.PROPOSED) {
            throw new IllegalStateException("%s version %d is %s, not PROPOSED."
                    .formatted(candidate.getPain().getPublicId(), version, candidate.getState()));
        }
        var detail = new HashMap<String, Object>(authority);
        detail.put("reason", reason);
        rejectVersion(candidate, reason, caller, clock.instant(), detail);
        return initialized(candidate);
    }

    @Override
    @Transactional
    public Optional<PainVersion> withdrawAsSuggestion(String painRef, long version, String suggestionRef,
                                                      CallerIdentity caller) {
        if (caller.actorType() != com.isc.edrak.security.ActorType.SYSTEM) {
            auditService.recordDenied(caller, ACTION_REJECTED, OBJECT_PAIN_VERSION, null, painRef, version,
                    Map.of("reason", "only the system withdraws a proposal moved to Helix suggestions"));
            throw new NotAuthorizedException("Only the system withdraws a proposal moved to Helix suggestions.");
        }
        if (suggestionRef == null || !suggestionRef.matches("^SUG-\\d{8}$")) {
            throw new IllegalArgumentException("A withdrawal names the SUG- it moved to, not " + suggestionRef + ".");
        }
        // Locked, so a person deciding the same wording at this moment is serialised with the move.
        var pain = lock(painRepository.findByPublicId(painRef).orElseThrow(() -> new PainNotFoundException(painRef)));
        var candidate = versionRepository.findByPainIdAndVersion(pain.getId(), version)
                .orElseThrow(() -> new PainNotFoundException(painRef, version));
        if (candidate.getState() != LifecycleState.PROPOSED) {
            return Optional.empty();
        }
        if (candidate.getOrigin() != PainOrigin.EXTERNAL_AGENT) {
            throw new IllegalStateException("%s version %d is a person's words (%s), not an outside agent's; it is "
                    .formatted(painRef, version, candidate.getOrigin()) + "never moved to Helix suggestions.");
        }
        var reason = com.isc.edrak.suggestion.SuggestionMove.reason(suggestionRef);
        rejectVersion(candidate, reason, caller, clock.instant(),
                Map.of("reason", reason, "movedTo", suggestionRef));
        return Optional.of(initialized(candidate));
    }

    @Override
    @Transactional
    public com.isc.edrak.withdrawal.Withdrawals.Withdrawn withdraw(String painRef, long version,
                                                                    com.isc.edrak.withdrawal.Withdrawals.Request request,
                                                                    CallerIdentity caller) {
        var candidate = requireVisibleVersion(painRef, version, caller);
        var pain = lock(candidate.getPain());
        var word = withdrawals.require(proposal(pain, candidate), request, caller);
        return withdrawVersion(pain, candidate, word, null, caller);
    }

    /** The withdrawal itself, for {@link #withdraw} and a supersession alike. */
    private com.isc.edrak.withdrawal.Withdrawals.Withdrawn withdrawVersion(
            Pain pain, PainVersion candidate, com.isc.edrak.withdrawal.Withdrawals.PersonsWord word,
            Long supersededBy, CallerIdentity caller) {
        var now = clock.instant();
        candidate.transitionTo(LifecycleState.WITHDRAWN);
        // ux_pain_proposed is not deferrable: the withdrawn wording stands down before its correction.
        versionRepository.saveAndFlush(candidate);
        validationRepository.save(new ValidationRecord(candidate.getId(), OBJECT_PAIN_VERSION,
                ValidationDecision.WITHDRAW, word.reason(), caller.subject(), caller.function(),
                authorityService.authorityLevelOf(caller), now, CorrelationId.current()));
        var withdrawal = withdrawals.record(proposal(pain, candidate), word, supersededBy);
        auditService.recordAllowed(caller, ACTION_WITHDRAWN, OBJECT_PAIN_VERSION, candidate.getId(),
                pain.getPublicId(), candidate.getVersion(), word.detail(supersededBy, false));
        event(EventType.PAIN_WITHDRAWN, candidate);
        return new com.isc.edrak.withdrawal.Withdrawals.Withdrawn(pain.getPublicId(), candidate.getVersion(),
                candidate.getState().name(), false, withdrawal);
    }

    private com.isc.edrak.withdrawal.Withdrawals.Proposal proposal(Pain pain, PainVersion v) {
        return new com.isc.edrak.withdrawal.Withdrawals.Proposal(com.isc.edrak.withdrawal.ProposalKind.PAIN,
                pain.getPublicId(), v.getVersion(), pain.getId(), v.getState(), v.getProposedBy(), v.getProposedAt(),
                v.getOriginRef(), v.getStatement(), List.of(v.getAreaCode()), v.getClassification());
    }

    @Override
    @Transactional
    public PainVersion archive(String painRef, String reason, CallerIdentity caller) {
        requireReason(reason, "Archiving a pain");
        var pain = lock(requireVisiblePain(painRef, caller));
        var all = versionRepository.findByPainIdOrderByVersionDesc(pain.getId());
        var current = current(all);
        requireDecider(caller, ACTION_ARCHIVED, current, List.of(current.getAreaCode()));
        requireLive(pain, caller);
        var now = clock.instant();
        var result = retireVersions(pain, all, "Archived: " + reason, caller, now);
        pain.recordArchive(caller.subject(), now, reason);
        var archivedEdges = new ArrayList<String>();
        for (var edge : relationshipRepository.findByPain(pain.getId())) {
            if (edge.getState().isLive()) {
                archiveEdge(edge, "The pain %s was archived: %s".formatted(pain.getPublicId(), reason), caller, now);
                archivedEdges.add(edge.getPublicId());
            }
        }
        auditService.recordAllowed(caller, ACTION_ARCHIVED, OBJECT_PAIN_VERSION, result.getId(),
                pain.getPublicId(), result.getVersion(),
                Map.of("reason", reason, "archivedRelationships", archivedEdges));
        outboxRecorder.record(EventType.PAIN_ARCHIVED, OutboxRecorder.AGGREGATE_PAIN, pain.getId(),
                pain.getPublicId(), result.getVersion(), Map.of("state", result.getState().name()));
        return initialized(result);
    }

    @Override
    @Transactional
    public PainMerge merge(String fromRef, String intoRef, String reason, CallerIdentity caller) {
        requireReason(reason, "Merging two pains");
        if (intoRef == null || intoRef.isBlank()) {
            throw new IllegalArgumentException("A merge needs the pain that survives.");
        }
        var from = requireVisiblePain(fromRef, caller);
        var into = requireVisiblePain(intoRef, caller);
        // Both rows locked, in id order so A->B racing B->A cannot deadlock, and
        // re-read under the lock before any liveness check: the loser of the
        // race sees the winner's merge and is refused.
        if (from.getId().compareTo(into.getId()) <= 0) {
            lock(from);
            lock(into);
        } else {
            lock(into);
            lock(from);
        }
        var fromVersions = versionRepository.findByPainIdOrderByVersionDesc(from.getId());
        var intoVersions = versionRepository.findByPainIdOrderByVersionDesc(into.getId());
        var fromCurrent = current(fromVersions);
        var intoCurrent = current(intoVersions);
        var areas = new ArrayList<>(new LinkedHashSet<>(
                List.of(fromCurrent.getAreaCode(), intoCurrent.getAreaCode())));
        requireDecider(caller, ACTION_MERGED, fromCurrent, areas);
        if (from.getId().equals(into.getId())) {
            throw new IllegalArgumentException("A pain cannot be merged into itself.");
        }
        if (from.isMerged() || from.isArchived()) {
            throw new IllegalStateException("%s is already %s; only a live pain can be merged."
                    .formatted(from.getPublicId(), from.isMerged() ? "merged" : "archived"));
        }
        if (into.isMerged() || into.isArchived()) {
            throw new IllegalStateException("%s is %s; a pain can only be merged into a live pain."
                    .formatted(into.getPublicId(), into.isMerged() ? "merged" : "archived"));
        }
        if (!intoCurrent.getClassification().isAtLeastAsSensitiveAs(fromCurrent.getClassification())) {
            throw new IllegalStateException(
                    ("%s is %s and %s is %s: merging would carry the more sensitive pain's words and evidence "
                            + "onto a pain readers of lower clearance can see. Merge into a pain at least as "
                            + "sensitive, or the other way round.")
                            .formatted(from.getPublicId(), fromCurrent.getClassification(), into.getPublicId(),
                                    intoCurrent.getClassification()));
        }
        var now = clock.instant();
        // Not naming the survivor: a reader of the merged pain may not be cleared
        // for it. mergedInto says where, to those who may know.
        var why = "Merged into another pain: " + reason;
        var result = retireVersions(from, fromVersions, why, caller, now);
        from.recordArchive(caller.subject(), now, why);
        from.recordMerge(into, caller.subject(), now, reason);

        var repointed = new ArrayList<PainMerge.Repointed>();
        var archivedOnly = new ArrayList<String>();
        for (var edge : relationshipRepository.findByPain(from.getId())) {
            if (!edge.getState().isLive()) {
                continue;
            }
            var wasConfirmed = edge.getState() == PainRelationshipState.CONFIRMED;
            var existing = relationshipRepository.findInStates(
                    edge.getRelationType(), into.getId(), edge.getExperience().getId(), LIVE);
            var carried = wasConfirmed
                    ? confirmationRepository.findByRelationshipIdOrderByConfirmedAtAsc(edge.getId())
                    : List.<PainRelationshipConfirmation>of();
            archiveEdge(edge, why, caller, now);
            relationshipRepository.saveAndFlush(edge);
            if (existing.isPresent()) {
                archivedOnly.add(edge.getPublicId());
                carryConfirmations(carried, existing.get(), now);
                continue;
            }
            var replacement = repoint(edge, into, intoCurrent.getAreaCode(), wasConfirmed, caller, now);
            repointed.add(new PainMerge.Repointed(edge.getPublicId(), replacement.getPublicId()));
        }

        var detail = new LinkedHashMap<String, Object>();
        detail.put("reason", reason);
        detail.put("into", into.getPublicId());
        detail.put("areas", areas);
        detail.put("repointed", repointed.stream()
                .map(r -> Map.of("from", r.from(), "to", r.to())).toList());
        detail.put("archivedOnly", archivedOnly);
        auditService.recordAllowed(caller, ACTION_MERGED, OBJECT_PAIN_VERSION, result.getId(),
                from.getPublicId(), result.getVersion(), detail);
        outboxRecorder.record(EventType.PAIN_MERGED, OutboxRecorder.AGGREGATE_PAIN, from.getId(),
                from.getPublicId(), result.getVersion(),
                Map.of("into", into.getPublicId(), "repointed", repointed.size(),
                        "archivedOnly", archivedOnly.size()));
        return new PainMerge(from.getPublicId(), into.getPublicId(), repointed, archivedOnly);
    }

    // =========================================================================
    // pains: reads
    // =========================================================================

    @Override
    @Transactional(readOnly = true)
    public PainVersion require(String painRef, CallerIdentity caller) {
        return find(painRef, caller).orElseThrow(() -> new PainNotFoundException(painRef));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<PainVersion> find(String painRef, CallerIdentity caller) {
        var pain = visiblePain(painRef, caller);
        if (pain.isEmpty()) {
            return Optional.empty();
        }
        var visible = visibleVersions(pain.get(), caller);
        var chosen = visible.stream().filter(v -> v.getState() == LifecycleState.CONFIRMED).findFirst()
                .orElse(visible.getFirst());
        auditService.recordRead(caller, ACTION_READ, OBJECT_PAIN_VERSION, chosen.getId(),
                pain.get().getPublicId(), chosen.getVersion(), Map.of("state", chosen.getState().name()));
        return Optional.of(initialized(chosen));
    }

    @Override
    @Transactional(readOnly = true)
    public List<PainVersion> versions(String painRef, CallerIdentity caller) {
        var pain = requireVisiblePain(painRef, caller);
        var visible = visibleVersions(pain, caller);
        auditService.recordRead(caller, ACTION_READ, OBJECT_PAIN_VERSION, null, pain.getPublicId(), null,
                Map.of("versions", visible.size()));
        visible.forEach(this::initialized);
        return visible;
    }

    /**
     * Ordered as the contract and {@link PainVersionRepository} say: by area,
     * then statement (lexical, never by similarity: ruling M(c)).
     */
    @Override
    @Transactional(readOnly = true)
    public List<PainVersion> listConfirmed(Collection<String> areaCodes, int limit, CallerIdentity caller) {
        var max = Math.max(1, Math.min(limit, 200));
        var areas = areaCodes == null ? List.<String>of() : areaCodes.stream()
                .filter(a -> a != null && !a.isBlank())
                .map(a -> a.strip().toLowerCase(Locale.ROOT)).distinct().toList();
        var out = new ArrayList<PainVersion>();
        for (var page = 0; out.size() < max; page++) {
            var request = PageRequest.of(page, LIST_PAGE);
            var batch = areas.isEmpty()
                    ? versionRepository.findAllConfirmed(request)
                    : versionRepository.findConfirmedInAreas(areas, request);
            for (var v : batch) {
                if (out.size() < max && caller.mayRead(v.getClassification())) {
                    out.add(initialized(v));
                }
            }
            if (batch.size() < LIST_PAGE) {
                break;
            }
        }
        auditService.recordRead(caller, ACTION_LIST_READ, OBJECT_PAIN_VERSION, null, null, null,
                Map.of("state", "CONFIRMED", "areas", areas, "returned", out.size()));
        return out;
    }

    /**
     * Two passes of the same paging as {@link #listConfirmed}: CONFIRMED, then
     * PROPOSED wordings of pains that have no CONFIRMED one (a pending
     * rewording of a confirmed pain is not a second entry). A PROPOSED wording
     * of a merged or archived pain does not outlive it: retiring a pain
     * rejects it.
     */
    @Override
    @Transactional(readOnly = true)
    public List<PainVersion> listOnRecord(Collection<String> areaCodes, int limit, CallerIdentity caller) {
        var max = Math.max(1, Math.min(limit, 200));
        var areas = areaCodes == null ? List.<String>of() : areaCodes.stream()
                .filter(a -> a != null && !a.isBlank())
                .map(a -> a.strip().toLowerCase(Locale.ROOT)).distinct().toList();
        var out = new ArrayList<PainVersion>();
        var seen = new java.util.HashSet<UUID>();
        for (var state : List.of(LifecycleState.CONFIRMED, LifecycleState.PROPOSED)) {
            if (state == LifecycleState.PROPOSED && !caller.mayReadProposals()) {
                break;
            }
            for (var page = 0; out.size() < max; page++) {
                var request = PageRequest.of(page, LIST_PAGE);
                var batch = state == LifecycleState.CONFIRMED
                        ? (areas.isEmpty() ? versionRepository.findAllConfirmed(request)
                                : versionRepository.findConfirmedInAreas(areas, request))
                        : (areas.isEmpty() ? versionRepository.findAllProposedByArea(request)
                                : versionRepository.findProposedInAreas(areas, request));
                for (var v : batch) {
                    if (out.size() >= max || !caller.mayRead(v.getClassification())
                            || v.getPain().isMerged() || v.getPain().isArchived()
                            || seen.contains(v.getPain().getId())) {
                        continue;
                    }
                    if (state == LifecycleState.PROPOSED && versionRepository.findByPainIdAndState(
                            v.getPain().getId(), LifecycleState.CONFIRMED).isPresent()) {
                        continue;
                    }
                    seen.add(v.getPain().getId());
                    out.add(initialized(v));
                }
                if (batch.size() < LIST_PAGE) {
                    break;
                }
            }
        }
        auditService.recordRead(caller, ACTION_LIST_READ, OBJECT_PAIN_VERSION, null, null, null,
                Map.of("state", "ON_RECORD", "areas", areas, "returned", out.size()));
        return out;
    }

    @Override
    @Transactional
    public PainVersion observe(String painRef, PainEvidence evidence, PainOrigin origin, String originRef,
                               CallerIdentity caller) {
        return observed(ACTION_OBSERVED, painRef, evidence, origin, originRef, Map.of(), caller);
    }

    @Override
    @Transactional
    public PainVersion corroborate(String painRef, PainEvidence evidence, String originRef, String offer,
                                   CallerIdentity caller) {
        return observed(ACTION_CORROBORATED, painRef, evidence, PainOrigin.AGENT_CONVERSATION, originRef,
                offer == null ? Map.of() : Map.of("offer", offer), caller);
    }

    /** A person's words cited on a pain already on the record, audited as {@code action}. */
    private PainVersion observed(String action, String painRef, PainEvidence evidence, PainOrigin origin,
                                 String originRef, Map<String, Object> more, CallerIdentity caller) {
        requireProposeScope(caller, action, OBJECT_PAIN_VERSION, painRef);
        if (origin == null || (origin.requiresReference() && (originRef == null || originRef.isBlank()))) {
            throw new IllegalArgumentException("An observation names the conversation the words were said in.");
        }
        requireOrigin(origin, caller, action, OBJECT_PAIN_VERSION, painRef);
        if (evidence == null || evidence.isEmpty()) {
            throw new IllegalArgumentException(
                    "An observation of a pain is the person's words; with none there is nothing to record.");
        }
        // Locked, so an archive or merge cannot commit between the liveness check and the citation.
        var pain = lock(requireVisiblePain(painRef, caller));
        requireLive(pain, caller);
        var visible = visibleVersions(pain, caller);
        var chosen = visible.stream().filter(v -> v.getState() == LifecycleState.CONFIRMED).findFirst()
                .orElse(visible.getFirst());
        citations.cite(OBJECT_PAIN_VERSION, chosen.getId(), pain.getPublicId(), chosen.getVersion(),
                evidence.fragmentIds(), evidence.quotes(), caller);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("origin", origin.name());
        if (originRef != null && !originRef.isBlank()) {
            detail.put("originRef", originRef.strip());
        }
        detail.put("quotes", evidence.quotes().size());
        detail.put("fragments", evidence.fragmentIds().size());
        detail.put("state", chosen.getState().name());
        detail.putAll(more);
        auditService.recordAllowed(caller, action, OBJECT_PAIN_VERSION, chosen.getId(),
                pain.getPublicId(), chosen.getVersion(), detail);
        return initialized(chosen);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PainVersion> listForReview(CallerIdentity caller) {
        var out = new ArrayList<PainVersion>();
        if (caller.mayReadProposals() && !caller.isAgent()) {
            var decidable = new HashMap<String, Boolean>();
            for (var v : versionRepository.findAllProposed()) {
                if (caller.mayRead(v.getClassification()) && isVisible(v.getPain(), caller)
                        && decidable.computeIfAbsent(v.getAreaCode(),
                                area -> authorityService.canValidate(caller, List.of(area)))) {
                    out.add(initialized(v));
                }
            }
        }
        auditService.recordRead(caller, ACTION_LIST_READ, OBJECT_PAIN_VERSION, null, null, null,
                Map.of("state", "PROPOSED", "returned", out.size()));
        return out;
    }

    // =========================================================================
    // edges
    // =========================================================================

    @Override
    @Transactional
    public PainRelationship proposeRelationship(ProposePainRelationshipCommand command, CallerIdentity caller) {
        requireProposeScope(caller, ACTION_RELATIONSHIP_PROPOSED, OBJECT_PAIN_RELATIONSHIP, command.painRef());
        requireOrigin(command.origin(), caller, ACTION_RELATIONSHIP_PROPOSED, OBJECT_PAIN_RELATIONSHIP,
                command.painRef());
        // Locked, so an archive or merge of the pain cannot commit between this
        // check and the edge's insert and leave a live edge on a dead pain.
        var pain = lock(requireVisiblePain(command.painRef(), caller));
        var experience = requireVisibleExperience(command.experienceRef(), caller);
        requireLive(pain, caller);
        var experienceVersion = experienceEnd(experience)
                .filter(v -> v.getState() == LifecycleState.CONFIRMED || v.getState() == LifecycleState.PROPOSED)
                .orElseThrow(() -> new IllegalStateException(
                        "%s has no confirmed or proposed version; an edge needs a live experience."
                                .formatted(experience.getPublicId())));
        if (relationshipRepository.findInStates(command.relationType(), pain.getId(), experience.getId(), LIVE)
                .isPresent()) {
            throw new IllegalStateException("A live %s edge already joins %s and %s."
                    .formatted(command.relationType(), pain.getPublicId(), experience.getCode()));
        }
        var painArea = current(versionRepository.findByPainIdOrderByVersionDesc(pain.getId())).getAreaCode();
        var affected = new LinkedHashSet<String>();
        affected.add(painArea);
        affected.addAll(experienceVersion.getDomainCodes());

        var evidence = new LinkedHashMap<String, Object>();
        evidence.put("quote", command.evidenceQuote());
        evidence.put("speakerFunction", command.speakerFunction() != null
                ? command.speakerFunction() : caller.function());
        evidence.put("sourceRefs", command.sourceRefs());

        var now = clock.instant();
        var edge = relationshipRepository.save(new PainRelationship(
                publicIds.nextPainRelationshipPublicId(), command.relationType(), pain, experience,
                evidence, List.copyOf(affected), command.origin(), command.originRef(), null,
                caller.subject(), now));
        citations.cite(OBJECT_PAIN_RELATIONSHIP, edge.getId(), edge.getPublicId(), null,
                command.sourceRefs(), List.of(command.evidenceQuote()), caller);
        auditService.recordAllowed(caller, ACTION_RELATIONSHIP_PROPOSED, OBJECT_PAIN_RELATIONSHIP, edge.getId(),
                edge.getPublicId(), null, Map.of("relationType", command.relationType().name(),
                        "pain", pain.getPublicId(), "experience", experience.getPublicId(),
                        "affectedAreaCodes", List.copyOf(affected), "origin", command.origin().name()));
        edgeEvent(EventType.PAIN_RELATIONSHIP_PROPOSED, edge, Map.of());
        return initialized(edge);
    }

    @Override
    @Transactional
    public PainRelationship confirmRelationship(String relationshipRef, String reason, CallerIdentity caller) {
        var edge = requireVisibleEdge(relationshipRef, caller, true);
        requireEdgeDecider(caller, ACTION_RELATIONSHIP_CONFIRMED, edge, edge.getAffectedAreaCodes());
        if (edge.getState() != PainRelationshipState.PROPOSED) {
            throw new IllegalStateException("Pain relationship %s is %s, not PROPOSED."
                    .formatted(edge.getPublicId(), edge.getState()));
        }
        var confirmed = confirmationRepository.findByRelationshipIdOrderByConfirmedAtAsc(edge.getId()).stream()
                .map(PainRelationshipConfirmation::getAreaCode).toList();
        var outstanding = edge.getAffectedAreaCodes().stream().filter(a -> !confirmed.contains(a)).toList();
        var held = outstanding.stream()
                .filter(area -> authorityService.canValidate(caller, List.of(area))).toList();
        if (held.isEmpty()) {
            auditService.recordDenied(caller, ACTION_RELATIONSHIP_CONFIRMED, OBJECT_PAIN_RELATIONSHIP,
                    edge.getId(), edge.getPublicId(), null,
                    Map.of("function", String.valueOf(caller.function()), "outstandingAreas", outstanding));
            throw new NotAuthorizedException(
                    "Function %s holds no validation authority over the areas still awaiting confirmation of %s: %s."
                            .formatted(caller.function(), edge.getPublicId(), outstanding));
        }
        var now = clock.instant();
        for (var area : held) {
            confirmationRepository.save(new PainRelationshipConfirmation(edge, area, caller.subject(), now, reason));
            auditService.recordAllowed(caller, ACTION_RELATIONSHIP_CONFIRMED, OBJECT_PAIN_RELATIONSHIP,
                    edge.getId(), edge.getPublicId(), null,
                    Map.of("areaCode", area, "reason", String.valueOf(reason)));
        }
        // Recounted from the table after the insert, under the edge's lock.
        confirmationRepository.flush();
        var nowConfirmed = confirmationRepository.findByRelationshipIdOrderByConfirmedAtAsc(edge.getId()).stream()
                .map(PainRelationshipConfirmation::getAreaCode).toList();
        var awaiting = edge.getAffectedAreaCodes().stream().filter(a -> !nowConfirmed.contains(a)).toList();
        if (awaiting.isEmpty()) {
            edge.markConfirmed(now);
        }
        validationRepository.save(new ValidationRecord(edge.getId(), OBJECT_PAIN_RELATIONSHIP,
                ValidationDecision.APPROVE, reason, caller.subject(), caller.function(),
                authorityService.authorityLevelOf(caller), now, CorrelationId.current()));
        edgeEvent(EventType.PAIN_RELATIONSHIP_CONFIRMED, edge,
                Map.of("areasConfirmed", held, "awaitingAreas", awaiting));
        return initialized(edge);
    }

    @Override
    @Transactional
    public Optional<PainRelationship> confirmRelationshipOn(String relationshipRef, String basis, String basisRef,
                                                           String reason) {
        var system = CallerIdentity.system(HELIX_CONFIRMER);
        var edge = relationshipRef == null ? null
                : relationshipRepository.findAndLockByPublicId(relationshipRef.strip()).orElse(null);
        if (edge == null || edge.getState() != PainRelationshipState.PROPOSED) {
            return Optional.empty();
        }
        var confirmed = confirmationRepository.findByRelationshipIdOrderByConfirmedAtAsc(edge.getId()).stream()
                .map(PainRelationshipConfirmation::getAreaCode).toList();
        var now = clock.instant();
        var outstanding = edge.getAffectedAreaCodes().stream().filter(a -> !confirmed.contains(a)).toList();
        for (var area : outstanding) {
            confirmationRepository.save(new PainRelationshipConfirmation(edge, area, system.subject(), now, reason));
        }
        confirmationRepository.flush();
        edge.markConfirmedOn(basis, basisRef, now);
        validationRepository.save(new ValidationRecord(edge.getId(), OBJECT_PAIN_RELATIONSHIP,
                ValidationDecision.APPROVE, reason, system.subject(), basis, 0, now, CorrelationId.current()));
        var detail = new LinkedHashMap<String, Object>();
        detail.put("basis", basis);
        if (basisRef != null) {
            detail.put("enrichmentRef", basisRef);
        }
        detail.put("areas", outstanding);
        detail.put("reason", String.valueOf(reason));
        detail.put("ownerRuling", LINKS_OWNER_RULING);
        auditService.recordAllowed(system, ACTION_RELATIONSHIP_CONFIRMED, OBJECT_PAIN_RELATIONSHIP, edge.getId(),
                edge.getPublicId(), null, detail);
        edgeEvent(EventType.PAIN_RELATIONSHIP_CONFIRMED, edge,
                Map.of("areasConfirmed", outstanding, "awaitingAreas", List.of(), "basis", basis));
        return Optional.of(initialized(edge));
    }

    /** The ruling a link confirmed in EdrakQi's name cites. */
    public static final String LINKS_OWNER_RULING = "owner, 3 December 2026: pain links confirm automatically "
            + "(a confirmed core pain in a confirmed experience, or Helix's yes); the Knowledge Office unlinks on demand";

    @Override
    @Transactional
    public PainRelationship unlinkRelationship(String relationshipRef, String reason, CallerIdentity caller) {
        requireReason(reason, "Unlinking a pain from an experience");
        var edge = requireVisibleEdge(relationshipRef, caller, true);
        requireEdgeDecider(caller, ACTION_RELATIONSHIP_UNLINKED, edge, edge.getAffectedAreaCodes());
        var held = edge.getAffectedAreaCodes().stream()
                .filter(area -> authorityService.canValidate(caller, List.of(area))).toList();
        if (held.isEmpty()) {
            auditService.recordDenied(caller, ACTION_RELATIONSHIP_UNLINKED, OBJECT_PAIN_RELATIONSHIP,
                    edge.getId(), edge.getPublicId(), null,
                    Map.of("function", String.valueOf(caller.function()),
                            "affectedAreaCodes", edge.getAffectedAreaCodes()));
            throw new NotAuthorizedException("Function %s confirms none of the areas of %s: %s."
                    .formatted(caller.function(), edge.getPublicId(), edge.getAffectedAreaCodes()));
        }
        if (!edge.getState().isLive()) {
            throw new IllegalStateException("Pain relationship %s is %s; only a proposed or confirmed link is unlinked."
                    .formatted(edge.getPublicId(), edge.getState()));
        }
        var was = edge.getState().name();
        var now = clock.instant();
        edge.markUnlinked(caller.subject(), now, reason.strip());
        auditService.recordAllowed(caller, ACTION_RELATIONSHIP_UNLINKED, OBJECT_PAIN_RELATIONSHIP, edge.getId(),
                edge.getPublicId(), null, Map.of("reason", reason.strip(), "areas", held, "was", was,
                        "pain", edge.getPain().getPublicId(), "experience", edge.getExperience().getPublicId()));
        edgeEvent(EventType.PAIN_RELATIONSHIP_ARCHIVED, edge, Map.of("unlinked", true, "was", was));
        return initialized(edge);
    }

    @Override
    @Transactional
    public PainRelationship rejectRelationship(String relationshipRef, String reason, CallerIdentity caller) {
        requireReason(reason, "Rejecting a pain relationship");
        var edge = requireVisibleEdge(relationshipRef, caller, true);
        requireEdgeDecider(caller, ACTION_RELATIONSHIP_REJECTED, edge, edge.getAffectedAreaCodes());
        var held = edge.getAffectedAreaCodes().stream()
                .filter(area -> authorityService.canValidate(caller, List.of(area))).toList();
        if (held.isEmpty()) {
            auditService.recordDenied(caller, ACTION_RELATIONSHIP_REJECTED, OBJECT_PAIN_RELATIONSHIP,
                    edge.getId(), edge.getPublicId(), null,
                    Map.of("function", String.valueOf(caller.function()),
                            "affectedAreaCodes", edge.getAffectedAreaCodes()));
            throw new NotAuthorizedException("Function %s confirms none of the areas of %s: %s."
                    .formatted(caller.function(), edge.getPublicId(), edge.getAffectedAreaCodes()));
        }
        if (edge.getState() != PainRelationshipState.PROPOSED) {
            throw new IllegalStateException("Pain relationship %s is %s, not PROPOSED."
                    .formatted(edge.getPublicId(), edge.getState()));
        }
        var now = clock.instant();
        edge.markRejected(caller.subject(), now, reason);
        validationRepository.save(new ValidationRecord(edge.getId(), OBJECT_PAIN_RELATIONSHIP,
                ValidationDecision.REJECT, reason, caller.subject(), caller.function(),
                authorityService.authorityLevelOf(caller), now, CorrelationId.current()));
        auditService.recordAllowed(caller, ACTION_RELATIONSHIP_REJECTED, OBJECT_PAIN_RELATIONSHIP, edge.getId(),
                edge.getPublicId(), null, Map.of("reason", reason, "areas", held));
        edgeEvent(EventType.PAIN_RELATIONSHIP_REJECTED, edge, Map.of());
        return initialized(edge);
    }

    @Override
    @Transactional
    public boolean archiveRelationshipOfTestRun(String relationshipRef, String reason, CallerIdentity caller) {
        if (caller.isAgent() || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            throw new NotAuthorizedException("Withdrawing a test run's output is a human validator's act (ADR-082).");
        }
        requireReason(reason, "Withdrawing a test run's pain relationship");
        var edge = requireVisibleEdge(relationshipRef, caller, true);
        if (edge.getState() != PainRelationshipState.PROPOSED) {
            return false;
        }
        archiveEdge(edge, reason, caller, clock.instant());
        return true;
    }

    @Override
    @Transactional(readOnly = true)
    public List<PainRelationship> relationshipsOfPain(String painRef, CallerIdentity caller) {
        var pain = requireVisiblePain(painRef, caller);
        var readable = new HashMap<UUID, Boolean>();
        var out = relationshipRepository.findByPain(pain.getId()).stream()
                .filter(edge -> edgeVisibleGivenPain(edge, caller, readable))
                .map(this::initialized).toList();
        auditService.recordRead(caller, ACTION_RELATIONSHIPS_READ, OBJECT_PAIN_RELATIONSHIP, null,
                pain.getPublicId(), null, Map.of("of", "pain", "returned", out.size()));
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public List<PainRelationship> relationshipsOfExperience(String experienceRef, CallerIdentity caller) {
        var experience = requireVisibleExperience(experienceRef, caller);
        var painVisible = new HashMap<UUID, Boolean>();
        var readable = new HashMap<UUID, Boolean>();
        readable.put(experience.getId(), true);
        var out = relationshipRepository.findByExperience(experience.getId()).stream()
                .filter(edge -> painVisible.computeIfAbsent(edge.getPain().getId(),
                        id -> isVisible(edge.getPain(), caller)))
                .filter(edge -> edgeVisibleGivenPain(edge, caller, readable))
                .map(this::initialized).toList();
        auditService.recordRead(caller, ACTION_RELATIONSHIPS_READ, OBJECT_PAIN_RELATIONSHIP, null,
                experience.getPublicId(), null, Map.of("of", "experience", "returned", out.size()));
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public List<PainRelationshipConfirmation> confirmationsOf(String relationshipRef, CallerIdentity caller) {
        var edge = requireVisibleEdge(relationshipRef, caller, false);
        var out = confirmationRepository.findByRelationshipIdOrderByConfirmedAtAsc(edge.getId());
        auditService.recordRead(caller, ACTION_RELATIONSHIPS_READ, OBJECT_PAIN_RELATIONSHIP, edge.getId(),
                edge.getPublicId(), null, Map.of("of", "confirmations", "returned", out.size()));
        return out;
    }

    // =========================================================================
    // helpers: writes
    // =========================================================================

    private PainVersion persistProposal(Pain pain, long version, Long supersedes, ProposePainCommand command,
                                        CallerIdentity caller, Instant now) {
        return persistProposal(pain, version, supersedes, command, null, caller, now);
    }

    private PainVersion persistProposal(Pain pain, long version, Long supersedes, ProposePainCommand command,
                                        com.isc.edrak.common.ExternalSuggestion suggestion, CallerIdentity caller,
                                        Instant now) {
        var candidate = new PainVersion(pain, version, command, supersedes, caller.subject(), now);
        if (suggestion != null) {
            candidate.suggestedBy(suggestion);
        }
        var saved = versionRepository.save(candidate);
        citations.cite(OBJECT_PAIN_VERSION, saved.getId(), pain.getPublicId(), version,
                command.evidence().fragmentIds(), command.evidence().quotes(), caller);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("areaCode", saved.getAreaCode());
        detail.put("statementLanguage", saved.getStatementLanguage());
        detail.put("classification", saved.getClassification().name());
        detail.put("origin", saved.getOrigin().name());
        if (saved.getOriginRef() != null) {
            detail.put("originRef", saved.getOriginRef());
        }
        if (saved.getConfidence() != null) {
            detail.put("confidence", saved.getConfidence().doubleValue());
        }
        if (saved.getOrigin() != command.origin()) {
            // A rewording of an external suggestion inherits its origin; where the words were offered is kept here.
            detail.put("proposedFrom", command.origin().name());
            if (command.originRef() != null) {
                detail.put("proposedFromRef", command.originRef());
            }
        }
        detail.put("contentHash", saved.getContentHash());
        auditService.recordAllowed(caller, ACTION_PROPOSED, OBJECT_PAIN_VERSION, saved.getId(),
                pain.getPublicId(), version, detail);
        event(EventType.PAIN_PROPOSED, saved);
        return initialized(saved);
    }

    private void requireWellFiled(ProposePainCommand command, CallerIdentity caller, String painRef) {
        domainGuard.requireGoverned(List.of(command.areaCode()));
        var unknown = personaService.unknownCodes(command.personaCodes());
        if (!unknown.isEmpty()) {
            auditService.recordDenied(caller, ACTION_PROPOSED, OBJECT_PAIN_VERSION, null, painRef, null,
                    Map.of("reason", "unknown personas", "personaCodes", unknown));
            throw new IllegalArgumentException(
                    "Persona codes %s name no persona; GET /api/v1/personas lists the real ones.".formatted(unknown));
        }
    }

    /**
     * Archives the CONFIRMED wording and rejects a PROPOSED one (the lifecycle
     * has no PROPOSED → ARCHIVED). Returns the wording a reader now sees.
     */
    private PainVersion retireVersions(Pain pain, List<PainVersion> all, String why, CallerIdentity caller,
                                       Instant now) {
        PainVersion result = null;
        var level = authorityService.authorityLevelOf(caller);
        for (var v : all) {
            if (v.getState() == LifecycleState.CONFIRMED) {
                v.transitionTo(LifecycleState.ARCHIVED);
                validationRepository.save(new ValidationRecord(v.getId(), OBJECT_PAIN_VERSION,
                        ValidationDecision.ARCHIVE, why, caller.subject(), caller.function(), level, now,
                        CorrelationId.current()));
                result = v;
            } else if (v.getState() == LifecycleState.PROPOSED) {
                rejectVersion(v, why, caller, now, Map.of("reason", why, "retiredWithPain", true));
            }
        }
        return result != null ? result : all.getFirst();
    }

    private void rejectVersion(PainVersion v, String reason, CallerIdentity caller, Instant now,
                               Map<String, Object> detail) {
        v.recordRejection(caller.subject(), now, reason);
        var domain = ConfirmationBasis.byDomainExpert(String.valueOf(detail.get("basis")));
        validationRepository.save(new ValidationRecord(v.getId(), OBJECT_PAIN_VERSION,
                ValidationDecision.REJECT, reason, caller.subject(),
                domain ? String.valueOf(detail.get("basis")) : caller.function(),
                domain ? null : authorityService.authorityLevelOf(caller), now, CorrelationId.current()));
        auditService.recordAllowed(caller, ACTION_REJECTED, OBJECT_PAIN_VERSION, v.getId(),
                v.getPain().getPublicId(), v.getVersion(), detail);
        event(EventType.PAIN_REJECTED, v);
    }

    private void archiveEdge(PainRelationship edge, String why, CallerIdentity caller, Instant now) {
        edge.markArchived(caller.subject(), now, why);
        auditService.recordAllowed(caller, ACTION_RELATIONSHIP_ARCHIVED, OBJECT_PAIN_RELATIONSHIP, edge.getId(),
                edge.getPublicId(), null, Map.of("reason", why));
        edgeEvent(EventType.PAIN_RELATIONSHIP_ARCHIVED, edge, Map.of());
    }

    /** The edge re-written against the survivor, as {@link PainRelationship}'s Javadoc says. */
    private PainRelationship repoint(PainRelationship old, Pain into, String intoArea, boolean wasConfirmed,
                                     CallerIdentity caller, Instant now) {
        var areas = new LinkedHashSet<>(old.getAffectedAreaCodes());
        var areaAdded = areas.add(intoArea);
        var replacement = relationshipRepository.save(new PainRelationship(
                publicIds.nextPainRelationshipPublicId(), old.getRelationType(), into, old.getExperience(),
                old.getEvidence(), List.copyOf(areas), old.getOrigin(), old.getOriginRef(), old,
                old.getProposedBy(), now));
        for (var c : confirmationRepository.findByRelationshipIdOrderByConfirmedAtAsc(old.getId())) {
            confirmationRepository.save(new PainRelationshipConfirmation(replacement, c.getAreaCode(),
                    c.getConfirmedBy(), c.getConfirmedAt(), c.getReason()));
        }
        if (wasConfirmed && areaAdded) {
            confirmationRepository.save(new PainRelationshipConfirmation(replacement, intoArea, caller.subject(),
                    now, "Confirmed by the merge of %s into %s.".formatted(old.getPain().getPublicId(),
                    into.getPublicId())));
        }
        if (wasConfirmed) {
            replacement.markConfirmed(old.getConfirmedAt() != null ? old.getConfirmedAt() : now);
        }
        var quote = old.getEvidence().get("quote");
        var refs = old.getEvidence().get("sourceRefs") instanceof List<?> list
                ? list.stream().map(String::valueOf).toList() : List.<String>of();
        citations.cite(OBJECT_PAIN_RELATIONSHIP, replacement.getId(), replacement.getPublicId(), null,
                refs, quote == null ? List.of() : List.of(String.valueOf(quote)), caller);
        edgeEvent(wasConfirmed ? EventType.PAIN_RELATIONSHIP_CONFIRMED : EventType.PAIN_RELATIONSHIP_PROPOSED,
                replacement, Map.of("repointedFrom", old.getPublicId()));
        return replacement;
    }

    private void event(EventType type, PainVersion v) {
        outboxRecorder.record(type, OutboxRecorder.AGGREGATE_PAIN, v.getPain().getId(), v.getPain().getPublicId(),
                v.getVersion(), Map.of("state", v.getState().name(), "areaCode", v.getAreaCode(),
                        "contentHash", v.getContentHash()));
    }

    private void edgeEvent(EventType type, PainRelationship edge, Map<String, Object> extra) {
        var payload = new LinkedHashMap<String, Object>();
        payload.put("state", edge.getState().name());
        payload.put("relationType", edge.getRelationType().name());
        payload.put("ontologyId", edge.getOntologyId());
        payload.put("ontologyVersion", edge.getOntologyVersion());
        payload.put("pain", edge.getPain().getPublicId());
        payload.put("experience", edge.getExperience().getPublicId());
        payload.putAll(extra);
        outboxRecorder.record(type, OutboxRecorder.AGGREGATE_PAIN_RELATIONSHIP, edge.getId(), edge.getPublicId(),
                null, payload);
    }

    // =========================================================================
    // helpers: authority
    // =========================================================================

    private void requireProposeScope(CallerIdentity caller, String action, String objectType, String ref) {
        if (caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            return;
        }
        auditService.recordDenied(caller, action, objectType, null, ref, null,
                Map.of("reason", "missing scope " + CallerIdentity.SCOPE_PROPOSE));
        throw new NotAuthorizedException("Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE));
    }

    /** Human, edrak.validate, and authority over every one of {@code areas}. */
    private void requireDecider(CallerIdentity caller, String action, PainVersion subject, List<String> areas) {
        String refusal = null;
        if (caller.isAgent()) {
            refusal = "Agent callers may propose a pain but never confirm, reject, archive or merge one.";
        } else if (!caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            refusal = "Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_VALIDATE);
        } else if (!authorityService.canValidate(caller, areas)) {
            refusal = "Function %s holds no validation authority over %s.".formatted(caller.function(), areas);
        }
        if (refusal == null) {
            return;
        }
        auditService.recordDenied(caller, action, OBJECT_PAIN_VERSION, subject.getId(),
                subject.getPain().getPublicId(), subject.getVersion(),
                Map.of("function", String.valueOf(caller.function()), "actorType", caller.actorType().name(),
                        "areas", areas));
        throw new NotAuthorizedException(refusal);
    }

    /** Human and edrak.validate; the per-area check is the caller's. */
    private void requireEdgeDecider(CallerIdentity caller, String action, PainRelationship edge, List<String> areas) {
        String refusal = null;
        if (caller.isAgent()) {
            refusal = "Agent callers may propose a pain relationship but never confirm or reject one.";
        } else if (!caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            refusal = "Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_VALIDATE);
        }
        if (refusal == null) {
            return;
        }
        auditService.recordDenied(caller, action, OBJECT_PAIN_RELATIONSHIP, edge.getId(), edge.getPublicId(), null,
                Map.of("function", String.valueOf(caller.function()), "actorType", caller.actorType().name(),
                        "areas", areas));
        throw new NotAuthorizedException(refusal);
    }

    private static void requireReason(String reason, String act) {
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException(act + " needs a reason.");
        }
    }

    private void requireLive(Pain pain, CallerIdentity caller) {
        if (pain.isMerged()) {
            var survivor = finalSurvivor(pain);
            throw new IllegalStateException(isVisible(survivor, caller)
                    ? "%s was merged into %s; act on the survivor.".formatted(pain.getPublicId(), survivor.getPublicId())
                    : "%s was merged into another pain.".formatted(pain.getPublicId()));
        }
        if (pain.isArchived()) {
            throw new IllegalStateException("%s is archived.".formatted(pain.getPublicId()));
        }
    }

    /** The end of the merged-into chain: X merged into Y, later merged into Z, answers Z. */
    static Pain finalSurvivor(Pain pain) {
        var seen = new java.util.HashSet<UUID>();
        var current = pain;
        while (current.getMergedInto() != null && seen.add(current.getId())) {
            current = current.getMergedInto();
        }
        return current;
    }

    /**
     * Locks the pain's row (SELECT ... FOR UPDATE) and re-reads it, so a
     * liveness check sees what any racing merge or archive committed.
     */
    private Pain lock(Pain pain) {
        entityManager.refresh(pain, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        return pain;
    }

    /**
     * Where a proposal may say it came from. SEED is the migrations' alone.
     * An agent proposes from a conversation: the console chat is an agent
     * acting for a person (CONVERSATION), Labeeb relays in the Agent
     * Conversation (AGENT_CONVERSATION); REVIEW is a person's page.
     * EXTERNAL_AGENT is refused here from everyone, person or agent: an
     * outside agent's words enter only through
     * {@link #proposeExternalSuggestion}, which records the request they came
     * from. A chat tool or a REST body naming it would pass words off as an
     * outside agent's that no request ever received.
     */
    private void requireOrigin(PainOrigin origin, CallerIdentity caller, String action, String objectType,
                               String ref) {
        if (origin == PainOrigin.EXTERNAL_AGENT) {
            auditService.recordDenied(caller, action, objectType, null, ref, null,
                    Map.of("reason", "origin EXTERNAL_AGENT is the enrichment path's only"));
            throw new IllegalArgumentException(
                    "Origin EXTERNAL_AGENT belongs to external enrichment only; a proposal names where it was made.");
        }
        if (origin == PainOrigin.SEED) {
            auditService.recordDenied(caller, action, objectType, null, ref, null,
                    Map.of("reason", "origin SEED is the seed migrations' only"));
            throw new IllegalArgumentException(
                    "Origin SEED belongs to the seed migrations only; a proposal names where it was made.");
        }
        if (caller.isAgent() && origin != PainOrigin.CONVERSATION && origin != PainOrigin.AGENT_CONVERSATION
                && origin != PainOrigin.AGENT_REPORT) {
            auditService.recordDenied(caller, action, objectType, null, ref, null,
                    Map.of("reason", "agent origin " + origin));
            throw new NotAuthorizedException(
                    "An agent proposes from a conversation (CONVERSATION or AGENT_CONVERSATION) or as asked "
                            + "(AGENT_REPORT), never from %s."
                            .formatted(origin));
        }
    }

    /**
     * A merge whose source edge was CONFIRMED, where the survivor already holds
     * the same live edge: the source's per-area confirmations are carried onto
     * the survivor's edge for the areas it still awaits, and it becomes
     * CONFIRMED if that completes it. Dropping them would make people confirm
     * again what they already confirmed. Areas the survivor's edge does not
     * name are not carried.
     */
    private void carryConfirmations(List<PainRelationshipConfirmation> carried, PainRelationship target,
                                    Instant now) {
        if (carried.isEmpty()) {
            return;
        }
        entityManager.refresh(target, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        if (target.getState() != PainRelationshipState.PROPOSED) {
            return;
        }
        var have = confirmationRepository.findByRelationshipIdOrderByConfirmedAtAsc(target.getId()).stream()
                .map(PainRelationshipConfirmation::getAreaCode)
                .collect(java.util.stream.Collectors.toCollection(java.util.HashSet::new));
        var added = new ArrayList<String>();
        for (var c : carried) {
            if (target.getAffectedAreaCodes().contains(c.getAreaCode()) && have.add(c.getAreaCode())) {
                confirmationRepository.save(new PainRelationshipConfirmation(target, c.getAreaCode(),
                        c.getConfirmedBy(), c.getConfirmedAt(), c.getReason()));
                added.add(c.getAreaCode());
            }
        }
        if (added.isEmpty()) {
            return;
        }
        if (have.containsAll(target.getAffectedAreaCodes())) {
            target.markConfirmed(now);
        }
        edgeEvent(EventType.PAIN_RELATIONSHIP_CONFIRMED, target, Map.of("areasCarriedByMerge", added));
    }

    // =========================================================================
    // helpers: visibility
    // =========================================================================

    private static boolean versionVisible(PainVersion v, CallerIdentity caller) {
        return caller.mayRead(v.getClassification())
                && (v.getState() != LifecycleState.PROPOSED || caller.mayReadProposals());
    }

    /** CONFIRMED, else the latest. {@code all} is newest first and never empty. */
    private static PainVersion current(List<PainVersion> all) {
        return all.stream().filter(v -> v.getState() == LifecycleState.CONFIRMED).findFirst()
                .orElse(all.getFirst());
    }

    private boolean isVisible(Pain pain, CallerIdentity caller) {
        return visibleAmong(versionRepository.findByPainIdOrderByVersionDesc(pain.getId()), caller);
    }

    /** Whether a pain with these versions (newest first) is visible to the caller. */
    static boolean visibleAmong(List<PainVersion> all, CallerIdentity caller) {
        return !all.isEmpty() && caller.mayRead(current(all).getClassification())
                && all.stream().anyMatch(v -> versionVisible(v, caller));
    }

    private List<PainVersion> visibleVersions(Pain pain, CallerIdentity caller) {
        return versionRepository.findByPainIdOrderByVersionDesc(pain.getId()).stream()
                .filter(v -> versionVisible(v, caller)).toList();
    }

    private Optional<Pain> visiblePain(String painRef, CallerIdentity caller) {
        if (painRef == null || painRef.isBlank()) {
            return Optional.empty();
        }
        return painRepository.findByPublicId(painRef.strip()).filter(p -> isVisible(p, caller));
    }

    private Pain requireVisiblePain(String painRef, CallerIdentity caller) {
        return visiblePain(painRef, caller).orElseThrow(() -> new PainNotFoundException(painRef));
    }

    private PainVersion requireVisibleVersion(String painRef, long version, CallerIdentity caller) {
        var pain = requireVisiblePain(painRef, caller);
        return versionRepository.findByPainIdAndVersion(pain.getId(), version)
                .filter(v -> versionVisible(v, caller))
                .orElseThrow(() -> new PainNotFoundException(painRef, version));
    }

    private PainRelationship requireVisibleEdge(String ref, CallerIdentity caller, boolean forUpdate) {
        var edge = ref == null ? Optional.<PainRelationship>empty()
                : forUpdate ? relationshipRepository.findAndLockByPublicId(ref.strip())
                : relationshipRepository.findByPublicId(ref.strip());
        return edge.filter(e -> isVisible(e.getPain(), caller)
                        && edgeVisibleGivenPain(e, caller, new HashMap<>()))
                .orElseThrow(() -> new PainNotFoundException(ref));
    }

    private boolean edgeVisibleGivenPain(PainRelationship edge, CallerIdentity caller,
                                         Map<UUID, Boolean> experienceReadable) {
        if (edge.getState() == PainRelationshipState.PROPOSED && !caller.mayReadProposals()) {
            return false;
        }
        return experienceReadable.computeIfAbsent(edge.getExperience().getId(),
                id -> experienceEnd(edge.getExperience())
                        .map(v -> caller.mayRead(v.getClassification())).orElse(false));
    }

    /** The experience version that stands for it: CONFIRMED, else the latest. */
    private Optional<ExperienceVersion> experienceEnd(Experience experience) {
        return experienceVersionRepository.findByExperienceIdAndState(experience.getId(), LifecycleState.CONFIRMED)
                .or(() -> {
                    var all = experienceVersionRepository.findByExperienceIdOrderByVersionAsc(experience.getId());
                    return all.isEmpty() ? Optional.empty() : Optional.of(all.getLast());
                });
    }

    private Experience requireVisibleExperience(String ref, CallerIdentity caller) {
        var experience = experienceRepository.findByPublicId(ref)
                .or(() -> experienceRepository.findByCode(ref))
                .orElseThrow(() -> new ExperienceNotFoundException(ref));
        var readable = experienceEnd(experience).map(v -> caller.mayRead(v.getClassification())).orElse(false);
        if (!readable) {
            throw new ExperienceNotFoundException(ref);
        }
        return experience;
    }

    // =========================================================================
    // helpers: detach-safe results (open-in-view is off)
    // =========================================================================

    private PainVersion initialized(PainVersion v) {
        Hibernate.initialize(v.getPain());
        var link = v.getPain();
        while (link.getMergedInto() != null && link != link.getMergedInto()) {
            Hibernate.initialize(link.getMergedInto());
            link = link.getMergedInto();
        }
        return v;
    }

    private PainRelationship initialized(PainRelationship edge) {
        Hibernate.initialize(edge.getPain());
        Hibernate.initialize(edge.getExperience());
        if (edge.getRepointedFrom() != null) {
            Hibernate.initialize(edge.getRepointedFrom());
        }
        return edge;
    }
}
