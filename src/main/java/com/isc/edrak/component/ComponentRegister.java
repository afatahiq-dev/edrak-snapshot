package com.isc.edrak.component;

import com.isc.edrak.common.Classification;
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
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.governance.ValidationDecision;
import com.isc.edrak.governance.ValidationRecord;
import com.isc.edrak.governance.ValidationRecordRepository;
import com.isc.edrak.observability.CorrelationId;
import com.isc.edrak.outbox.EventType;
import com.isc.edrak.outbox.OutboxRecorder;
import com.isc.edrak.provenance.CitationService;
import com.isc.edrak.provenance.ObjectSourceRef;
import com.isc.edrak.security.CallerIdentity;
import org.hibernate.Hibernate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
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
 * The component register: the one place components and their COMPOSES edges
 * are written and read (BAIP-001 §5.1; D-2, decided by Architecture on
 * 14 October 2026; ADR-059).
 *
 * <p>The contract, which is the Pain register's applied to a component:
 * <ul>
 *   <li><strong>Identity.</strong> A component is its domain plus its name in
 *       the citation matcher's normal form. Proposing finds the live component
 *       holding that identity before it mints another; concurrent proposals
 *       of one identity serialise on an advisory lock, so two sessions naming
 *       "Terminal logistics" at once still make one component.</li>
 *   <li><strong>Who proposes.</strong> EdrakQi, on the record of a directed
 *       session, under the business agent's identity and propose scope, after
 *       the expert agreed to record something said in the component
 *       ({@link #proposeFromSession}). Its citations are the expert's own
 *       turns, matched when the session is sealed, like every other proposal
 *       of the session, so consent withdrawal notes them exactly as it notes
 *       the session's experiences (BAIP-001 §12.4, D-6).</li>
 *   <li><strong>Governance.</strong> Confirming and rejecting need a person,
 *       {@code edrak.validate} and validate authority over the component's
 *       domain; a COMPOSES edge needs authority over the component's domain
 *       and every domain of the experience, and a confirmed component. Agents
 *       never decide, whatever they hold. Every act writes an audit row, a
 *       validation record and an outbox event in its transaction.</li>
 *   <li><strong>Evidence.</strong> A confirmation over quotes no sealed
 *       statement holds yet is refused unless the person presses again
 *       ({@code acceptUnresolvedEvidence}), as an experience's is, and the
 *       crossing is on the record.</li>
 *   <li><strong>Clearance.</strong> A component whose current wording is above
 *       the caller's clearance is not found, not forbidden; proposals are seen
 *       only by callers who may read proposals.</li>
 * </ul>
 */
@Service
public class ComponentRegister {

    public static final String OBJECT_COMPONENT_VERSION = "COMPONENT_VERSION";
    public static final String OBJECT_COMPONENT_COMPOSITION = "COMPONENT_COMPOSITION";

    public static final String ACTION_PROPOSED = "COMPONENT_PROPOSED";
    public static final String ACTION_CONFIRMED = "COMPONENT_CONFIRMED";
    public static final String ACTION_SUPERSEDED = "COMPONENT_SUPERSEDED";
    public static final String ACTION_REJECTED = "COMPONENT_REJECTED";
    public static final String ACTION_ARCHIVED = "COMPONENT_ARCHIVED";
    public static final String ACTION_COMPOSITION_PROPOSED = "COMPONENT_COMPOSITION_PROPOSED";
    public static final String ACTION_COMPOSITION_CONFIRMED = "COMPONENT_COMPOSITION_CONFIRMED";
    public static final String ACTION_COMPOSITION_REJECTED = "COMPONENT_COMPOSITION_REJECTED";
    public static final String ACTION_READ = "COMPONENT_READ";
    public static final String ACTION_LIST_READ = "COMPONENTS_READ";

    private static final EnumSet<ComponentCompositionState> LIVE =
            EnumSet.of(ComponentCompositionState.PROPOSED, ComponentCompositionState.CONFIRMED);

    /**
     * What a directed session asks to be put on the record about one component
     * of its map, after the expert agreed to record an experience in it.
     *
     * @param knownRef          the map's {@code COMP-} ref for the component, when it already has one
     * @param quotes            the expert's verbatim words that evidence the component (this session's turns)
     * @param experienceRef     the experience the expert agreed to record in it, which the component COMPOSES
     * @param experienceQuotes  the words the expert agreed to record about that experience
     */
    public record SessionProposal(String domainCode, String name, String boundary, String ownerFunction,
                                  List<String> people, Classification classification, String sessionPublicId,
                                  String knownRef, List<String> quotes, List<String> turns, String experienceRef,
                                  List<String> experienceQuotes, List<String> experienceTurns) {
    }

    /**
     * What was put on the record.
     *
     * @param created            whether a new component was minted (false: an existing one was found)
     * @param composition        the COMPOSES edge's state, or null when no experience was named
     * @param compositionCreated whether that edge was proposed now (false: a live one already joined them)
     */
    public record Proposed(String ref, long version, String standing, boolean created, String composition,
                           boolean compositionCreated) {
    }

    private final ComponentRepository componentRepository;
    private final ComponentVersionRepository versionRepository;
    private final ComponentCompositionRepository compositionRepository;
    private final ExperienceRepository experienceRepository;
    private final ExperienceVersionRepository experienceVersionRepository;
    private final ValidationRecordRepository validationRepository;
    private final AuthorityService authorityService;
    private final DomainGuard domainGuard;
    private final CitationService citations;
    private final AuditService auditService;
    private final OutboxRecorder outboxRecorder;
    private final PublicIdSequence publicIds;
    private final Clock clock;

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    public ComponentRegister(ComponentRepository componentRepository, ComponentVersionRepository versionRepository,
                             ComponentCompositionRepository compositionRepository,
                             ExperienceRepository experienceRepository,
                             ExperienceVersionRepository experienceVersionRepository,
                             ValidationRecordRepository validationRepository, AuthorityService authorityService,
                             DomainGuard domainGuard, CitationService citations, AuditService auditService,
                             OutboxRecorder outboxRecorder, PublicIdSequence publicIds, Clock clock) {
        this.componentRepository = componentRepository;
        this.versionRepository = versionRepository;
        this.compositionRepository = compositionRepository;
        this.experienceRepository = experienceRepository;
        this.experienceVersionRepository = experienceVersionRepository;
        this.validationRepository = validationRepository;
        this.authorityService = authorityService;
        this.domainGuard = domainGuard;
        this.citations = citations;
        this.auditService = auditService;
        this.outboxRecorder = outboxRecorder;
        this.publicIds = publicIds;
        this.clock = clock;
    }

    /** The identity's normal form: the verbatim-quote matcher's, so names compare as quotes do. */
    public static String normalise(String name) {
        return name == null ? "" : CitationService.normalise(name);
    }

    // =========================================================================
    // writes
    // =========================================================================

    /**
     * Puts one component of a directed session's map on the record, and the
     * COMPOSES edge to the experience the expert agreed to record in it.
     * Finds the live component holding the identity (the map's own ref first)
     * before minting one; proposes the edge unless a live one already joins
     * them. The caller has already checked consent and checks it again after.
     */
    @Transactional
    public Proposed proposeFromSession(SessionProposal p, CallerIdentity agent) {
        requireProposeScope(agent, p.knownRef());
        if (p.sessionPublicId() == null || p.sessionPublicId().isBlank()) {
            throw new IllegalArgumentException("A component is proposed from a directed session; name it.");
        }
        var domain = p.domainCode() == null ? "" : p.domainCode().strip().toLowerCase(Locale.ROOT);
        var name = p.name() == null ? "" : p.name().strip();
        var normalized = normalise(name);
        if (domain.isBlank() || normalized.isBlank()) {
            throw new IllegalArgumentException(
                    "A component needs its domain and a name: together they are what makes it this component.");
        }
        domainGuard.requireGoverned(List.of(domain));
        // One identity at a time: a second session naming the same component
        // concurrently waits here and then finds the first one's.
        entityManager.createNativeQuery("select count(*) from (select pg_advisory_xact_lock(hashtext(:key))) l")
                .setParameter("key", "component:" + domain + ":" + normalized).getSingleResult();

        var now = clock.instant();
        var known = Optional.ofNullable(p.knownRef()).filter(r -> !r.isBlank())
                .flatMap(r -> componentRepository.findByPublicId(r.strip()))
                .filter(c -> !c.isArchived() && c.getDomainCode().equals(domain));
        var component = known.or(() -> componentRepository.findLive(domain, normalized)).orElse(null);
        var created = component == null;
        ComponentVersion current;
        if (created) {
            component = componentRepository.save(new Component(publicIds.nextComponentPublicId(), domain, normalized,
                    agent.subject(), now));
            current = persistProposal(component, 1L, null, name, p, agent, now);
        } else {
            current = current(versionRepository.findByComponentIdOrderByVersionDesc(component.getId()));
        }

        String compositionState = null;
        var compositionCreated = false;
        if (p.experienceRef() != null && !p.experienceRef().isBlank()) {
            var experience = experienceRepository.findByPublicId(p.experienceRef().strip())
                    .orElseThrow(() -> new ExperienceNotFoundException(p.experienceRef()));
            var live = compositionRepository.findInStates(component.getId(), experience.getId(), LIVE);
            if (live.isPresent()) {
                compositionState = live.get().getState().name();
            } else {
                var composition = proposeComposition(component, experience, p, agent, now);
                compositionState = composition.getState().name();
                compositionCreated = true;
            }
        }
        return new Proposed(component.getPublicId(), current.getVersion(), current.getState().name(), created,
                compositionState, compositionCreated);
    }

    /** PROPOSED → CONFIRMED; the previous CONFIRMED wording, if any, is SUPERSEDED. */
    @Transactional
    public ComponentVersion confirm(String ref, long version, String reason, boolean acceptUnresolvedEvidence,
                                    CallerIdentity caller) {
        var candidate = requireVisibleVersion(ref, version, caller);
        var component = lock(candidate.getComponent());
        requireDecider(caller, ACTION_CONFIRMED, OBJECT_COMPONENT_VERSION, candidate.getId(), component.getPublicId(),
                version, List.of(component.getDomainCode()));
        requireLive(component);
        if (candidate.getState() != LifecycleState.PROPOSED) {
            throw new IllegalStateException("%s version %d is %s, not PROPOSED."
                    .formatted(component.getPublicId(), version, candidate.getState()));
        }
        var crossed = requireResolvedEvidence(OBJECT_COMPONENT_VERSION, candidate.getId(), component.getPublicId(),
                version, acceptUnresolvedEvidence, caller, ACTION_CONFIRMED, reason);
        var now = clock.instant();
        var level = authorityService.authorityLevelOf(caller);
        var detail = new HashMap<String, Object>();
        detail.put("reason", String.valueOf(reason));
        detail.put("domainCode", component.getDomainCode());
        if (crossed > 0) {
            detail.put("acceptedUnresolvedEvidence", crossed);
        }
        versionRepository.findByComponentIdAndState(component.getId(), LifecycleState.CONFIRMED).ifPresent(previous -> {
            previous.transitionTo(LifecycleState.SUPERSEDED);
            // ux_component_confirmed is not deferrable: the incumbent stands down first.
            versionRepository.saveAndFlush(previous);
            validationRepository.save(new ValidationRecord(previous.getId(), OBJECT_COMPONENT_VERSION,
                    ValidationDecision.SUPERSEDE, "Superseded by version %d.".formatted(version),
                    caller.subject(), caller.function(), level, now, CorrelationId.current()));
            auditService.recordAllowed(caller, ACTION_SUPERSEDED, OBJECT_COMPONENT_VERSION, previous.getId(),
                    component.getPublicId(), previous.getVersion(), Map.of("supersededBy", version));
            event(EventType.COMPONENT_SUPERSEDED, previous);
            detail.put("supersededVersion", previous.getVersion());
        });
        candidate.transitionTo(LifecycleState.CONFIRMED);
        candidate.recordValidation(caller.subject(), now);
        validationRepository.save(new ValidationRecord(candidate.getId(), OBJECT_COMPONENT_VERSION,
                ValidationDecision.APPROVE, reason, caller.subject(), caller.function(), level, now,
                CorrelationId.current()));
        auditService.recordAllowed(caller, ACTION_CONFIRMED, OBJECT_COMPONENT_VERSION, candidate.getId(),
                component.getPublicId(), version, detail);
        event(EventType.COMPONENT_CONFIRMED, candidate);
        return initialized(candidate);
    }

    /**
     * PROPOSED → REJECTED, with a reason. When nothing of the component is left
     * standing (no confirmed wording), it is retired: archived with the
     * rejection as the reason, so it no longer holds its name, and its pending
     * COMPOSES edges are rejected with it.
     */
    @Transactional
    public ComponentVersion reject(String ref, long version, String reason, CallerIdentity caller) {
        requireReason(reason, "Rejecting a component");
        var candidate = requireVisibleVersion(ref, version, caller);
        var component = lock(candidate.getComponent());
        requireDecider(caller, ACTION_REJECTED, OBJECT_COMPONENT_VERSION, candidate.getId(), component.getPublicId(),
                version, List.of(component.getDomainCode()));
        if (candidate.getState() != LifecycleState.PROPOSED) {
            throw new IllegalStateException("%s version %d is %s, not PROPOSED."
                    .formatted(component.getPublicId(), version, candidate.getState()));
        }
        var now = clock.instant();
        candidate.recordRejection(caller.subject(), now, reason);
        validationRepository.save(new ValidationRecord(candidate.getId(), OBJECT_COMPONENT_VERSION,
                ValidationDecision.REJECT, reason, caller.subject(), caller.function(),
                authorityService.authorityLevelOf(caller), now, CorrelationId.current()));
        var standing = versionRepository.findByComponentIdOrderByVersionDesc(component.getId()).stream()
                .anyMatch(v -> v.getState() == LifecycleState.CONFIRMED || v.getState() == LifecycleState.PROPOSED);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("reason", reason);
        if (!standing && !component.isArchived()) {
            component.recordArchive(caller.subject(), now, "Rejected: " + reason);
            var rejectedEdges = new ArrayList<String>();
            for (var edge : compositionRepository.findByComponent(component.getId())) {
                if (edge.getState() == ComponentCompositionState.PROPOSED) {
                    decideEdge(edge, ComponentCompositionState.REJECTED, caller, now,
                            "Its component %s was rejected: %s".formatted(component.getPublicId(), reason));
                    rejectedEdges.add(edge.getExperiencePublicId());
                }
            }
            detail.put("retired", true);
            detail.put("rejectedCompositions", rejectedEdges);
        }
        auditService.recordAllowed(caller, ACTION_REJECTED, OBJECT_COMPONENT_VERSION, candidate.getId(),
                component.getPublicId(), version, detail);
        event(EventType.COMPONENT_REJECTED, candidate);
        return initialized(candidate);
    }

    /** A COMPOSES edge PROPOSED → CONFIRMED, once its component is confirmed. */
    @Transactional
    public ComponentComposition confirmComposition(String ref, String experienceRef, String reason,
                                                   boolean acceptUnresolvedEvidence, CallerIdentity caller) {
        var edge = requireVisibleEdge(ref, experienceRef, caller);
        var component = lock(edge.getComponent());
        requireDecider(caller, ACTION_COMPOSITION_CONFIRMED, OBJECT_COMPONENT_COMPOSITION, edge.getId(),
                component.getPublicId(), null, edge.getAffectedAreaCodes());
        if (edge.getState() != ComponentCompositionState.PROPOSED) {
            throw new IllegalStateException("The composition of %s in %s is %s, not PROPOSED."
                    .formatted(edge.getExperiencePublicId(), component.getPublicId(), edge.getState()));
        }
        if (versionRepository.findByComponentIdAndState(component.getId(), LifecycleState.CONFIRMED).isEmpty()) {
            throw new RefusedException("COMPONENT_NOT_CONFIRMED", 409, component.getPublicId() + " is not confirmed; "
                    + "an experience is confirmed as lived in a component only once the component itself is.",
                    "Confirm " + component.getPublicId() + " first, or reject this composition.");
        }
        var crossed = requireResolvedEvidence(OBJECT_COMPONENT_COMPOSITION, edge.getId(), component.getPublicId(),
                null, acceptUnresolvedEvidence, caller, ACTION_COMPOSITION_CONFIRMED, reason);
        decideEdge(edge, ComponentCompositionState.CONFIRMED, caller, clock.instant(), reason,
                crossed > 0 ? Map.of("acceptedUnresolvedEvidence", crossed) : Map.of());
        return initialized(edge);
    }

    /** A COMPOSES edge PROPOSED → REJECTED, with a reason. */
    @Transactional
    public ComponentComposition rejectComposition(String ref, String experienceRef, String reason,
                                                  CallerIdentity caller) {
        requireReason(reason, "Rejecting a composition");
        var edge = requireVisibleEdge(ref, experienceRef, caller);
        var component = lock(edge.getComponent());
        requireDecider(caller, ACTION_COMPOSITION_REJECTED, OBJECT_COMPONENT_COMPOSITION, edge.getId(),
                component.getPublicId(), null, edge.getAffectedAreaCodes());
        if (edge.getState() != ComponentCompositionState.PROPOSED) {
            throw new IllegalStateException("The composition of %s in %s is %s, not PROPOSED."
                    .formatted(edge.getExperiencePublicId(), component.getPublicId(), edge.getState()));
        }
        decideEdge(edge, ComponentCompositionState.REJECTED, caller, clock.instant(), reason);
        return initialized(edge);
    }

    // =========================================================================
    // reads
    // =========================================================================

    /** The version a reader sees: the CONFIRMED one, else the latest. */
    @Transactional(readOnly = true)
    public ComponentVersion require(String ref, CallerIdentity caller) {
        var component = requireVisibleComponent(ref, caller);
        var visible = visibleVersions(component, caller);
        var chosen = visible.stream().filter(v -> v.getState() == LifecycleState.CONFIRMED).findFirst()
                .orElse(visible.getFirst());
        auditService.recordRead(caller, ACTION_READ, OBJECT_COMPONENT_VERSION, chosen.getId(),
                component.getPublicId(), chosen.getVersion(), Map.of("state", chosen.getState().name()));
        return initialized(chosen);
    }

    /** Every version of a component the caller may read, newest first. */
    @Transactional(readOnly = true)
    public List<ComponentVersion> versions(String ref, CallerIdentity caller) {
        var component = requireVisibleComponent(ref, caller);
        var visible = visibleVersions(component, caller);
        visible.forEach(this::initialized);
        return visible;
    }

    /** The component's COMPOSES edges the caller may see (proposed ones only to readers of proposals), oldest first. */
    @Transactional(readOnly = true)
    public List<ComponentComposition> compositions(String ref, CallerIdentity caller) {
        var component = requireVisibleComponent(ref, caller);
        var out = new ArrayList<ComponentComposition>();
        for (var edge : compositionRepository.findByComponent(component.getId())) {
            if (edge.getState() == ComponentCompositionState.PROPOSED && !caller.mayReadProposals()) {
                continue;
            }
            if (experienceEnd(edge.getExperience()).map(v -> caller.mayRead(v.getClassification())).orElse(false)) {
                out.add(initialized(edge));
            }
        }
        return out;
    }

    /**
     * Components whose current wording is in {@code state} (CONFIRMED by
     * default), optionally in one domain, by domain then name,
     * clearance-filtered. PROPOSED lists only what the caller could decide.
     */
    @Transactional(readOnly = true)
    public List<ComponentVersion> list(LifecycleState state, String domainCode, CallerIdentity caller) {
        var wanted = state == null ? LifecycleState.CONFIRMED : state;
        var domain = domainCode == null || domainCode.isBlank() ? null : domainCode.strip().toLowerCase(Locale.ROOT);
        var out = new ArrayList<ComponentVersion>();
        if (wanted == LifecycleState.PROPOSED && (!caller.mayReadProposals() || caller.isAgent())) {
            return out;
        }
        var decidable = new HashMap<String, Boolean>();
        for (var v : versionRepository.findAllInState(wanted)) {
            var c = v.getComponent();
            if (domain != null && !domain.equals(c.getDomainCode())) {
                continue;
            }
            if (!caller.mayRead(v.getClassification())) {
                continue;
            }
            if (wanted == LifecycleState.PROPOSED && !decidable.computeIfAbsent(c.getDomainCode(),
                    d -> authorityService.canValidate(caller, List.of(d)))) {
                continue;
            }
            out.add(initialized(v));
        }
        auditService.recordRead(caller, ACTION_LIST_READ, OBJECT_COMPONENT_VERSION, null, null, null,
                Map.of("state", wanted.name(), "domain", domain == null ? "" : domain, "returned", out.size()));
        return out;
    }

    /** What waits for the caller's decision: proposed wordings, and proposed edges of confirmed components. */
    @Transactional(readOnly = true)
    public List<ComponentVersion> listForReview(CallerIdentity caller) {
        return list(LifecycleState.PROPOSED, null, caller);
    }

    /** Proposed COMPOSES edges of confirmed components the caller could decide: the other half of the review. */
    @Transactional(readOnly = true)
    public List<ComponentComposition> compositionsForReview(CallerIdentity caller) {
        var out = new ArrayList<ComponentComposition>();
        if (!caller.mayReadProposals() || caller.isAgent()) {
            return out;
        }
        for (var v : versionRepository.findAllInState(LifecycleState.CONFIRMED)) {
            if (!caller.mayRead(v.getClassification())) {
                continue;
            }
            for (var edge : compositionRepository.findByComponent(v.getComponent().getId())) {
                if (edge.getState() == ComponentCompositionState.PROPOSED
                        && authorityService.canValidate(caller, edge.getAffectedAreaCodes())) {
                    out.add(initialized(edge));
                }
            }
        }
        return out;
    }

    // =========================================================================
    // helpers: writes
    // =========================================================================

    private ComponentVersion persistProposal(Component component, long version, Long supersedes, String name,
                                             SessionProposal p, CallerIdentity agent, Instant now) {
        var people = p.people() == null ? List.<String>of()
                : p.people().stream().filter(x -> x != null && !x.isBlank()).map(String::strip).distinct().toList();
        var candidate = versionRepository.save(new ComponentVersion(component, version, name, blankToNull(p.boundary()),
                blankToNull(p.ownerFunction()), people,
                p.classification() == null ? Classification.INTERNAL : p.classification(), supersedes,
                ComponentOrigin.DIRECTED_SESSION, p.sessionPublicId(), agent.subject(), now));
        citations.cite(OBJECT_COMPONENT_VERSION, candidate.getId(), component.getPublicId(), version, List.of(),
                p.quotes(), agent);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("domainCode", component.getDomainCode());
        detail.put("name", name);
        detail.put("classification", candidate.getClassification().name());
        detail.put("origin", ComponentOrigin.DIRECTED_SESSION.name());
        detail.put("originRef", p.sessionPublicId());
        detail.put("evidence", p.turns() == null ? List.of() : p.turns());
        detail.put("contentHash", candidate.getContentHash());
        auditService.recordAllowed(agent, ACTION_PROPOSED, OBJECT_COMPONENT_VERSION, candidate.getId(),
                component.getPublicId(), version, detail);
        event(EventType.COMPONENT_PROPOSED, candidate);
        return candidate;
    }

    private ComponentComposition proposeComposition(Component component, Experience experience, SessionProposal p,
                                                    CallerIdentity agent, Instant now) {
        var experienceVersion = experienceEnd(experience)
                .filter(v -> v.getState() == LifecycleState.CONFIRMED || v.getState() == LifecycleState.PROPOSED)
                .orElseThrow(() -> new IllegalStateException(
                        "%s has no confirmed or proposed version; a component composes a live experience."
                                .formatted(experience.getPublicId())));
        var areas = new LinkedHashSet<String>();
        areas.add(component.getDomainCode());
        areas.addAll(experienceVersion.getDomainCodes());
        var evidence = new LinkedHashMap<String, Object>();
        evidence.put("quotes", p.experienceQuotes() == null ? List.of() : p.experienceQuotes());
        evidence.put("turns", p.experienceTurns() == null ? List.of() : p.experienceTurns());
        var edge = compositionRepository.save(new ComponentComposition(component, experience, evidence,
                List.copyOf(areas), ComponentOrigin.DIRECTED_SESSION, p.sessionPublicId(), agent.subject(), now));
        citations.cite(OBJECT_COMPONENT_COMPOSITION, edge.getId(), component.getPublicId(), null, List.of(),
                p.experienceQuotes(), agent);
        auditService.recordAllowed(agent, ACTION_COMPOSITION_PROPOSED, OBJECT_COMPONENT_COMPOSITION, edge.getId(),
                component.getPublicId(), null, Map.of("experience", experience.getPublicId(),
                        "affectedAreaCodes", List.copyOf(areas), "originRef", p.sessionPublicId()));
        edgeEvent(EventType.COMPONENT_COMPOSITION_PROPOSED, edge);
        return edge;
    }

    private void decideEdge(ComponentComposition edge, ComponentCompositionState to, CallerIdentity caller,
                            Instant now, String reason) {
        decideEdge(edge, to, caller, now, reason, Map.of());
    }

    private void decideEdge(ComponentComposition edge, ComponentCompositionState to, CallerIdentity caller,
                            Instant now, String reason, Map<String, Object> extra) {
        edge.decide(to, caller.subject(), now, reason);
        var decision = to == ComponentCompositionState.CONFIRMED ? ValidationDecision.APPROVE
                : to == ComponentCompositionState.ARCHIVED ? ValidationDecision.ARCHIVE : ValidationDecision.REJECT;
        validationRepository.save(new ValidationRecord(edge.getId(), OBJECT_COMPONENT_COMPOSITION, decision, reason,
                caller.subject(), caller.function(), authorityService.authorityLevelOf(caller), now,
                CorrelationId.current()));
        var action = to == ComponentCompositionState.CONFIRMED ? ACTION_COMPOSITION_CONFIRMED : ACTION_COMPOSITION_REJECTED;
        var detail = new LinkedHashMap<String, Object>();
        detail.put("experience", edge.getExperiencePublicId());
        detail.put("state", to.name());
        detail.put("reason", String.valueOf(reason));
        detail.putAll(extra);
        auditService.recordAllowed(caller, action, OBJECT_COMPONENT_COMPOSITION, edge.getId(),
                edge.getComponent().getPublicId(), null, detail);
        edgeEvent(switch (to) {
            case CONFIRMED -> EventType.COMPONENT_COMPOSITION_CONFIRMED;
            case ARCHIVED -> EventType.COMPONENT_COMPOSITION_ARCHIVED;
            default -> EventType.COMPONENT_COMPOSITION_REJECTED;
        }, edge);
    }

    private void event(EventType type, ComponentVersion v) {
        outboxRecorder.record(type, OutboxRecorder.AGGREGATE_COMPONENT, v.getComponent().getId(),
                v.getComponent().getPublicId(), v.getVersion(), Map.of("state", v.getState().name(),
                        "domainCode", v.getComponent().getDomainCode(), "contentHash", v.getContentHash()));
    }

    /** A composition's event names its component as the aggregate, so the component is redrawn with its edges. */
    private void edgeEvent(EventType type, ComponentComposition edge) {
        outboxRecorder.record(type, OutboxRecorder.AGGREGATE_COMPONENT, edge.getComponent().getId(),
                edge.getComponent().getPublicId(), null, Map.of("state", edge.getState().name(),
                        "relationType", "COMPOSES", "experience", edge.getExperiencePublicId()));
    }

    // =========================================================================
    // helpers: authority and evidence
    // =========================================================================

    private void requireProposeScope(CallerIdentity caller, String ref) {
        if (caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            return;
        }
        auditService.recordDenied(caller, ACTION_PROPOSED, OBJECT_COMPONENT_VERSION, null, ref, null,
                Map.of("reason", "missing scope " + CallerIdentity.SCOPE_PROPOSE));
        throw new NotAuthorizedException("Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE));
    }

    /** A person, edrak.validate, and authority over every one of {@code areas}. */
    private void requireDecider(CallerIdentity caller, String action, String objectType, UUID objectId, String ref,
                                Long version, List<String> areas) {
        String refusal = null;
        if (caller.isAgent()) {
            refusal = "An agent may propose a component but never confirm or reject one, or its compositions.";
        } else if (!caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            refusal = "Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_VALIDATE);
        } else if (!authorityService.canValidate(caller, areas)) {
            refusal = "Function %s holds no validation authority over %s.".formatted(caller.function(), areas);
        }
        if (refusal == null) {
            return;
        }
        auditService.recordDenied(caller, action, objectType, objectId, ref, version,
                Map.of("function", String.valueOf(caller.function()), "actorType", caller.actorType().name(),
                        "areas", areas));
        throw new NotAuthorizedException(refusal);
    }

    /**
     * The citation gate's two presses (ADR-036, as an experience's
     * confirmation has it): quotes no sealed statement holds yet refuse the
     * act, unless the person presses again. Returns how many were crossed.
     */
    private int requireResolvedEvidence(String objectType, UUID objectId, String ref, Long version, boolean accept,
                                        CallerIdentity caller, String action, String reason) {
        var unresolved = citations.unresolvedFor(objectType, objectId).stream()
                .map(ObjectSourceRef::getQuote).filter(java.util.Objects::nonNull).toList();
        if (unresolved.isEmpty()) {
            return 0;
        }
        if (!accept) {
            auditService.recordDenied(caller, action, objectType, objectId, ref, version,
                    Map.of("reason", "evidence does not resolve", "unresolvedQuotes", unresolved.size()));
            throw new RefusedException("EVIDENCE_UNRESOLVED", 409, unresolved.size() + " quote(s) of " + ref
                    + " are not yet bound to a sealed statement (usually the session they came from is not sealed); "
                    + "confirming over them takes acceptUnresolvedEvidence, and the crossing is on the record.",
                    "Seal the session first, or confirm again with acceptUnresolvedEvidence if you know the words stand.");
        }
        // The second press is recorded with why it was pressed (ADR-036 amendment 2).
        com.isc.edrak.provenance.EvidenceOverride.requireReason(reason, unresolved.size(), auditService, caller,
                action, objectType, objectId, ref, version);
        return unresolved.size();
    }

    private static void requireReason(String reason, String act) {
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException(act + " needs a reason.");
        }
    }

    private static void requireLive(Component component) {
        if (component.isArchived()) {
            throw new IllegalStateException("%s is retired: %s".formatted(component.getPublicId(),
                    component.getArchiveReason()));
        }
    }

    /** Locks the component's row and re-reads it, so racing deciders serialise and the loser is refused. */
    private Component lock(Component component) {
        entityManager.refresh(component, jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
        return component;
    }

    // =========================================================================
    // helpers: visibility
    // =========================================================================

    private static boolean versionVisible(ComponentVersion v, CallerIdentity caller) {
        return caller.mayRead(v.getClassification())
                && (v.getState() != LifecycleState.PROPOSED || caller.mayReadProposals());
    }

    /** CONFIRMED, else the latest. {@code all} is newest first and never empty. */
    private static ComponentVersion current(List<ComponentVersion> all) {
        return all.stream().filter(v -> v.getState() == LifecycleState.CONFIRMED).findFirst()
                .orElse(all.getFirst());
    }

    private boolean isVisible(Component component, CallerIdentity caller) {
        var all = versionRepository.findByComponentIdOrderByVersionDesc(component.getId());
        return !all.isEmpty() && caller.mayRead(current(all).getClassification())
                && all.stream().anyMatch(v -> versionVisible(v, caller));
    }

    private List<ComponentVersion> visibleVersions(Component component, CallerIdentity caller) {
        return versionRepository.findByComponentIdOrderByVersionDesc(component.getId()).stream()
                .filter(v -> versionVisible(v, caller)).toList();
    }

    private Component requireVisibleComponent(String ref, CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_READ)) {
            throw new NotAuthorizedException("Reading components takes the %s scope.".formatted(CallerIdentity.SCOPE_READ));
        }
        return Optional.ofNullable(ref).filter(r -> !r.isBlank())
                .flatMap(r -> componentRepository.findByPublicId(r.strip()))
                .filter(c -> isVisible(c, caller))
                .orElseThrow(() -> new ComponentNotFoundException(ref));
    }

    private ComponentVersion requireVisibleVersion(String ref, long version, CallerIdentity caller) {
        var component = requireVisibleComponent(ref, caller);
        return versionRepository.findByComponentIdAndVersion(component.getId(), version)
                .filter(v -> versionVisible(v, caller))
                .orElseThrow(() -> new ComponentNotFoundException(ref, version));
    }

    private ComponentComposition requireVisibleEdge(String ref, String experienceRef, CallerIdentity caller) {
        var component = requireVisibleComponent(ref, caller);
        var experience = experienceRepository.findByPublicId(experienceRef == null ? "" : experienceRef.strip())
                .orElseThrow(() -> new ComponentNotFoundException(ref + " → " + experienceRef));
        return compositionRepository.findInStates(component.getId(), experience.getId(), LIVE)
                .filter(e -> e.getState() != ComponentCompositionState.PROPOSED || caller.mayReadProposals())
                .filter(e -> experienceEnd(experience).map(v -> caller.mayRead(v.getClassification())).orElse(false))
                .orElseThrow(() -> new ComponentNotFoundException(ref + " → " + experienceRef));
    }

    /** The experience version that stands for it: CONFIRMED, else the latest. */
    private Optional<ExperienceVersion> experienceEnd(Experience experience) {
        return experienceVersionRepository.findByExperienceIdAndState(experience.getId(), LifecycleState.CONFIRMED)
                .or(() -> {
                    var all = experienceVersionRepository.findByExperienceIdOrderByVersionAsc(experience.getId());
                    return all.isEmpty() ? Optional.empty() : Optional.of(all.getLast());
                });
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    // detach-safe results (open-in-view is off)

    private ComponentVersion initialized(ComponentVersion v) {
        Hibernate.initialize(v.getComponent());
        return v;
    }

    private ComponentComposition initialized(ComponentComposition edge) {
        Hibernate.initialize(edge.getComponent());
        Hibernate.initialize(edge.getExperience());
        return edge;
    }
}
