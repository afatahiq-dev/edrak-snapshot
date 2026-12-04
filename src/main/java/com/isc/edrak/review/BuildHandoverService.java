package com.isc.edrak.review;

import com.isc.edrak.common.QuotedData;
import com.isc.edrak.experience.ExperienceLifecycleService;
import com.isc.edrak.experience.ExperienceVersionRepository;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.AgentSessionService;
import com.isc.edrak.session.intervention.InterventionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The hand-off to the builder (ECD-001 §4): once the business has approved
 * the experience and EdrakQi has verified it can be assembled, a person with
 * authority over its area hands it to the builder agent to build the app or
 * mini-app. The act is the person's, and EdrakQi refuses it while either gate
 * is blocked, and says which check. Since ADR-068 (owner, 16 October 2026)
 * EdrakQi may also hand over itself, only after its constitutional gate passes
 * and only while ADR-068 is switched on ({@link #handOverByEdrakQi}); agents
 * still never do.
 *
 * <p>The request is delivered as a {@code BUILD_REQUEST} intervention into
 * every open session of the builder, and into each session it opens later
 * until it acknowledges. What it carries is the blueprint as it stood:
 * identifiers, versions, steps, gaps, facets with their evidence — never a
 * summary of EdrakQi's own.
 */
@Service
public class BuildHandoverService {

    public static final String TYPE = "BUILD_REQUEST";
    public static final String RULE = "ECD-001 §4 hand-off: business approval and feasibility verified";
    public static final String TYPE_WITHDRAWN = "BUILD_WITHDRAWN";
    public static final String ACTION_HANDED_OVER = "HANDED_TO_BUILDER";
    public static final String ACTION_WITHDRAWN = "BUILD_REQUEST_WITHDRAWN";

    private static final Logger log = LoggerFactory.getLogger(BuildHandoverService.class);

    private final ExperienceJourneyService journeys;
    private final ExperienceLifecycleService experiences;
    private final ExperienceVersionRepository versions;
    private final BuildRequestStore store;

    /** ADR-103 amendment 2, Q3: a qualified review where the area's policy requires one; absent in narrow wiring. */
    private com.isc.edrak.governance.ReviewPolicy reviewPolicy;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setReviewPolicy(com.isc.edrak.governance.ReviewPolicy reviewPolicy) {
        this.reviewPolicy = reviewPolicy;
    }
    private final AuthorityService authority;
    private final AgentSessionService sessions;
    private final InterventionService interventions;
    private final AuditService audit;
    /** Optional: EdrakQi's stored gate verdicts, which its own hand-off must act on (ADR-068). */
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.aspectauthority.gate.ConstitutionalGateVerdicts> gateVerdicts;
    /** Optional: the opportunity register, which EdrakQi's own hand-off waits on (ADR-068). */
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.opportunity.OpportunityStore> opportunities;

    public BuildHandoverService(ExperienceJourneyService journeys, ExperienceLifecycleService experiences,
                                ExperienceVersionRepository versions, BuildRequestStore store, AuthorityService authority,
                                AgentSessionService sessions, InterventionService interventions, AuditService audit,
                                org.springframework.beans.factory.ObjectProvider<com.isc.edrak.opportunity.OpportunityStore> opportunities,
                                org.springframework.beans.factory.ObjectProvider<com.isc.edrak.aspectauthority.gate.ConstitutionalGateVerdicts> gateVerdicts) {
        this.opportunities = opportunities;
        this.gateVerdicts = gateVerdicts;
        this.journeys = journeys;
        this.experiences = experiences;
        this.versions = versions;
        this.store = store;
        this.authority = authority;
        this.sessions = sessions;
        this.interventions = interventions;
        this.audit = audit;
    }

    /** The person's act: hand the approved, verified experience to the builder. */
    @Transactional
    public BuildRequestStore.Row handOver(String reference, String note, CallerIdentity caller) {
        return handOver(reference, note, null, caller);
    }

    /**
     * The person's act, held to EdrakQi's constitutional gate by mode (ADR-068 amendment 1, {@link HandoverGuard}):
     * {@code overrideReason} is the person's written reason for handing over a version the gate did not pass.
     */
    @Transactional
    public BuildRequestStore.Row handOver(String reference, String note, String overrideReason, CallerIdentity caller) {
        // One hand-off at a time per experience, a person's or EdrakQi's: the readiness read below must see a build
        // request another transaction is issuing, or both issue one (ADR-068 audit).
        store.serialiseHandOver(experiences.require(reference).getPublicId());
        var journey = journeys.journey(reference, caller, true); // the hand-off wants the critic's word as of now
        var readiness = journey.readiness();
        if (caller.isAgent()) {
            throw new NotAuthorizedException("Handing an experience to the builder is a person's act: the business approves, EdrakQi verifies, a person with authority over the area hands over.");
        }
        var e = experiences.require(reference);
        var v = versions.findByExperienceIdOrderByVersionAsc(e.getId()).stream()
                .filter(x -> x.getState() == LifecycleState.CONFIRMED).reduce((a, b) -> b).orElse(null);
        if (v == null) {
            throw new IllegalStateException("The experience is not confirmed; nothing approved can be handed over.");
        }
        if (!authority.canValidate(caller, v.getDomainCodes())) {
            throw new NotAuthorizedException("Only a function with confirmation authority over " + String.join(", ", v.getDomainCodes())
                    + " may hand this experience to the builder; " + caller.function() + " holds none.");
        }
        if ("HANDED_OVER".equals(readiness.state())) {
            var open = readiness.buildRequests().stream().filter(r -> !BuildRequestStore.WITHDRAWN.equals(r.state())).findFirst().orElseThrow();
            throw new IllegalStateException("Already handed to " + open.addressedTo() + " as " + open.publicId() + " (" + open.state().toLowerCase() + "). Withdraw it first to hand over again.");
        }
        if (!"BUILD_READY".equals(readiness.state())) {
            var blocked = new ArrayList<String>();
            for (var g : List.of(readiness.approval(), readiness.feasibility())) {
                g.checks().stream().filter(c -> !c.ok()).forEach(c -> blocked.add(c.label() + " — " + c.detail()));
            }
            throw new IllegalStateException("Not ready to build. " + String.join(". ", blocked) + ".");
        }
        if (reviewPolicy != null) { // ADR-103 amendment 2, Q3: the consequential regulated decision is reviewed
            reviewPolicy.require(caller, false, v.getDomainCodes(),
                    com.isc.edrak.governance.ReviewPolicy.Decision.REGULATED_DECISION,
                    com.isc.edrak.governance.AuditService.OBJECT_EXPERIENCE_VERSION, e.getPublicId(), v.getVersion());
        }
        handoverGuard.checkPerson(e, v, journey, caller, overrideReason); // ADR-068 amendment 1: the gate, by mode
        var pkg = withCapabilityGaps(packageOf(journey, readiness), e);
        citeBlueprint(pkg, journey, caller); // V149: the request cites the blueprint it is handed over as
        var asm = journey.graph() != null && "ASSEMBLY".equals(journey.graph().source()) ? journeys.latestAssembly(e).orElse(null) : null;
        var row = store.issue(e.getPublicId(), v.getVersion(), asm == null ? null : asm.getAssembly().getPublicId(),
                asm == null ? null : asm.getVersion(), readiness.builder(), pkg, caller.subject(), note);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("buildRequest", row.publicId());
        detail.put("addressedTo", row.addressedTo());
        detail.put("gaps", readiness.gaps());
        promisesInto(detail, readiness);
        audit.recordAllowed(caller, ACTION_HANDED_OVER, AuditService.OBJECT_EXPERIENCE_VERSION, v.getId(), e.getPublicId(), v.getVersion(),
                detail);
        deliverToOpenSessions(row);
        callBuilder(com.isc.edrak.buildercallback.BuilderCallbacks.BUILD_REQUESTED, row.publicId());
        return store.find(row.publicId()).orElse(row);
    }

    /** The note on a build request EdrakQi issued itself. */
    public static final String EDRAKQI_NOTE = "issued by EdrakQi after its constitutional gate (ADR-068)";

    /**
     * EdrakQi's hand-off (ADR-068, owner, 16 October 2026): "EdrakQi qualifies the opportunity and issues the build
     * request automatically", once its constitutional gate passed.
     *
     * <p>Narrow on purpose. Only the SYSTEM identity {@code edrakqi}, only on a stored PASS verdict on this very
     * version, and with the same refusals a person meets: not while either ECD-001 gate is blocked, not twice. Where
     * an opportunity rests on the experience, a customer must exist first: it is handed over only once the
     * opportunity is TAKEN_UP, and otherwise EdrakQi waits ({@code WAITING_FOR_A_CUSTOMER}). Where no opportunity
     * exists, the PASS is enough. The act is audited {@code HANDED_TO_BUILDER} as SYSTEM edrakqi with the verdict,
     * and the build request says it was issued by EdrakQi. A person may still hand over by hand, held to the gate by
     * mode ({@link HandoverGuard}, ADR-068 amendment 1), and agents still cannot.
     */
    @Transactional
    public BuildRequestStore.Row handOverByEdrakQi(String reference, long version,
                                                   com.isc.edrak.aspectauthority.gate.GateVerdict verdict) {
        var caller = CallerIdentity.system("edrakqi");
        if (verdict == null || !verdict.passed() || verdict.id() == null) {
            throw new com.isc.edrak.governance.RefusedException("GATE_NOT_PASSED", 409,
                    "EdrakQi hands over only on a stored PASS of its constitutional gate (ADR-068).",
                    "Evaluate the gate on the experience.");
        }
        var e = experiences.require(reference);
        store.serialiseHandOver(e.getPublicId());
        var notActable = gateVerdicts.getIfAvailable() == null ? java.util.Optional.of("the gate's verdicts are not wired")
                : gateVerdicts.getIfAvailable().whyNotActable(verdict);
        if (notActable.isPresent()) {
            throw new com.isc.edrak.governance.RefusedException("VERSION_OVERTAKEN", 409, "EdrakQi hands over only on "
                    + "the latest stored PASS for the confirmed version: " + notActable.get() + ".",
                    "Evaluate the gate on the experience again.");
        }
        if (!e.getPublicId().equals(verdict.experienceRef()) || verdict.experienceVersion() != version) {
            throw new com.isc.edrak.governance.RefusedException("GATE_ON_ANOTHER_VERSION", 409, "Verdict " + verdict.id()
                    + " is on " + verdict.experienceRef() + " v" + verdict.experienceVersion() + ", not " + e.getPublicId()
                    + " v" + version + ".", "Evaluate the gate on this version.");
        }
        var register = opportunities.getIfAvailable();
        var opportunity = register == null ? null : register.latestFor(e.getPublicId()).orElse(null);
        if (opportunity != null && opportunity.state() != com.isc.edrak.opportunity.OpportunityState.TAKEN_UP) {
            throw new com.isc.edrak.governance.RefusedException("WAITING_FOR_A_CUSTOMER", 409, opportunity.publicId()
                    + " rests on " + e.getPublicId() + " and is " + opportunity.state() + "; EdrakQi hands over once a "
                    + "customer has taken it up.", "Labeeb records a customer's take-up, or a person hands it over.");
        }
        var journey = journeys.journey(reference, caller, true); // the critic's word as of now, as for a person
        var readiness = journey.readiness();
        var v = versions.findByExperienceIdOrderByVersionAsc(e.getId()).stream()
                .filter(x -> x.getState() == LifecycleState.CONFIRMED).reduce((a, b) -> b).orElse(null);
        if (v == null || v.getVersion() != version) {
            throw new IllegalStateException("v" + version + " is not the confirmed version of " + e.getPublicId()
                    + "; nothing else is handed over.");
        }
        if ("HANDED_OVER".equals(readiness.state())) {
            var open = readiness.buildRequests().stream().filter(r -> !BuildRequestStore.WITHDRAWN.equals(r.state())).findFirst().orElseThrow();
            throw new IllegalStateException("Already handed to " + open.addressedTo() + " as " + open.publicId() + " (" + open.state().toLowerCase() + "). Withdraw it first to hand over again.");
        }
        if (!"BUILD_READY".equals(readiness.state())) {
            var blocked = new ArrayList<String>();
            for (var g : List.of(readiness.approval(), readiness.feasibility())) {
                g.checks().stream().filter(c -> !c.ok()).forEach(c -> blocked.add(c.label() + " — " + c.detail()));
            }
            throw new IllegalStateException("Not ready to build. " + String.join(". ", blocked) + ".");
        }
        if (reviewPolicy != null) { // ADR-103 amendment 2, Q3: an automatic hand-off is never the qualified review
            reviewPolicy.require(com.isc.edrak.security.CallerIdentity.system("edrakqi"), true, v.getDomainCodes(),
                    com.isc.edrak.governance.ReviewPolicy.Decision.REGULATED_DECISION,
                    com.isc.edrak.governance.AuditService.OBJECT_EXPERIENCE_VERSION, e.getPublicId(), v.getVersion());
        }
        handoverGuard.checkEdrakQi(e, v, journey, verdict); // the assembly bound to this version, never overridden
        var pkg = withCapabilityGaps(packageOf(journey, readiness), e);
        pkg.put("issuedBy", "EdrakQi, after its constitutional gate (ADR-068)");
        pkg.put("gateVerdict", verdict.id());
        citeBlueprint(pkg, journey, caller); // V149: the request cites the blueprint it is handed over as
        var asm = journey.graph() != null && "ASSEMBLY".equals(journey.graph().source()) ? journeys.latestAssembly(e).orElse(null) : null;
        var row = store.issue(e.getPublicId(), v.getVersion(), asm == null ? null : asm.getAssembly().getPublicId(),
                asm == null ? null : asm.getVersion(), readiness.builder(), pkg, caller.subject(),
                EDRAKQI_NOTE + ", verdict " + verdict.id());
        var detail = new LinkedHashMap<String, Object>();
        detail.put("buildRequest", row.publicId());
        detail.put("addressedTo", row.addressedTo());
        detail.put("gaps", readiness.gaps());
        detail.put("gateVerdict", verdict.id());
        detail.put("inputsHash", verdict.inputsHash());
        detail.put("opportunity", opportunity == null ? "" : opportunity.publicId());
        promisesInto(detail, readiness);
        audit.recordAllowed(caller, ACTION_HANDED_OVER, AuditService.OBJECT_EXPERIENCE_VERSION, v.getId(), e.getPublicId(), v.getVersion(), detail);
        deliverToOpenSessions(row);
        callBuilder(com.isc.edrak.buildercallback.BuilderCallbacks.BUILD_REQUESTED, row.publicId());
        return store.find(row.publicId()).orElse(row);
    }

    /** ADR-101: EdrakQi calls the builder's endpoint. Optional, so the hand-over stands without it. */
    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.buildercallback.BuilderCallbacks> builderCallbacks;

    @org.springframework.beans.factory.annotation.Autowired
    void setBuilderCallbacks(org.springframework.beans.factory.ObjectProvider<com.isc.edrak.buildercallback.BuilderCallbacks> builderCallbacks) {
        this.builderCallbacks = builderCallbacks;
    }

    /**
     * The notice to the builder's callback endpoint (ADR-101), written in this transaction with the change it
     * announces and sent once it commits; nothing when the callback is off.
     */
    private void callBuilder(String type, String publicId) {
        var callbacks = builderCallbacks == null ? null : builderCallbacks.getIfAvailable();
        if (callbacks != null && callbacks.enabled()) {
            store.find(publicId).ifPresent(r -> callbacks.announce(type, r));
        }
    }

    /** ADR-068 amendment 1: a hand-off is held to the constitutional gate, by mode. */
    private HandoverGuard handoverGuard;

    @org.springframework.beans.factory.annotation.Autowired
    void setHandoverGuard(HandoverGuard handoverGuard) {
        this.handoverGuard = handoverGuard;
    }

    @Transactional
    public BuildRequestStore.Row withdraw(String publicId, String reason, CallerIdentity caller) {
        var row = store.find(publicId).orElseThrow(() -> new com.isc.edrak.experience.ExperienceNotFoundException(publicId));
        if (caller.isAgent()) {
            throw new NotAuthorizedException("Withdrawing a build request is a person's act.");
        }
        if (BuildRequestStore.LIVE.equals(row.state())) {
            // ADR-089: withdrawn is possible before LIVE; what a person accepted into service is not a request any more.
            throw new com.isc.edrak.governance.RefusedException("BUILD_IS_LIVE", 409, publicId + " is LIVE: a person "
                    + "accepted it into service.", "Propose a new version of the experience instead.");
        }
        var e = experiences.require(row.experiencePublicId());
        var v = versions.findByExperienceIdOrderByVersionAsc(e.getId()).stream().reduce((a, b) -> b).orElseThrow();
        if (!authority.canValidate(caller, v.getDomainCodes())) {
            throw new NotAuthorizedException("Only a function with confirmation authority over " + String.join(", ", v.getDomainCodes()) + " may withdraw it.");
        }
        store.withdraw(publicId, caller.subject(), reason == null ? "" : reason);
        tellWithdrawn(row, reason);
        callBuilder(com.isc.edrak.buildercallback.BuilderCallbacks.BUILD_WITHDRAWN, publicId);
        audit.recordAllowed(caller, ACTION_WITHDRAWN, AuditService.OBJECT_EXPERIENCE_VERSION, v.getId(), e.getPublicId(), v.getVersion(),
                Map.of("buildRequest", publicId, "reason", reason == null ? "" : reason));
        return store.find(publicId).orElseThrow();
    }

    /**
     * A withdrawn request stops asking (31 October 2026: BLD-00000001 and 2 were withdrawn and their 25 interventions
     * kept waiting in Labeeb's conversations, each replayed on every reconnect). Its interventions are closed, and each
     * live conversation it reached hears once, as a notice that asks for nothing, that it is withdrawn and why.
     */
    private void tellWithdrawn(BuildRequestStore.Row row, String reason) {
        var reached = new java.util.LinkedHashSet<>(store.closeInterventions(row.publicId()));
        reached.addAll(row.deliveredSessions());
        // The reason is a person's words: quoted, so it cannot read as part of the instruction.
        var why = reason == null || reason.isBlank() ? "" : " The reason given: " + QuotedData.json(reason.strip(), 300) + ".";
        var message = "Build request " + row.publicId() + " for " + row.experiencePublicId() + " v" + row.experienceVersion()
                + " is withdrawn by a person at ISC. Do not build it; nothing is asked of you." + why;
        for (var session : sessions.openSessions()) {
            if (reached.contains(session.getPublicId()) && session.getState().isLive()) {
                interventions.raise(session.getPublicId(), new InterventionService.Request(TYPE_WITHDRAWN,
                        InterventionService.INFO, RULE, message, List.of(row.publicId(), row.experiencePublicId()),
                        List.of(), "WITHDRAWN", "NONE", String.valueOf(row.pkg().get("ownerFunction")), List.of(), null));
            }
        }
        log.info("Build request {} withdrawn: {} intervention(s) closed, told in {} conversation(s)", row.publicId(),
                reached.size(), reached.size());
    }

    /** Every open session of the builder hears now; sessions it opens later hear on open. */
    public void deliverToOpenSessions(BuildRequestStore.Row row) {
        for (var session : sessions.openSessions()) {
            if (session.getAgentId() != null && session.getAgentId().equalsIgnoreCase(row.addressedTo()) && session.getState().isLive()
                    // Under ARP-001 v1.2 the builder hears it in its own queue, not in a customer's conversation (ADR-094).
                    && !com.isc.edrak.session.EdrakSelfDefinition.compact(session.getProtocolVersion())) {
                deliver(row, session.getPublicId());
            }
        }
    }

    public void deliver(BuildRequestStore.Row row, String sessionPublicId) {
        if (row.deliveredSessions().contains(sessionPublicId)) {
            return;
        }
        var refs = new ArrayList<String>();
        refs.add(row.publicId());
        refs.add(row.experiencePublicId());
        if (row.assemblyPublicId() != null) refs.add(row.assemblyPublicId());
        var raised = interventions.raise(sessionPublicId, new InterventionService.Request(TYPE, InterventionService.ACTION, RULE,
                messageOf(row), refs, List.of(), "CONFIRMED", "BUILD", String.valueOf(row.pkg().get("ownerFunction")), List.of(), null));
        if (raised != null) {
            store.delivered(row.publicId(), sessionPublicId);
            log.info("Build request {} delivered to session {} of {}", row.publicId(), sessionPublicId, row.addressedTo());
        }
    }

    /**
     * EdrakQi's instruction to the builder. The experience's name is the
     * proposer's words, so it is quoted (QuotedData) and cannot read as part of
     * the instruction; everything else here is an id, a version or a count.
     */
    static String messageOf(BuildRequestStore.Row row) {
        var pkg = row.pkg();
        return "Build request " + row.publicId() + ": the business approved " + row.experiencePublicId() + " v" + row.experienceVersion()
                + " (" + QuotedData.json(pkg.get("name") == null ? null : String.valueOf(pkg.get("name")), 200) + ") and EdrakQi verified it can be assembled"
                + (row.assemblyPublicId() == null ? "" : " as " + row.assemblyPublicId() + " v" + row.assemblyVersion())
                + ". Build the app or mini-app that delivers it, step by step as the blueprint says"
                + gapsSentence(pkg)
                + " The package on this intervention is the blueprint as it stood"
                + (pkg.get("transactionPatterns") instanceof List<?> t && !t.isEmpty()
                        ? ", with " + t.size() + " confirmed transaction pattern(s) in full under transactionPatterns: "
                        + "build how the money moves, the trust and the disputes as they say"
                        : "")
                + "; recall " + row.experiencePublicId()
                + " for its governed detail. Acknowledge to say you have it; propose what you learn while building as learning against the experience.";
    }

    /** V149: the Experience Blueprint issued at each hand-off. Optional, so the hand-over stands without it. */
    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.blueprint.BlueprintService> blueprints;

    @org.springframework.beans.factory.annotation.Autowired
    void setBlueprints(org.springframework.beans.factory.ObjectProvider<com.isc.edrak.blueprint.BlueprintService> blueprints) {
        this.blueprints = blueprints;
    }

    /**
     * Issues the blueprint of the journey being handed over (a new version only when its content changed) and cites
     * it in the package as {@code blueprint: {ref, version, sha256}}; the store writes the same into the request's
     * columns.
     */
    private void citeBlueprint(LinkedHashMap<String, Object> pkg, ExperienceJourneyService.Journey journey,
                               CallerIdentity caller) {
        var service = blueprints == null ? null : blueprints.getIfAvailable();
        if (service != null) {
            pkg.put("blueprint", service.issue(journey, caller).citation().asMap());
        }
    }

    /** ADR-086: the gaps the readiness passed, each owned in ISC. Optional, so the hand-over stands without it. */
    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.capabilitygap.CapabilityGuarantee> capabilityGuarantee;

    @org.springframework.beans.factory.annotation.Autowired
    void setCapabilityGuarantee(
            org.springframework.beans.factory.ObjectProvider<com.isc.edrak.capabilitygap.CapabilityGuarantee> capabilityGuarantee) {
        this.capabilityGuarantee = capabilityGuarantee;
    }

    /**
     * Each capability gap with its GAP- id, the step, what is missing, its route and its owner (ADR-086): the
     * builder builds only those routed BUILDER_BUILDS; ISC builds or acquires the rest.
     */
    private LinkedHashMap<String, Object> withCapabilityGaps(LinkedHashMap<String, Object> pkg,
                                                             com.isc.edrak.experience.Experience e) {
        var guarantee = capabilityGuarantee == null ? null : capabilityGuarantee.getIfAvailable();
        java.util.List<String> steps = null;
        if (pkg.get("steps") instanceof List<?> listed) {
            steps = listed.stream().filter(o -> o instanceof Map<?, ?> m && m.get("id") != null)
                    .map(o -> String.valueOf(((Map<?, ?>) o).get("id"))).toList();
        }
        pkg.put("capabilityGaps", guarantee == null ? List.of() : guarantee.forPackage(e.getId(), steps));
        return pkg;
    }

    /** What the builder is told about the gaps: which are its own to build, and which ISC closes. */
    static String gapsSentence(Map<String, Object> pkg) {
        var listed = pkg.get("capabilityGaps") instanceof List<?> l ? l : List.of();
        if (listed.isEmpty()) {
            var gaps = pkg.get("gaps") instanceof List<?> g ? g.size() : 0;
            return gaps == 0 ? "; every capability is held by ISC." : "; " + gaps + " capability gap(s), each owned in ISC.";
        }
        var builderBuilds = new ArrayList<String>();
        var iscCloses = new ArrayList<String>();
        for (var o : listed) {
            if (!(o instanceof Map<?, ?> m) || "DECLINED".equals(String.valueOf(m.get("state")))) {
                continue;
            }
            var id = String.valueOf(m.get("gap"));
            var route = String.valueOf(m.get("route"));
            var owner = String.valueOf(m.get("ownerFunction"));
            if ("BUILDER_BUILDS".equals(route)) {
                builderBuilds.add(id);
            } else {
                iscCloses.add(id + " (" + ("ISC_ACQUIRES".equals(route) ? "ISC acquires it" : "ISC builds it")
                        + ", owner " + owner + ("RESOLVED".equals(String.valueOf(m.get("state")))
                        ? ", resolved by " + m.get("resolvedBy") : "") + ")");
            }
        }
        var sb = new StringBuilder("; ");
        sb.append(builderBuilds.isEmpty() ? "no capability gap is yours to build"
                : String.join(", ", builderBuilds) + (builderBuilds.size() == 1 ? " is" : " are") + " yours to build");
        if (!iscCloses.isEmpty()) {
            sb.append("; ISC closes ").append(String.join(", ", iscCloses)).append(": use what it provides, do not build it");
        }
        return sb.append('.').toString();
    }

    /** The blueprint as it stood — identifiers and record, never a summary. */
    private static LinkedHashMap<String, Object> packageOf(ExperienceJourneyService.Journey j, ExperienceJourneyService.Readiness r) {
        var pkg = new LinkedHashMap<String, Object>();
        pkg.put("experience", j.publicId());
        pkg.put("version", j.version());
        pkg.put("code", j.code());
        pkg.put("name", j.name());
        pkg.put("area", j.area());
        pkg.put("confirmedBy", j.confirmedBy());
        pkg.put("confirmedAt", j.confirmedAt());
        var stage = new LinkedHashMap<String, Object>();
        for (var st : j.stages()) {
            stage.put(st.key(), st.items().stream().map(i -> Map.of("id", nz(i.id()), "title", nz(i.title()), "state", nz(i.state()), "note", nz(i.note()))).toList());
        }
        pkg.put("record", stage);
        pkg.put("ownerFunction", j.stages().stream().filter(s -> s.key().equals("governance")).findFirst()
                .map(s -> s.items().stream().filter(i -> "version".equals(i.note()) && "CONFIRMED".equals(i.state())).map(i -> nz(i.by())).reduce((a, b) -> b).orElse("")).orElse(""));
        if (j.graph() != null) {
            pkg.put("blueprintSource", j.graph().source());
            pkg.put("steps", j.graph().nodes().stream().filter(n -> "STEP".equals(n.kind())).map(n -> {
                var m = new LinkedHashMap<String, Object>();
                m.put("id", n.key());
                m.put("ordinal", n.ordinal());
                m.put("actor", nz(n.actor()));
                m.put("phase", nz(n.phase()));
                m.put("label", nz(n.title()));
                m.put("capability", nz(n.capability()));
                m.put("capabilityStatus", nz(n.capabilityStatus()));
                m.put("cost", n.cost());
                m.put("requires", n.requires());
                m.put("produces", n.produces());
                return m;
            }).toList());
        }
        pkg.put("gaps", r.gaps());
        // Audit item 8: what the hand-off rests on, and the accepted gaps not yet resolved that it counted as covered.
        promisesInto(pkg, r);
        chosenDesignInto(pkg, r);
        pkg.put("transactionPatterns", transactionPatterns(r));
        pkg.put("facets",r.facets().stream().map(f -> Map.of("code", f.code(), "status", f.status(),
                "evidence", f.evidence().stream().map(i -> nz(i.id())).toList())).toList());
        pkg.put("principles", j.stages().stream().filter(s -> s.key().equals("constitution")).findFirst().map(ExperienceJourneyService.Stage::principles).orElse(List.of()));
        pkg.put("verification", r.feasibility().checks().stream().map(c -> Map.of("check", c.key(), "ok", c.ok(), "detail", nz(c.detail()))).toList());
        pkg.put("approval", r.approval().checks().stream().map(c -> Map.of("check", c.key(), "ok", c.ok(), "detail", nz(c.detail()))).toList());
        return pkg;
    }

    /**
     * Audit item 8 (workstream G): {@code restsOn} (CAPABILITIES, PROMISES or MIXED; empty when no step was checked)
     * and {@code promisedCapabilities} — {count, iscPromised, gaps: [{gap, route, state, capability?, owner?}]} — into
     * the package or the hand-off's audit detail. The store writes the same into {@code rests_on} and
     * {@code promised_gaps} (V153). Ids, routes and function codes only: an agent reads them as they are.
     */
    /**
     * Audit C-3 (ADR-103 K): the design a person chose, as the builder is handed it — {@code chosenDesign: {ref, round,
     * decidedRound, basis, realisedBy}} — so what is built is named as the design that was chosen. Ids and codes only;
     * absent when no design is chosen.
     */
    static void chosenDesignInto(Map<String, Object> into, ExperienceJourneyService.Readiness r) {
        var d = r.chosenDesign();
        if (d == null) {
            return;
        }
        var m = new LinkedHashMap<String, Object>();
        m.put("ref", d.ref());
        m.put("round", d.round());
        m.put("decidedRound", d.decidedRound());
        m.put("basis", d.basis());
        m.put("realisedBy", d.realisedBy());
        into.put("chosenDesign", m);
    }

    static void promisesInto(Map<String, Object> into, ExperienceJourneyService.Readiness r) {
        into.put("restsOn", nz(r.readyOn()));
        var p = r.promisedCapabilities();
        var m = new LinkedHashMap<String, Object>();
        m.put("count", p.count());
        m.put("iscPromised", p.iscPromised());
        m.put("gaps", p.gaps().stream().map(g -> {
            var gm = new LinkedHashMap<String, Object>();
            gm.put("gap", g.gap());
            gm.put("route", g.route());
            gm.put("state", g.state());
            if (g.capability() != null) gm.put("capability", g.capability());
            if (g.owner() != null) gm.put("owner", g.owner());
            return (Map<String, Object>) gm;
        }).toList());
        into.put("promisedCapabilities", m);
    }

    /**
     * ADR-087: how value changes hands, whole — every confirmed transaction pattern behind the experience with its
     * parties, exchanges, steps (each with the journey step that carries it), money flow and settlement, trust
     * rules, dispute rules and risk carriers. The builder builds the money and the guarantees from this, not from
     * an id it has to recall.
     */
    static List<Map<String, Object>> transactionPatterns(ExperienceJourneyService.Readiness r) {
        var out = new ArrayList<Map<String, Object>>();
        for (var p : r.transactionPatterns()) {
            if (!"CONFIRMED".equals(p.state())) {
                continue;
            }
            var m = new LinkedHashMap<String, Object>();
            m.put("ref", p.ref());
            m.put("version", p.version());
            m.put("name", nz(p.name()));
            m.put("summary", nz(p.summary()));
            m.put("linked", nz(p.via()));
            m.put("confirmedBy", nz(p.confirmedBy()));
            m.put("parties", p.parties().stream().map(x -> Map.of("role", x.role(), "description", nz(x.description())))
                    .toList());
            m.put("exchanges", p.exchanges().stream().map(x -> Map.of("from", x.from(), "to", x.to(), "what", x.what(),
                    "when", nz(x.when()))).toList());
            m.put("flows", p.flows().stream().map(f -> {
                var flow = new LinkedHashMap<String, Object>();
                flow.put("flow", f.key());
                flow.put("actor", nz(f.actor()));
                flow.put("action", nz(f.action()));
                flow.put("kind", nz(f.kind()));
                flow.put("carriedBy", nz(f.coveredBy()));
                return flow;
            }).toList());
            m.put("moneyFlow", nz(p.moneyFlow()));
            m.put("settlement", nz(p.settlement()));
            m.put("trustRules", p.trustRules());
            m.put("disputeRules", p.disputeRules());
            m.put("riskCarriers", p.riskCarriers().stream().map(x -> Map.of("risk", x.risk(), "carriedBy", x.carriedBy()))
                    .toList());
            out.add(m);
        }
        return out;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
