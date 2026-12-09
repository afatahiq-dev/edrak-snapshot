package com.isc.edrak.review;

import com.isc.edrak.common.Classification;
import com.isc.edrak.experience.ExperienceLifecycleService;
import com.isc.edrak.experience.ExperienceNotFoundException;
import com.isc.edrak.experience.ExperienceVersionRepository;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A build request after the builder acknowledged it (ADR-089, owner, 26 October 2026: "make EdrakQi guarantee
 * delivery of the full experience on ISC's capabilities"):
 *
 * <pre>
 *  ACKNOWLEDGED ──report BUILDING──▶ BUILDING ──report BUILT, with evidence──▶ BUILT ──a person accepts──▶ LIVE
 *    (builder, edrak.report_build)                (builder)                          (REST, never an agent)
 * </pre>
 *
 * <p>The builder (the agent the request was addressed to, with its propose scope) reports only forward: BUILDING from
 * ACKNOWLEDGED, BUILT from ACKNOWLEDGED, BUILDING or BUILT (a later delivery replaces the evidence, and the audit
 * keeps each). BUILT carries the evidence: where it runs (a URL or an app id), the version, and what was built for
 * every step of the blueprint the request carried. LIVE is a person's act: a person with authority over the
 * experience's areas accepts the build into service. A delivered build moves the opportunity resting on it to BUILT
 * ({@link Built}); WITHDRAWN stays possible until LIVE ({@link BuildHandoverService#withdraw}).
 *
 * <p>A run of the delivered build is an episode linked to it ({@link #linkEpisode}).
 */
@Service
public class BuildDeliveryService {

    public static final String ACTION_BUILDING = "BUILD_REPORTED_BUILDING";
    public static final String ACTION_BUILT = "BUILD_REPORTED_BUILT";
    public static final String ACTION_LIVE = "BUILD_ACCEPTED_LIVE";
    public static final String ACTION_EPISODE_LINKED = "BUILD_EPISODE_LINKED";
    public static final String ACTION_ACKNOWLEDGED = "BUILD_ACKNOWLEDGED";
    public static final String OBJECT = "BUILD_REQUEST";

    /** What was built for one step of the blueprint. */
    public record StepBuilt(String step, String built) {
    }

    /** The builder's evidence of a delivery. */
    public record Delivery(String where, String version, List<StepBuilt> steps, String note) {
    }

    /**
     * The builder delivered a build (BUILT), heard in the reporting transaction: the opportunity resting on the
     * experience moves to BUILT with the evidence named (BAIP-001 §12A.2; ADR-089).
     */
    public record Built(String publicId, String experiencePublicId, String by, String where, String version) {
    }

    private final BuildRequestStore store;
    private final ExperienceLifecycleService experiences;
    private final ExperienceVersionRepository versions;
    private final AuthorityService authority;
    private final AuditService audit;
    private final ApplicationEventPublisher events;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public BuildDeliveryService(BuildRequestStore store, ExperienceLifecycleService experiences,
                                ExperienceVersionRepository versions, AuthorityService authority, AuditService audit,
                                ApplicationEventPublisher events, JdbcTemplate jdbc, Clock clock) {
        this.store = store;
        this.experiences = experiences;
        this.versions = versions;
        this.authority = authority;
        this.audit = audit;
        this.events = events;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /**
     * The build request, read as the journey is: only by a caller whose clearance covers what it carries (the
     * experience version it builds, the assembly it was handed over as, and each transaction pattern in its package).
     * 404 as an experience reference when there is none, or when the caller may not read it.
     */
    @Transactional(readOnly = true)
    public BuildRequestStore.Row require(String buildRef, CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_READ)) {
            throw new com.isc.edrak.governance.NotAuthorizedException("Reading a build request takes the read scope.");
        }
        var row = store.find(normalised(buildRef)).orElseThrow(() -> new ExperienceNotFoundException(buildRef));
        if (!mayRead(row, caller)) {
            throw new ExperienceNotFoundException(buildRef);
        }
        // ADR-068 amendment 1: an agent (the builder over edrak.build_request, or any agent over REST) never reads the
        // person's override reason; a person does.
        return row.forReader(caller);
    }

    /** Whether the caller's clearance covers everything the build carries. */
    @Transactional(readOnly = true)
    public boolean mayRead(BuildRequestStore.Row row, CallerIdentity caller) {
        return caller.mayRead(classificationOf(row));
    }

    /**
     * The most sensitive classification of what the build carries: the experience version it builds, the assembly
     * version it was handed over as, and each transaction pattern its package holds whole. RESTRICTED when the
     * experience version cannot be read, so nothing is shown on a guess.
     */
    Classification classificationOf(BuildRequestStore.Row row) {
        var levels = new ArrayList<String>(jdbc.queryForList("SELECT v.classification FROM experience_version v "
                + "JOIN experience e ON e.id = v.experience_id WHERE e.public_id = ? AND v.version = ?", String.class,
                row.experiencePublicId(), row.experienceVersion()));
        if (levels.isEmpty()) {
            return Classification.RESTRICTED;
        }
        if (row.assemblyPublicId() != null && row.assemblyVersion() != null) {
            levels.addAll(jdbc.queryForList("SELECT av.classification FROM assembly_version av JOIN assembly a "
                    + "ON a.id = av.assembly_id WHERE a.public_id = ? AND av.version = ?", String.class,
                    row.assemblyPublicId(), row.assemblyVersion()));
        }
        if (row.pkg() != null && row.pkg().get("transactionPatterns") instanceof List<?> patterns) {
            for (var p : patterns) {
                if (p instanceof Map<?, ?> m && m.get("ref") != null && m.get("version") instanceof Number n) {
                    levels.addAll(jdbc.queryForList("SELECT tv.classification FROM transaction_pattern_version tv "
                            + "JOIN transaction_pattern t ON t.id = tv.pattern_id WHERE t.public_id = ? AND tv.version = ?",
                            String.class, String.valueOf(m.get("ref")), n.longValue()));
                }
            }
        }
        var most = Classification.PUBLIC;
        for (var l : levels) {
            var c = Classification.valueOf(l);
            if (c.isAtLeastAsSensitiveAs(most)) {
                most = c;
            }
        }
        return most;
    }

    /**
     * Whether the caller may decide about the build: a person, holding edrak.validate, with authority over the
     * experience's areas. They read the people's words on its outcomes.
     */
    @Transactional(readOnly = true)
    public boolean mayDecide(BuildRequestStore.Row row, CallerIdentity caller) {
        return caller.actorType() == ActorType.HUMAN && caller.hasScope(CallerIdentity.SCOPE_VALIDATE)
                && authority.canValidate(caller, areasOf(row));
    }

    /** Whether the caller is the builder the request was addressed to, with its propose scope. */
    /**
     * The builder's own queue (ADR-094): what is addressed to the calling agent and not yet acknowledged or withdrawn,
     * oldest first, within its clearance. Under ARP-001 v1.2 this is where a builder hears of a build request, not in
     * its conversations with customers.
     */
    @Transactional(readOnly = true)
    public List<BuildRequestStore.Row> openForTheBuilder(CallerIdentity caller) {
        if (!caller.isAgent() || caller.agentId() == null || !caller.hasScope(CallerIdentity.SCOPE_READ)) {
            throw new RefusedException("BUILDER_ONLY", 403, "The build queue is the builder agent's own.",
                    "Call it from the builder's credential; a person reads a build request on the console.");
        }
        return store.openFor(caller.agentId()).stream().filter(row -> mayRead(row, caller)).toList();
    }

    /**
     * The builder takes a build request in hand: ISSUED or DELIVERED becomes ACKNOWLEDGED (ADR-094). The same act
     * as acknowledging its intervention in a conversation under ARP-001 v1.1.
     */
    @Transactional
    public BuildRequestStore.Row acknowledge(String buildRef, CallerIdentity caller) {
        var row = store.lock(normalised(buildRef)).orElseThrow(() -> new ExperienceNotFoundException(buildRef));
        if (!isTheBuilder(row, caller)) {
            audit.recordDenied(caller, ACTION_ACKNOWLEDGED, OBJECT, null, row.publicId(), row.experienceVersion(),
                    Map.of("reason", "not the builder it was addressed to"));
            throw new RefusedException("ACKNOWLEDGED_BY_THE_BUILDER", 403, row.publicId() + " was addressed to "
                    + row.addressedTo() + "; only that agent acknowledges it.", "Acknowledge it from the builder's credential.");
        }
        if (BuildRequestStore.ACKNOWLEDGED.equals(row.state())) {
            return row;
        }
        if (!BuildRequestStore.ISSUED.equals(row.state()) && !BuildRequestStore.DELIVERED.equals(row.state())) {
            throw new RefusedException("BUILD_NOT_OPEN", 409, row.publicId() + " is " + row.state() + ".",
                    BuildRequestStore.WITHDRAWN.equals(row.state()) ? "It was withdrawn; nothing follows."
                            : "It is already past acknowledgement.");
        }
        store.acknowledged(row.publicId(), caller.agentId());
        audit.recordAllowed(caller, ACTION_ACKNOWLEDGED, OBJECT, null, row.publicId(), row.experienceVersion(),
                Map.of("from", row.state(), "experience", row.experiencePublicId()));
        return store.find(row.publicId()).orElseThrow();
    }

    static boolean isTheBuilder(BuildRequestStore.Row row, CallerIdentity caller) {
        return caller.isAgent() && caller.agentId() != null && caller.agentId().equalsIgnoreCase(row.addressedTo())
                && caller.hasScope(CallerIdentity.SCOPE_PROPOSE);
    }

    /**
     * The builder's report: BUILDING, or BUILT with its evidence. {@code DELIVERED} is taken as BUILT, the owner's
     * word for it (DELIVERED on the record means the request reached a session).
     */
    @Transactional
    public BuildRequestStore.Row report(String buildRef, String state, Delivery delivery, CallerIdentity caller) {
        var row = store.lock(normalised(buildRef)).orElseThrow(() -> new ExperienceNotFoundException(buildRef));
        var to = state == null ? "" : state.strip().toUpperCase(Locale.ROOT);
        if ("DELIVERED".equals(to)) {
            to = BuildRequestStore.BUILT;
        }
        var action = BuildRequestStore.BUILT.equals(to) ? ACTION_BUILT : ACTION_BUILDING;
        if (!isTheBuilder(row, caller)) {
            audit.recordDenied(caller, action, OBJECT, null, row.publicId(), row.experienceVersion(),
                    Map.of("reason", "not the builder it was addressed to"));
            throw new RefusedException("REPORTED_BY_THE_BUILDER", 403, row.publicId() + " was addressed to "
                    + row.addressedTo() + "; only that agent reports its build, with its propose scope.",
                    "The builder reports it from its own credential; a person marks it LIVE over REST.");
        }
        if (!BuildRequestStore.BUILDING.equals(to) && !BuildRequestStore.BUILT.equals(to)) {
            throw new RefusedException("STATE_NOT_REPORTABLE", 422, "The builder reports BUILDING or BUILT (delivered), "
                    + "not " + (to.isEmpty() ? "nothing" : to) + ".", "LIVE is a person's act at ISC: they accept the "
                    + "build into service. A request is withdrawn by a person.");
        }
        var detail = new LinkedHashMap<String, Object>();
        detail.put("from", row.state());
        detail.put("to", to);
        if (BuildRequestStore.BUILDING.equals(to)) {
            if (!BuildRequestStore.ACKNOWLEDGED.equals(row.state())) {
                throw notFrom(row, to, BuildRequestStore.ACKNOWLEDGED);
            }
            store.building(row.publicId());
            if (delivery != null && !blank(delivery.note())) {
                detail.put("note", delivery.note().strip());
            }
            audit.recordAllowed(caller, ACTION_BUILDING, OBJECT, null, row.publicId(), row.experienceVersion(), detail);
            return store.find(row.publicId()).orElseThrow();
        }
        if (!List.of(BuildRequestStore.ACKNOWLEDGED, BuildRequestStore.BUILDING, BuildRequestStore.BUILT)
                .contains(row.state())) {
            throw notFrom(row, to, "ACKNOWLEDGED, BUILDING or BUILT");
        }
        var evidence = evidence(row, delivery);
        var unreported = builderGapsNotReported(row, evidence);
        if (!unreported.isEmpty()) {
            throw new RefusedException("STEPS_NOT_REPORTED", 422, "Capability gaps routed to the builder are closed "
                    + "in the build, and the evidence says how: nothing was reported for " + String.join(", ", unreported)
                    + ".", "Report the step of each gap routed BUILDER_BUILDS, saying what was built to close it.");
        }
        store.built(row.publicId(), caller.agentId(), evidence);
        detail.put("where", evidence.get("where"));
        detail.put("version", evidence.get("version"));
        detail.put("steps", ((List<?>) evidence.get("steps")).size());
        audit.recordAllowed(caller, ACTION_BUILT, OBJECT, null, row.publicId(), row.experienceVersion(), detail);
        events.publishEvent(new Built(row.publicId(), row.experiencePublicId(), caller.agentId(),
                String.valueOf(evidence.get("where")), String.valueOf(evidence.get("version"))));
        return store.find(row.publicId()).orElseThrow();
    }

    /** ADR-101: EdrakQi calls the builder's endpoint. Optional, so delivery stands without it. */
    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.buildercallback.BuilderCallbacks> builderCallbacks;

    @org.springframework.beans.factory.annotation.Autowired
    void setBuilderCallbacks(org.springframework.beans.factory.ObjectProvider<com.isc.edrak.buildercallback.BuilderCallbacks> builderCallbacks) {
        this.builderCallbacks = builderCallbacks;
    }

    /** A person at ISC accepts the delivered build into service: BUILT → LIVE. */
    @Transactional
    public BuildRequestStore.Row live(String buildRef, String note, CallerIdentity caller) {
        var row = store.lock(normalised(buildRef)).orElseThrow(() -> new ExperienceNotFoundException(buildRef));
        var areas = areasOf(row);
        if (caller.actorType() != ActorType.HUMAN || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)
                || !authority.canValidate(caller, areas)) {
            audit.recordDenied(caller, ACTION_LIVE, OBJECT, null, row.publicId(), row.experienceVersion(),
                    Map.of("reason", caller.actorType() != ActorType.HUMAN ? "not a person" : "no authority over " + areas));
            throw new RefusedException("ACCEPTED_BY_A_PERSON", 403, "A build goes LIVE when a person with authority over "
                    + String.join(", ", areas) + " accepts it; never an agent.", "A person at ISC reads the delivery "
                    + "evidence and accepts it.");
        }
        if (!BuildRequestStore.BUILT.equals(row.state())) {
            throw notFrom(row, BuildRequestStore.LIVE, BuildRequestStore.BUILT);
        }
        // ADR-086/089: the full experience is live only on what ISC provides. A gap ISC builds or acquires (or one
        // nobody owns, or one declined) must be resolved by a confirmed capability first; a gap the builder builds
        // must be in the delivery's evidence for its step.
        var open = gapsNotResolved(row);
        var unreported = builderGapsNotReported(row, row.delivery());
        if (!open.isEmpty() || !unreported.isEmpty()) {
            audit.recordDenied(caller, ACTION_LIVE, OBJECT, null, row.publicId(), row.experienceVersion(),
                    Map.of("reason", "capability gaps not closed", "notResolved", open, "notReported", unreported));
            var said = new ArrayList<String>();
            if (!open.isEmpty()) {
                said.add("not resolved by a confirmed capability: " + String.join(", ", open));
            }
            if (!unreported.isEmpty()) {
                said.add("routed to the builder but missing from the delivery's evidence: " + String.join(", ", unreported));
            }
            throw new RefusedException("GAPS_NOT_RESOLVED", 409, row.publicId() + " cannot go LIVE while the capability "
                    + "gaps of " + row.experiencePublicId() + " are open: " + String.join("; ", said) + ".",
                    "The owning function resolves each gap ISC builds or acquires with the confirmed capability that "
                            + "now serves the step (POST /api/v1/capability-gaps/{GAP}/resolve); the builder reports "
                            + "BUILT again naming each step it closed.");
        }
        // C-14: the full experience is delivered only while it still stands as it stood at the hand-off. Read now:
        // the version handed over is still the confirmed one, every facet covered, a confirmed transaction pattern,
        // and every step of the assembly handed over on a capability ISC confirmed (none retired since) or an owned gap.
        var standing = liveRechecks ? notStandingNow(row, caller) : List.<String>of();
        if (!standing.isEmpty()) {
            audit.recordDenied(caller, ACTION_LIVE, OBJECT, null, row.publicId(), row.experienceVersion(),
                    Map.of("reason", "no longer deliverable", "failed", standing));
            throw new RefusedException(NOT_DELIVERABLE_NOW, 409, row.publicId() + " cannot go LIVE: "
                    + row.experiencePublicId() + " no longer stands as it was handed over. "
                    + String.join("; ", standing) + ".",
                    "Put the record right (confirm the version, the pattern, the capability or the facet that no "
                            + "longer stands), or withdraw the build and hand the experience over again.");
        }
        if (blank(note)) {
            throw new RefusedException("REASON_REQUIRED", 422, "Say what you accepted: the note is kept with the build.",
                    "e.g. \"Tried it at the branch; it runs as delivered.\"");
        }
        store.live(row.publicId(), caller.subject(), note.strip());
        audit.recordAllowed(caller, ACTION_LIVE, OBJECT, null, row.publicId(), row.experienceVersion(),
                Map.of("note", note.strip(), "where", String.valueOf(row.delivery() == null ? "" : row.delivery().get("where"))));
        var now = store.find(row.publicId()).orElseThrow();
        // ADR-101: the builder hears it is LIVE (it may propose outcomes now); nothing when the callback is off.
        var callbacks = builderCallbacks == null ? null : builderCallbacks.getIfAvailable();
        if (callbacks != null && callbacks.enabled()) {
            callbacks.announce(com.isc.edrak.buildercallback.BuilderCallbacks.BUILD_LIVE, now);
        }
        return now;
    }

    /**
     * A run of the delivered build (edrak.record_episode with buildRef), in the episode's transaction: the build must
     * be of the episode's experience and delivered (BUILT or LIVE). Linking the same episode to the same build again
     * is a no-op; to another build, refused.
     */
    @Transactional
    public void linkEpisode(String buildRef, String episodePublicId, java.util.UUID experienceId, CallerIdentity caller) {
        var row = store.find(normalised(buildRef)).orElseThrow(() -> new ExperienceNotFoundException(buildRef));
        if (!isTheBuilder(row, caller) && !mayDecide(row, caller)) {
            audit.recordDenied(caller, ACTION_EPISODE_LINKED, OBJECT, null, row.publicId(), row.experienceVersion(),
                    Map.of("reason", "neither the builder nor a person with authority", "episode", episodePublicId));
            throw new RefusedException("RUN_OF_ANOTHERS_BUILD", 403, row.publicId() + " was built by "
                    + row.addressedTo() + "; a run is linked to it by that builder, or by a person with authority over "
                    + "the experience's areas.", "Record the run without buildRef, or from the builder's credential.");
        }
        var experiencePublicId = jdbc.queryForList("SELECT public_id FROM experience WHERE id = ?", String.class,
                experienceId).stream().findFirst().orElse("");
        if (!row.experiencePublicId().equals(experiencePublicId)) {
            throw new RefusedException("BUILD_OF_ANOTHER_EXPERIENCE", 422, row.publicId() + " builds "
                    + row.experiencePublicId() + ", not " + experiencePublicId + ".", "Name the build of the experience that ran.");
        }
        if (!BuildRequestStore.BUILT.equals(row.state()) && !BuildRequestStore.LIVE.equals(row.state())) {
            throw new RefusedException("BUILD_NOT_DELIVERED", 409, row.publicId() + " is " + row.state()
                    + "; a run is linked to a delivered build (BUILT or LIVE).", "The builder reports BUILT first.");
        }
        var linked = jdbc.queryForList("SELECT build_request FROM build_episode WHERE episode_public_id = ?", String.class,
                episodePublicId);
        if (!linked.isEmpty()) {
            if (!linked.getFirst().equals(row.publicId())) {
                throw new RefusedException("EPISODE_ALREADY_LINKED", 409, episodePublicId + " is a run of "
                        + linked.getFirst() + ".", "An episode is a run of one build.");
            }
            return;
        }
        jdbc.update("INSERT INTO build_episode (episode_public_id, build_request, linked_by, linked_at) VALUES (?, ?, ?, ?)",
                episodePublicId, row.publicId(), caller.subject(), Timestamp.from(clock.instant()));
        audit.recordAllowed(caller, ACTION_EPISODE_LINKED, OBJECT, null, row.publicId(), row.experienceVersion(),
                Map.of("episode", episodePublicId));
    }

    /** C-14: LIVE refused because the experience no longer stands as it was handed over. */
    public static final String NOT_DELIVERABLE_NOW = "NOT_DELIVERABLE_NOW";

    /** C-14's re-read at LIVE, on unless {@code edrak.delivery.live-rechecks} is false (C-17). */
    private boolean liveRechecks = true;

    @org.springframework.beans.factory.annotation.Autowired
    void setLiveRechecksOn(@org.springframework.beans.factory.annotation.Value(
            "${edrak.delivery.live-rechecks:true}") boolean liveRechecks) {
        this.liveRechecks = liveRechecks;
    }

    /** The readiness checks LIVE reads again (C-14): what it is made of, and how value changes hands in it. */
    static final List<String> LIVE_RECHECKS = List.of("facets", "transaction-pattern");

    private org.springframework.beans.factory.ObjectProvider<ExperienceJourneyService> journeys;
    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.capabilitygap.CapabilityGuarantee> guarantee;
    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.assembly.AssemblyRepository> assemblies;
    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.assembly.AssemblyVersionRepository>
            assemblyVersions;

    @org.springframework.beans.factory.annotation.Autowired
    void setLiveRechecks(org.springframework.beans.factory.ObjectProvider<ExperienceJourneyService> journeys,
                         org.springframework.beans.factory.ObjectProvider<com.isc.edrak.capabilitygap.CapabilityGuarantee>
                                 guarantee,
                         org.springframework.beans.factory.ObjectProvider<com.isc.edrak.assembly.AssemblyRepository>
                                 assemblies,
                         org.springframework.beans.factory.ObjectProvider<com.isc.edrak.assembly.AssemblyVersionRepository>
                                 assemblyVersions) {
        this.journeys = journeys;
        this.guarantee = guarantee;
        this.assemblies = assemblies;
        this.assemblyVersions = assemblyVersions;
    }

    /**
     * C-14: what no longer stands of the build's experience, read now, one line per failure; empty when it all
     * stands. The hand-off required all of it; LIVE asks again, because between the two a version can be confirmed
     * over the one handed over, a pattern or a facet's evidence can stop standing, and a capability can be retired.
     * Anything that cannot be read is a failure: LIVE is never granted on what was not verified.
     */
    List<String> notStandingNow(BuildRequestStore.Row row, CallerIdentity caller) {
        var out = new ArrayList<String>();
        var e = experiences.require(row.experiencePublicId());
        var confirmed = versions.findByExperienceIdOrderByVersionAsc(e.getId()).stream()
                .filter(v -> v.getState() == LifecycleState.CONFIRMED).reduce((a, b) -> b).orElse(null);
        if (confirmed == null || confirmed.getVersion() != row.experienceVersion()) {
            out.add("version — v" + row.experienceVersion() + " was handed over, and " + (confirmed == null
                    ? "no version of it is confirmed now" : "v" + confirmed.getVersion() + " is the confirmed version now"));
        }
        var review = journeys == null ? null : journeys.getIfAvailable();
        var readiness = review == null ? null : review.journey(row.experiencePublicId(), caller).readiness();
        if (readiness == null || readiness.approval() == null) {
            out.add("readiness — the journey review could not be read, so its facets and pattern are not verified");
        } else {
            for (var key : LIVE_RECHECKS) {
                var check = readiness.approval().checks().stream().filter(c -> key.equals(c.key())).findFirst();
                if (check.isEmpty()) {
                    out.add(key + " — not read by the journey review");
                } else if (!check.get().ok()) {
                    out.add(key + " — " + check.get().detail());
                }
            }
        }
        out.addAll(capabilitiesNotStanding(row, e.getId()));
        return out;
    }

    /** Every step of the assembly handed over, through the guarantee the readiness reads (ADR-086), as it is now. */
    private List<String> capabilitiesNotStanding(BuildRequestStore.Row row, java.util.UUID experienceId) {
        var check = guarantee == null ? null : guarantee.getIfAvailable();
        if (check == null) {
            return List.of("capabilities — the capability guarantee is not available, so no step is verified");
        }
        if (row.assemblyPublicId() == null || row.assemblyVersion() == null) {
            return List.of("capabilities — it was handed over without an assembly, so no step can be verified");
        }
        var assembly = assemblies == null || assemblyVersions == null ? null
                : assemblies.getObject().findByPublicId(row.assemblyPublicId())
                .flatMap(a -> assemblyVersions.getObject().findByAssemblyIdAndVersion(a.getId(), row.assemblyVersion()))
                .orElse(null);
        if (assembly == null) {
            return List.of("capabilities — " + row.assemblyPublicId() + " v" + row.assemblyVersion()
                    + " cannot be read");
        }
        var steps = new ArrayList<>(assembly.getNodes());
        steps.sort(java.util.Comparator.comparingInt(com.isc.edrak.assembly.AssemblyNode::getOrdinal));
        var inputs = steps.stream().map(n -> new com.isc.edrak.capabilitygap.CapabilityGuarantee.StepInput(
                n.getNodeKey(), n.getNodeKey(), n.getCapabilityRef(), n.isCapabilityGap())).toList();
        var verdict = check.check(experienceId, inputs);
        return verdict.ok() ? List.of() : List.of("capabilities — " + verdict.detail());
    }

    /** ADR-086: the experience's capability gaps. Optional, so delivery stands without them. */
    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.capabilitygap.CapabilityGapService>
            capabilityGaps;

    @org.springframework.beans.factory.annotation.Autowired
    void setCapabilityGaps(
            org.springframework.beans.factory.ObjectProvider<com.isc.edrak.capabilitygap.CapabilityGapService> gaps) {
        this.capabilityGaps = gaps;
    }

    /** The experience's gaps of the steps the build carries, as they stand now; WITHDRAWN ones left out. */
    private List<com.isc.edrak.capabilitygap.CapabilityGap> gapsOf(BuildRequestStore.Row row) {
        var service = capabilityGaps == null ? null : capabilityGaps.getIfAvailable();
        if (service == null) {
            return List.of();
        }
        var steps = blueprint(row);
        var experienceId = experiences.require(row.experiencePublicId()).getId();
        return service.byStep(experienceId).values().stream()
                .filter(g -> g.getState() != com.isc.edrak.capabilitygap.CapabilityGap.State.WITHDRAWN)
                .filter(g -> steps.isEmpty() || steps.contains(g.getStepKey()))
                .toList();
    }

    /** Each gap ISC closes (not routed BUILDER_BUILDS) that is not RESOLVED, by its GAP- id and state. */
    List<String> gapsNotResolved(BuildRequestStore.Row row) {
        return gapsOf(row).stream()
                .filter(g -> g.getRoute() != com.isc.edrak.capabilitygap.CapabilityGap.Route.BUILDER_BUILDS)
                .filter(g -> g.getState() != com.isc.edrak.capabilitygap.CapabilityGap.State.RESOLVED)
                .map(g -> g.getPublicId() + " (" + g.getState() + (g.getRoute() == null ? "" : ", " + g.getRoute())
                        + ", step " + g.getStepKey() + ")")
                .toList();
    }

    /** Each gap routed BUILDER_BUILDS, not yet resolved, whose step the evidence does not report. */
    List<String> builderGapsNotReported(BuildRequestStore.Row row, Map<String, Object> evidence) {
        var reported = new LinkedHashSet<String>();
        if (evidence != null && evidence.get("steps") instanceof List<?> steps) {
            for (var s : steps) {
                if (s instanceof Map<?, ?> m && m.get("step") != null) {
                    reported.add(String.valueOf(m.get("step")));
                }
            }
        }
        return gapsOf(row).stream()
                .filter(g -> g.getRoute() == com.isc.edrak.capabilitygap.CapabilityGap.Route.BUILDER_BUILDS)
                .filter(g -> g.getState() != com.isc.edrak.capabilitygap.CapabilityGap.State.RESOLVED)
                .filter(g -> !reported.contains(g.getStepKey()))
                .map(g -> g.getPublicId() + " (step " + g.getStepKey() + ")")
                .toList();
    }

    /** The step ids of the blueprint the request carried. */
    static java.util.Set<String> blueprint(BuildRequestStore.Row row) {
        var out = new LinkedHashSet<String>();
        if (row.pkg() != null && row.pkg().get("steps") instanceof List<?> steps) {
            for (var s : steps) {
                if (s instanceof Map<?, ?> m && m.get("id") != null && !String.valueOf(m.get("id")).isBlank()) {
                    out.add(String.valueOf(m.get("id")));
                }
            }
        }
        return out;
    }

    /** How many runs of the build are recorded. */
    public long runs(String buildRef) {
        var n = jdbc.queryForObject("SELECT count(*) FROM build_episode WHERE build_request = ?", Long.class, buildRef);
        return n == null ? 0 : n;
    }

    /** The areas of the experience the build is of: its confirmed version's, else its latest. */
    List<String> areasOf(BuildRequestStore.Row row) {
        var e = experiences.require(row.experiencePublicId());
        var all = versions.findByExperienceIdOrderByVersionAsc(e.getId());
        return all.stream().filter(v -> v.getVersion() == row.experienceVersion()).findFirst()
                .or(() -> all.stream().filter(v -> v.getState() == LifecycleState.CONFIRMED).reduce((a, b) -> b))
                .map(v -> List.copyOf(v.getDomainCodes())).orElse(List.of());
    }

    /** The evidence of a delivery, checked against the blueprint the request carried. */
    static Map<String, Object> evidence(BuildRequestStore.Row row, Delivery delivery) {
        if (delivery == null || blank(delivery.where()) || blank(delivery.version())) {
            throw new RefusedException("DELIVERY_EVIDENCE_REQUIRED", 422, "A delivered build says where it runs and "
                    + "which version: a URL or an app id, and the version.", "Send where (e.g. https://… or the "
                    + "mini-app id), version, and what was built for each step.");
        }
        if (delivery.where().strip().length() > 500 || delivery.version().strip().length() > 80) {
            throw new RefusedException("DELIVERY_EVIDENCE_TOO_LONG", 422, "where is at most 500 characters and version "
                    + "at most 80.", "Send the address or id, not a description.");
        }
        var blueprint = new LinkedHashSet<String>();
        if (row.pkg() != null && row.pkg().get("steps") instanceof List<?> steps) {
            for (var s : steps) {
                if (s instanceof Map<?, ?> m && m.get("id") != null && !String.valueOf(m.get("id")).isBlank()) {
                    blueprint.add(String.valueOf(m.get("id")));
                }
            }
        }
        var reported = new LinkedHashMap<String, String>();
        for (var s : delivery.steps() == null ? List.<StepBuilt>of() : delivery.steps()) {
            if (s == null || blank(s.step()) || blank(s.built())) {
                throw new RefusedException("STEP_EVIDENCE_INVALID", 422, "Each step names the blueprint step and what "
                        + "was built for it.", "Send {step, built} for every step.");
            }
            reported.put(s.step().strip(), s.built().strip());
        }
        var unknown = reported.keySet().stream().filter(k -> !blueprint.isEmpty() && !blueprint.contains(k)).toList();
        if (!unknown.isEmpty()) {
            throw new RefusedException("STEP_NOT_IN_THE_BLUEPRINT", 422, "Not steps of " + row.publicId() + "'s "
                    + "blueprint: " + String.join(", ", unknown) + ". Its steps: " + String.join(", ", blueprint) + ".",
                    "Report against the step ids the build request carried.");
        }
        var missing = blueprint.stream().filter(k -> !reported.containsKey(k)).toList();
        if (!missing.isEmpty()) {
            throw new RefusedException("STEPS_NOT_REPORTED", 422, "The full experience is delivered when every step is: "
                    + "nothing was reported for " + String.join(", ", missing) + ".", "Say what was built for each step "
                    + "of the blueprint; a capability gap closed is part of it.");
        }
        if (reported.isEmpty()) {
            throw new RefusedException("STEPS_NOT_REPORTED", 422, "Say what was built: at least one step.",
                    "Send {step, built}.");
        }
        var steps = new ArrayList<Map<String, Object>>();
        reported.forEach((k, v) -> steps.add(Map.of("step", k, "built", v)));
        var out = new LinkedHashMap<String, Object>();
        out.put("where", delivery.where().strip());
        out.put("version", delivery.version().strip());
        out.put("steps", steps);
        if (!blank(delivery.note())) {
            out.put("note", delivery.note().strip());
        }
        return out;
    }

    private static RefusedException notFrom(BuildRequestStore.Row row, String to, String from) {
        return new RefusedException("BUILD_NOT_" + (to.equals(BuildRequestStore.LIVE) ? "BUILT" : "ACKNOWLEDGED"), 409,
                row.publicId() + " is " + row.state() + "; " + to + " follows " + from + ".",
                BuildRequestStore.WITHDRAWN.equals(row.state()) ? "It was withdrawn; nothing follows."
                        : to.equals(BuildRequestStore.LIVE) ? "The builder reports BUILT, with where it runs, first."
                        : "Acknowledge the BUILD_REQUEST intervention first, then report.");
    }

    static String normalised(String ref) {
        return ref == null ? "" : ref.strip().toUpperCase(Locale.ROOT);
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
