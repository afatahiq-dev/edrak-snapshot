package com.isc.edrak.persona;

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
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.access.AgentRoleRegistry;
import com.isc.edrak.session.AgentClass;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Governed persona lifecycle (CC-2, sections 6.2 and 12).
 *
 * <p>Governed for a reason worth stating, because "everything here is governed"
 * is not one. A persona is a claim about who the enterprise serves and what
 * limits how they can be served. Every experience aimed at that audience
 * inherits it: change "often has no smartphone" to "assumed to have a
 * smartphone" and a dozen designs silently become defensible that were not.
 * That is exactly the kind of change section 2 says an agent may propose and
 * only an authority may make true.
 */
@Service
public class PersonaService {

    static final String ACTION_PROPOSE = "PERSONA_PROPOSED";
    static final String ACTION_CONFIRM = "PERSONA_CONFIRMED";
    static final String ACTION_REJECT = "PERSONA_REJECTED";
    static final String ACTION_SUPERSEDE = "PERSONA_SUPERSEDED";
    static final String ACTION_WITHDRAW = "PERSONA_WITHDRAWN";

    private final PersonaRepository personaRepository;
    private final PersonaVersionRepository versionRepository;
    private final ValidationRecordRepository validationRepository;
    private final AuthorityService authorityService;
    private final AuditService auditService;
    private final OutboxRecorder outboxRecorder;
    private final PublicIdSequence publicIdSequence;
    private final Clock clock;

    public PersonaService(PersonaRepository personaRepository,
                          PersonaVersionRepository versionRepository,
                          ValidationRecordRepository validationRepository,
                          AuthorityService authorityService,
                          AuditService auditService,
                          OutboxRecorder outboxRecorder,
                          PublicIdSequence publicIdSequence,
                          Clock clock) {
        this.personaRepository = personaRepository;
        this.versionRepository = versionRepository;
        this.validationRepository = validationRepository;
        this.authorityService = authorityService;
        this.auditService = auditService;
        this.outboxRecorder = outboxRecorder;
        this.publicIdSequence = publicIdSequence;
        this.clock = clock;
    }

    /**
     * Proposes a definition. Proposing against an existing code adds a version
     * to that persona rather than creating a second one, for the reason
     * {@code Experience} does the same: two rows for one audience would split
     * the experiences serving it in half.
     */
    @Transactional
    public PersonaVersion propose(ProposePersonaCommand command, CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            auditService.recordDenied(caller, ACTION_PROPOSE, AuditService.OBJECT_PERSONA_VERSION,
                    null, null, null,
                    Map.of("reason", "missing scope " + CallerIdentity.SCOPE_PROPOSE));
            throw new NotAuthorizedException(
                    "Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE));
        }
        var now = clock.instant();
        var persona = personaRepository.findByCode(command.code())
                .orElseGet(() -> personaRepository.save(new Persona(
                        publicIdSequence.nextPersonaPublicId(), command.code(),
                        caller.subject(), now)));

        var nextVersion = versionRepository.highestVersion(persona.getId()) + 1;
        var incumbent = versionRepository
                .findByPersonaIdAndState(persona.getId(), LifecycleState.CONFIRMED)
                .map(PersonaVersion::getVersion)
                .orElse(null);

        var saved = versionRepository.save(new PersonaVersion(
                persona, nextVersion, command, incumbent, caller.subject(), now));
        auditService.recordAllowed(caller, ACTION_PROPOSE, AuditService.OBJECT_PERSONA_VERSION,
                saved.getId(), persona.getPublicId(), nextVersion,
                Map.of("code", persona.getCode(),
                        "actorType", saved.getActorType().name(),
                        "domains", saved.getDomainCodes()));
        return saved;
    }

    /**
     * Files an outside agent's suggested definition (Helix, {@code PERSONA_DEFINITION}) as a new PROPOSED version of
     * the persona with that code, marked EXTERNAL_AGENT with its {@code ENR-} and 0.5. The caller is the system
     * filing Helix's answer; nobody's proposal but Helix's, so nobody's own.
     */
    @Transactional
    public PersonaVersion proposeExternalSuggestion(ProposePersonaCommand command,
                                                    com.isc.edrak.common.ExternalSuggestion suggestion,
                                                    CallerIdentity caller) {
        return proposeExternalSuggestion(command, suggestion, null, caller);
    }

    /**
     * The same, keeping what Helix kept, corrected, added and left out of the definition it was asked about
     * (ADR-103 amendment 2, P3), so whoever confirms it sees that.
     */
    @Transactional
    public PersonaVersion proposeExternalSuggestion(ProposePersonaCommand command,
                                                    com.isc.edrak.common.ExternalSuggestion suggestion,
                                                    Map<String, Object> changes, CallerIdentity caller) {
        var now = clock.instant();
        var persona = personaRepository.findByCode(command.code())
                .orElseGet(() -> personaRepository.save(new Persona(
                        publicIdSequence.nextPersonaPublicId(), command.code(), caller.subject(), now)));
        var nextVersion = versionRepository.highestVersion(persona.getId()) + 1;
        var incumbent = versionRepository
                .findByPersonaIdAndState(persona.getId(), LifecycleState.CONFIRMED)
                .map(PersonaVersion::getVersion)
                .orElse(null);
        if (incumbent != null) {
            // Helix is asked only about a persona nobody confirmed; one confirmed while it answered stands.
            throw new IllegalStateException("%s was confirmed (version %d) while Helix answered; its suggestion is not "
                    .formatted(persona.getPublicId(), incumbent) + "filed.");
        }
        var version = new PersonaVersion(persona, nextVersion, command, null, caller.subject(), now);
        version.suggestedBy(suggestion, changes);
        // Helix's earlier suggestions still pending are its own, answered to an older question: withdrawn, so the
        // console and the agents see one suggestion of Helix's, the newest (10 November 2026).
        for (var earlier : versionRepository.findByPersonaIdOrderByVersionDesc(persona.getId())) {
            if (earlier.suggestedByOutsideAgent() && earlier.getState() == LifecycleState.PROPOSED) {
                earlier.transitionTo(LifecycleState.WITHDRAWN);
                versionRepository.save(earlier);
                auditService.recordAllowed(caller, ACTION_WITHDRAW, AuditService.OBJECT_PERSONA_VERSION,
                        earlier.getId(), persona.getPublicId(), earlier.getVersion(),
                        Map.of("reason", "Helix answered again (" + suggestion.enrichmentRef() + "); its earlier "
                                + "suggestion is withdrawn", "supersededBy", nextVersion,
                                "enrichmentRef", String.valueOf(earlier.getOriginRef())));
            }
        }
        var saved = versionRepository.save(version);
        auditService.recordAllowed(caller, ACTION_PROPOSE, AuditService.OBJECT_PERSONA_VERSION,
                saved.getId(), persona.getPublicId(), nextVersion,
                Map.of("code", persona.getCode(),
                        "actorType", saved.getActorType().name(),
                        "domains", saved.getDomainCodes(),
                        "origin", PersonaVersion.EXTERNAL_AGENT,
                        "enrichmentRef", suggestion.enrichmentRef()));
        return saved;
    }

    /** A person never decides their own proposal (1 November 2026); absent only where no context wires it. */
    private com.isc.edrak.governance.OwnProposals ownProposals;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setOwnProposals(com.isc.edrak.governance.OwnProposals ownProposals) {
        this.ownProposals = ownProposals;
    }

    private void refuseOwn(CallerIdentity caller, String action, PersonaVersion candidate) {
        if (ownProposals != null) {
            ownProposals.refuseOwn(caller, action, AuditService.OBJECT_PERSONA_VERSION, candidate.getId(),
                    candidate.getPersona().getPublicId(), candidate.getVersion(), proposerOf(candidate),
                    candidate.getDomainCodes());
        }
    }

    /**
     * Who proposed the version, as the own-proposal check asks it. Helix's suggestion is Helix's ({@link #HELIX}),
     * whoever's thread filed it: a person is not deciding their own proposal by confirming what an outside agent said
     * of an audience, even when their own agent's session first named the code (owner, 9 November 2026).
     */
    static String proposerOf(PersonaVersion candidate) {
        return candidate.suggestedByOutsideAgent() ? HELIX : candidate.getCreatedBy();
    }

    @Transactional
    public PersonaVersion confirm(String reference, long version, String reason,
                                  CallerIdentity caller) {
        var candidate = requireVersion(reference, version);
        requireValidationAuthority(caller, candidate, ACTION_CONFIRM);
        refuseOwn(caller, ACTION_CONFIRM, candidate);
        return confirmed(candidate, reason, caller, caller.function(), authorityService.authorityLevelOf(caller),
                Map.of("reason", String.valueOf(reason),
                        "basis", com.isc.edrak.pain.ConfirmationBasis.PERSON_AREA_AUTHORITY));
    }

    // ── Helix suggests the persona (owner, 9 November 2026; ADR-103 amendment 1a) ──

    /** Who the own-proposal check takes to have proposed a definition an outside agent suggested. */
    public static final String HELIX = "helix";
    /** The function a confirmation by Labeeb or Nawaar of Helix's suggestion is recorded with: never a person's. */
    public static final String AGENT_ON_HELIX_SUGGESTION = "AGENT_ON_HELIX_SUGGESTION";
    /** The basis such a confirmation's audit row names. */
    public static final String HELIX_SUGGESTION_BASIS = "HELIX_SUGGESTION";
    /** The ruling such a confirmation cites. */
    public static final String OWNER_RULING = "owner, 9 November 2026: a persona Helix suggested may be confirmed by "
            + "Labeeb, Nawaar or a person on the EdrakQi console";
    /** The agents that may confirm Helix's suggestion: Labeeb's class and Nawaar's. */
    public static final Set<AgentClass> CONFIRMING_AGENTS = Set.of(AgentClass.ENTERPRISE_AGENT,
            AgentClass.BUSINESS_AGENT);

    /** {@code edrak.persona.helix-suggests.agents-confirm}: whether Labeeb and Nawaar may confirm Helix's suggestion. */
    private boolean agentsConfirmHelix = true;
    /** Which class EdrakQi assigned an agent (the register decides, never the token); absent: no agent confirms. */
    private ObjectProvider<AgentRoleRegistry> agentRoles;
    /** Tells the held pains a persona was confirmed; absent where no context wires it. */
    private ApplicationEventPublisher events;

    @Autowired(required = false)
    void setAgentsConfirmHelix(@Value("${edrak.persona.helix-suggests.agents-confirm:true}") boolean agentsConfirm) {
        this.agentsConfirmHelix = agentsConfirm;
    }

    @Autowired(required = false)
    void setAgentRoles(ObjectProvider<AgentRoleRegistry> agentRoles) {
        this.agentRoles = agentRoles;
    }

    @Autowired(required = false)
    void setEvents(ApplicationEventPublisher events) {
        this.events = events;
    }

    /** Whether Labeeb and Nawaar may confirm a definition Helix suggested ({@code EDRAK_PERSONA_AGENTS_CONFIRM_HELIX}). */
    public boolean agentsConfirmHelix() {
        return agentsConfirmHelix;
    }

    /**
     * Labeeb or Nawaar confirms a definition Helix suggested (the owner, 9 November 2026: "let Helix suggest the
     * persona, to be confirmed by Labeeb, Nawaar, or the EdrakQi console"). Only Helix's suggestion — the persona's
     * newest version, still PROPOSED, marked EXTERNAL_AGENT, naming at least one area — and only by an agent EdrakQi
     * registered as an ENTERPRISE_AGENT or BUSINESS_AGENT, holding {@code edrak.propose}, while
     * {@code edrak.persona.helix-suggests.agents-confirm} is on. Recorded in the agent's name with the function
     * {@link #AGENT_ON_HELIX_SUGGESTION} at authority 0, citing the {@code ENR-} and the ruling, so it stays distinct
     * from a person's confirmation; a person may still supersede it with a definition of their own. Everything else a
     * confirmation does is as for a person. Every refusal is audited and says why.
     */
    @Transactional
    public PersonaVersion confirmHelixSuggestion(String reference, long version, String reason, CallerIdentity caller) {
        var candidate = requireVersion(reference, version);
        var ref = candidate.getPersona().getPublicId();
        String refused = null;
        var authority = true;
        if (!agentsConfirmHelix) {
            refused = "Labeeb and Nawaar do not confirm Helix's suggestions on this EdrakQi "
                    + "(edrak.persona.helix-suggests.agents-confirm is off); a person confirms it at the console.";
        } else if (caller == null || !caller.isAgent()) {
            refused = "Only Labeeb or Nawaar confirms Helix's suggestion this way; a person confirms a persona at the "
                    + "console.";
        } else if (!caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            refused = "Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE);
        } else if (!CONFIRMING_AGENTS.contains(assignedClass(caller))) {
            refused = "Only an agent EdrakQi registered as ENTERPRISE_AGENT (Labeeb) or BUSINESS_AGENT (Nawaar) "
                    + "confirms Helix's suggestion; this one is " + assignedClass(caller) + ".";
        } else if (!candidate.suggestedByOutsideAgent()) {
            refused = ref + " version " + version + " is not Helix's suggestion: an agent confirms only a definition "
                    + "Helix suggested; a person confirms any other at the console.";
        } else if (candidate.getDomainCodes() == null || candidate.getDomainCodes().isEmpty()) {
            refused = ref + " version " + version + " names no area, so no area's authority stands behind it; a "
                    + "person decides it at the console.";
        } else if (versionRepository.findByPersonaIdAndState(candidate.getPersona().getId(),
                LifecycleState.CONFIRMED).isPresent()) {
            refused = ref + " already has a confirmed definition: Labeeb and Nawaar confirm Helix's suggestion only for "
                    + "a persona nobody has confirmed; replacing a confirmed one is a person's decision, at the console.";
        } else if (candidate.getState() != LifecycleState.PROPOSED) {
            refused = ref + " version " + version + " is " + candidate.getState() + ", not PROPOSED.";
            authority = false;
        } else if (versionRepository.highestVersion(candidate.getPersona().getId()) != version) {
            refused = ref + " version " + version + " is not the persona's newest version: a newer definition stands, "
                    + "and that is the one to decide.";
            authority = false;
        }
        if (refused != null) {
            var detail = new LinkedHashMap<String, Object>();
            detail.put("reason", refused);
            detail.put("basis", HELIX_SUGGESTION_BASIS);
            detail.put("helixSuggestion", candidate.suggestedByOutsideAgent());
            auditService.recordDenied(caller, ACTION_CONFIRM, AuditService.OBJECT_PERSONA_VERSION, candidate.getId(),
                    ref, version, detail);
            if (authority) {
                throw new NotAuthorizedException(refused);
            }
            throw new IllegalStateException(refused);
        }
        var detail = new LinkedHashMap<String, Object>();
        detail.put("reason", String.valueOf(reason));
        detail.put("basis", HELIX_SUGGESTION_BASIS);
        detail.put("enrichmentRef", String.valueOf(candidate.getOriginRef()));
        detail.put("agentId", String.valueOf(caller.agentId()));
        detail.put("ownerRuling", OWNER_RULING);
        var said = reason == null || reason.isBlank()
                ? "The person agreed with Helix's definition."
                : reason.strip();
        return confirmed(candidate, said + " Confirmed on Helix's suggestion (" + candidate.getOriginRef()
                + ") under the owner's ruling of 9 November 2026.", caller, AGENT_ON_HELIX_SUGGESTION, 0, detail);
    }

    private AgentClass assignedClass(CallerIdentity caller) {
        var registry = agentRoles == null ? null : agentRoles.getIfAvailable();
        if (registry == null || caller.agentId() == null) {
            return null;
        }
        return registry.assignedClassOf(caller.agentId()).orElse(null);
    }

    /** PROPOSED → CONFIRMED, the incumbent superseded; the checks of who may are the caller's. */
    private PersonaVersion confirmed(PersonaVersion candidate, String reason, CallerIdentity caller, String function,
                                     int level, Map<String, Object> detail) {
        var version = candidate.getVersion();
        var now = clock.instant();
        var today = LocalDate.ofInstant(now, ZoneOffset.UTC);
        var publicId = candidate.getPersona().getPublicId();

        versionRepository.findByPersonaIdAndState(
                        candidate.getPersona().getId(), LifecycleState.CONFIRMED)
                .ifPresent(previous -> {
                    var supersededFrom = candidate.getEffectiveFrom() == null
                            ? today
                            : candidate.getEffectiveFrom().minusDays(1);
                    previous.markSuperseded(supersededFrom);
                    // ux_persona_confirmed is not deferrable, so the incumbent
                    // stands down in the database before its successor arrives.
                    versionRepository.saveAndFlush(previous);
                    auditService.recordAllowed(caller, ACTION_SUPERSEDE,
                            AuditService.OBJECT_PERSONA_VERSION, previous.getId(), publicId,
                            previous.getVersion(), Map.of("supersededBy", version));
                    recordProjectionEvent(EventType.PERSONA_SUPERSEDED, previous, publicId);
                });

        candidate.transitionTo(LifecycleState.CONFIRMED);
        candidate.recordValidation(caller.subject(), level, now);
        validationRepository.save(new ValidationRecord(
                candidate.getId(), AuditService.OBJECT_PERSONA_VERSION,
                ValidationDecision.APPROVE, reason,
                caller.subject(), function, level,
                now, CorrelationId.current()));
        auditService.recordAllowed(caller, ACTION_CONFIRM, AuditService.OBJECT_PERSONA_VERSION,
                candidate.getId(), publicId, version, detail);
        recordProjectionEvent(EventType.PERSONA_CONFIRMED, candidate, publicId);
        if (events != null) {
            // Heard after this commits: the pains held back for want of this persona are tried again.
            events.publishEvent(new PersonaConfirmed(publicId, candidate.getPersona().getCode(), version));
        }
        return candidate;
    }

    @Transactional
    public PersonaVersion reject(String reference, long version, String reason,
                                 CallerIdentity caller) {
        var candidate = requireVersion(reference, version);
        requireValidationAuthority(caller, candidate, ACTION_REJECT);
        refuseOwn(caller, ACTION_REJECT, candidate);

        var now = clock.instant();
        var publicId = candidate.getPersona().getPublicId();
        candidate.transitionTo(LifecycleState.REJECTED);
        candidate.recordValidation(caller.subject(), authorityService.authorityLevelOf(caller), now);
        validationRepository.save(new ValidationRecord(
                candidate.getId(), AuditService.OBJECT_PERSONA_VERSION,
                ValidationDecision.REJECT, reason,
                caller.subject(), caller.function(), authorityService.authorityLevelOf(caller),
                now, CorrelationId.current()));
        auditService.recordAllowed(caller, ACTION_REJECT, AuditService.OBJECT_PERSONA_VERSION,
                candidate.getId(), publicId, version, Map.of("reason", String.valueOf(reason),
                        "basis", com.isc.edrak.pain.ConfirmationBasis.PERSON_AREA_AUTHORITY));
        recordProjectionEvent(EventType.PERSONA_REJECTED, candidate, publicId);
        return candidate;
    }

    /** How many audiences are waiting on somebody. */
    @Transactional(readOnly = true)
    public int proposedCount() {
        return versionRepository.findByState(LifecycleState.PROPOSED).size();
    }

    /**
     * Audiences awaiting a decision.
     *
     * <p>Until 3 October 2026 nothing listed these. The count existed, so the
     * console could say <em>how many</em> personas were waiting, and no surface
     * could say <em>which</em> — and confirming one requires naming it. An
     * agent could propose an audience from a conversation and no person could
     * then agree to it, which left the experience that named it unconfirmable
     * by construction. The same shape as the gap the persona tool itself
     * closed, one step further along the same loop.
     */
    @Transactional(readOnly = true)
    public List<PersonaVersion> proposedPersonas() {
        return versionRepository.findAllProposed();
    }

    /** Every audience the enterprise currently recognises. */
    public List<PersonaVersion> confirmedPersonas() {
        return versionRepository.findAllConfirmed();
    }

    /** The confirmed definitions behind a list of codes, in code order. */
    @Transactional(readOnly = true)
    public List<PersonaVersion> confirmedByCodes(List<String> codes) {
        if (codes == null || codes.isEmpty()) {
            return List.of();
        }
        return versionRepository.findConfirmedByCodes(codes);
    }

    /**
     * The codes in {@code codes} that no confirmed persona answers to.
     *
     * <p>The whole point of CC-2 in one method. Before this, a persona code was
     * free text and a typo produced an audience served by exactly one
     * experience, forever, with nothing to notice it.
     *
     * <p>Returns them in the order given, deduplicated, so a refusal names the
     * unknown codes the way the caller wrote them.
     */
    /**
     * Codes that name no persona at all, in any lifecycle state.
     *
     * <p>Narrower than {@link #unresolvedCodes} and asked at a different moment.
     * A code naming nothing is a typo, and the agent that wrote it can fix it
     * now — which is why proposing refuses it rather than leaving a reviewer to
     * find it. A code naming a persona somebody is still defining is not a
     * mistake: designing for an audience while its definition is in flight is
     * ordinary work, and only making that design the enterprise's answer has to
     * wait for the definition to be confirmed.
     *
     * <p>Conflating the two would refuse legitimate parallel work in order to
     * catch a spelling error.
     */
    @Transactional(readOnly = true)
    public List<String> unknownCodes(List<String> codes) {
        if (codes == null || codes.isEmpty()) {
            return List.of();
        }
        var requested = new LinkedHashSet<>(codes);
        var missing = new ArrayList<String>();
        requested.stream()
                .filter(code -> personaRepository.findByCode(code).isEmpty())
                .forEach(missing::add);
        return List.copyOf(missing);
    }

    @Transactional(readOnly = true)
    public List<String> unresolvedCodes(List<String> codes) {
        if (codes == null || codes.isEmpty()) {
            return List.of();
        }
        var requested = new LinkedHashSet<>(codes);
        var known = confirmedByCodes(List.copyOf(requested)).stream()
                .map(version -> version.getPersona().getCode())
                .collect(java.util.stream.Collectors.toSet());
        var missing = new ArrayList<String>();
        requested.stream().filter(code -> !known.contains(code)).forEach(missing::add);
        return List.copyOf(missing);
    }

    /**
     * Why a named audience does not resolve, not merely that it does not.
     *
     * <p>{@link #unresolvedCodes} answers one question — which codes have no
     * confirmed version — and three materially different situations collapse
     * into its answer: a code nothing answers to, a definition nobody has
     * decided yet, and a definition somebody decided <em>against</em>.
     *
     * <p>The third is why this exists. {@code REJECTED.allowedTransitions()} is
     * the empty set, so a rejected definition is final and can never be
     * confirmed — and a reader told "confirm them first" is being asked for a
     * transition the lifecycle forbids. The audience itself is still
     * redefinable, because proposing against the same code mints a new version;
     * it is that one version that is dead. Saying which of the three it is lets
     * a person be told what would actually unblock them.
     *
     * @return one entry per code with no confirmed definition, newest state
     *         first-hand; {@code latest} is null when nothing answers to the code
     */
    @Transactional(readOnly = true)
    public List<Unresolved> unresolvedDetail(List<String> codes) {
        return unresolvedCodes(codes).stream()
                .map(code -> new Unresolved(code, personaRepository.findByCode(code)
                        .flatMap(persona -> versionRepository
                                .findByPersonaIdOrderByVersionDesc(persona.getId()).stream()
                                .findFirst())
                        .map(PersonaVersion::getState)
                        .orElse(null)))
                .toList();
    }

    /**
     * A named audience that does not resolve to a confirmed definition.
     *
     * @param latest the state of its newest version, or null when nothing
     *               answers to the code at all
     */
    public record Unresolved(String code, LifecycleState latest) {

        /** Nothing answers to this code: a typo, or an audience never defined. */
        public boolean unknown() {
            return latest == null;
        }

        /** Somebody decided, and said no. Final: a rejected version never becomes confirmed. */
        public boolean refused() {
            return latest == LifecycleState.REJECTED;
        }

        /** A definition exists and nobody has decided it yet. */
        public boolean undecided() {
            return latest == LifecycleState.PROPOSED;
        }
    }

    @Transactional(readOnly = true)
    public Persona require(String reference) {
        return personaRepository.findByPublicId(reference)
                .or(() -> personaRepository.findByCode(reference))
                .orElseThrow(() -> new PersonaNotFoundException(reference));
    }

    @Transactional(readOnly = true)
    public PersonaVersion requireConfirmed(String reference) {
        var persona = require(reference);
        return versionRepository
                .findByPersonaIdAndState(persona.getId(), LifecycleState.CONFIRMED)
                .orElseThrow(() -> new PersonaNotFoundException(
                        "%s (no confirmed version)".formatted(reference)));
    }

    /** Every version of a persona, newest first, so a redefinition is readable. */
    @Transactional(readOnly = true)
    public List<PersonaVersion> history(String reference) {
        return versionRepository.findByPersonaIdOrderByVersionDesc(require(reference).getId());
    }

    private PersonaVersion requireVersion(String reference, long version) {
        var persona = require(reference);
        return versionRepository.findByPersonaIdAndVersion(persona.getId(), version)
                .orElseThrow(() -> new PersonaNotFoundException(reference, version));
    }

    private void recordProjectionEvent(EventType eventType, PersonaVersion version,
                                       String publicId) {
        outboxRecorder.record(eventType, OutboxRecorder.AGGREGATE_PERSONA,
                version.getPersona().getId(), publicId, version.getVersion(),
                Map.of("state", version.getState().name(),
                        "code", version.getPersona().getCode()));
    }

    private void requireValidationAuthority(CallerIdentity caller, PersonaVersion version,
                                            String action) {
        if (authorityService.canValidate(caller, version.getDomainCodes())) {
            return;
        }
        auditService.recordDenied(caller, action, AuditService.OBJECT_PERSONA_VERSION,
                version.getId(), version.getPersona().getPublicId(), version.getVersion(),
                Map.of("function", String.valueOf(caller.function()),
                        "domains", version.getDomainCodes()));
        if (caller.isAgent()) {
            throw new NotAuthorizedException(
                    "Agent callers may propose a persona but never confirm one "
                            + "(agent-write-mode is PROPOSE_ONLY).");
        }
        throw new NotAuthorizedException(
                "Function %s holds no validation authority over domains %s."
                        .formatted(caller.function(), version.getDomainCodes()));
    }
}
