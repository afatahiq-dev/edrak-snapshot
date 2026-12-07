package com.isc.edrak.manufacturing;

import com.isc.edrak.aspectauthority.CapabilityAuthorityProperties;
import com.isc.edrak.aspectauthority.gate.ConstitutionalGate;
import com.isc.edrak.aspectauthority.gate.ConstitutionalGateVerdicts;
import com.isc.edrak.aspectauthority.gate.GateVerdict;
import com.isc.edrak.assembly.AssemblyService;
import com.isc.edrak.assembly.CompositionDecision;
import com.isc.edrak.assembly.Journey;
import com.isc.edrak.capabilitycontext.CapabilityReferenceRepository;
import com.isc.edrak.capabilitygap.CapabilityGap;
import com.isc.edrak.capabilitygap.CapabilityGapService;
import com.isc.edrak.constitution.ConstitutionService;
import com.isc.edrak.decision.DecisionService;
import com.isc.edrak.domain.DomainRegistryService;
import com.isc.edrak.enrichment.EnrichmentDispatcher;
import com.isc.edrak.enrichment.EnrichmentKind;
import com.isc.edrak.experience.Experience;
import com.isc.edrak.experience.ExperienceRepository;
import com.isc.edrak.experience.ExperienceVersion;
import com.isc.edrak.experience.ExperienceVersionRepository;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.mcp.McpToolService;
import com.isc.edrak.review.ExperienceJourneyService;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.suggestion.HelixSuggestionRegister;
import com.isc.edrak.suggestion.HelixSuggestionView;
import com.isc.edrak.suggestion.SuggestionKind;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The manufacturing engine (ADR-093; owner, 31 October 2026: "I want EdrakQi and its peripherals to be an engine, not
 * to have hiccups everywhere").
 *
 * <p>Until then a confirmed experience stopped where the console left it. The drive — FILL_FACET, the acquisition
 * request, the insistence — ran only inside an agent's session; nothing drafted the journey, filed the gaps, or said
 * what the experience waited on and for whom, and Helix's suggestions reached the record only through a conversation
 * that took them up. EXP-00000059 waited on eleven things at once, and each landed on the owner as a blank question.
 *
 * <p>For each confirmed experience not yet handed over, the engine:
 * <ol>
 *   <li>reads its readiness exactly as the review page does, and names each blocker ({@link Blockers});</li>
 *   <li>drafts its journey from the confirmed transaction pattern when none is proposed ({@link AssemblyDraft}), and
 *       again when its own draft, untouched by any person, is not what it drafts now,
 *       proposed as EdrakQi through the same road an agent travels, so the EAL validator checks it, its declared gaps
 *       are filed as ISC's demand and the composition decision is drafted beside it;</li>
 *   <li>puts Helix's suggestions already on the record in front of the area's expert as drafts of the facets they fit
 *       ({@link FacetFit}), and asks Helix (FACET_DRAFT) only for what none fits;</li>
 *   <li>suggests who closes each gap ({@link GapRoutes});</li>
 *   <li>tells Labeeb and Nawaar, where they hold a conversation in the area, what the experience is missing — the
 *       existing insistence — and never waits on them;</li>
 *   <li>runs the critic, once nothing else blocks, and asks EdrakQi's constitutional gate, once it is ready (dry run
 *       stays as configured);</li>
 *   <li>keeps one task per blocker, with whom it waits on, the drafts in front of them and since when; closes it when
 *       the record no longer shows the blocker; raises it again on "What needs you" when it has waited too long.</li>
 * </ol>
 *
 * <p>It confirms nothing. Every draft is a proposal or a suggestion; every confirmation, every gap owned and the
 * hand-over stay a person's act.
 */
@Service
public class ManufacturingEngine {

    private static final Logger log = LoggerFactory.getLogger(ManufacturingEngine.class);

    /** Who the engine acts as: EdrakQi itself, the subject its other drafts carry. */
    public static final String ACTOR = "edrakqi";
    public static final String OBJECT = "MANUFACTURING_TASK";
    public static final String ACTION_OPENED = "MANUFACTURING_TASK_OPENED";
    public static final String ACTION_CLOSED = "MANUFACTURING_TASK_CLOSED";
    public static final String ACTION_NUDGED = "MANUFACTURING_TASK_NUDGED";
    public static final String ACTION_JOURNEY_DRAFTED = "MANUFACTURING_JOURNEY_DRAFTED";
    public static final String ACTION_SWEPT = "MANUFACTURING_SWEPT";
    public static final String ACTION_JOURNEY_REDRAFTED = "MANUFACTURING_JOURNEY_REDRAFTED";

    /** Why EdrakQi takes back its own earlier draft of a journey, its gaps and its decision. */
    public static final String REDRAFTED = "redrafted by the engine (drafter fix)";

    /** The blockers an area's expert answers, with a draft: facets, the outcome metric and the principles. */
    static final Set<String> EXPERT_KINDS = Set.of(Blockers.FACET, Blockers.OUTCOME_METRIC, Blockers.PRINCIPLES,
            Blockers.PRINCIPLE_EVIDENCE, Blockers.VISION_EVIDENCE);
    /** The expert kinds Helix is asked to draft (FACET_DRAFT); constitutional evidence is written by the expert (A5). */
    static final Set<String> DRAFTED_KINDS = Set.of(Blockers.FACET, Blockers.OUTCOME_METRIC, Blockers.PRINCIPLES);
    /** Ruling A5's kinds: constitutional evidence bound to the version. */
    static final Set<String> EVIDENCE_KINDS = Set.of(Blockers.PRINCIPLE_EVIDENCE, Blockers.VISION_EVIDENCE);

    private static final Pattern DECISION = Pattern.compile("DEC-[0-9]{8}");

    /** What one experience's walk found. */
    public record WalkResult(String experienceRef, long version, String readiness, List<ManufacturingTasks.Task> tasks,
                         List<String> did) {
    }

    /** What one sweep walked. */
    public record Sweep(String because, int walked, int opened, int closed, List<String> experiences) {
    }

    private final ExperienceJourneyService journeys;
    private final ExperienceRepository experiences;
    private final ExperienceVersionRepository versions;
    private final ManufacturingTasks tasks;
    private final AreaExperts experts;
    private final DomainRegistryService domains;
    private final ConstitutionService constitution;
    private final CapabilityReferenceRepository capabilities;
    private final ManufacturingProperties properties;
    private final AuditService audit;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final ObjectProvider<CapabilityGapService> gaps;
    private final ObjectProvider<HelixSuggestionRegister> suggestions;
    private final ObjectProvider<EnrichmentDispatcher> enrichment;
    private final ObjectProvider<McpToolService> tools;
    private final ObjectProvider<ConstitutionalGate> gate;
    private final ObjectProvider<ConstitutionalGateVerdicts> verdicts;
    private final ObjectProvider<CapabilityAuthorityProperties> switches;
    private final ObjectProvider<CustomerSide> customerSide;
    private final ObjectProvider<AssemblyService> assemblies;
    private final ObjectProvider<DecisionService> decisions;

    private com.isc.edrak.enrichment.EnrichmentProperties enrichmentCeiling;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setEnrichmentCeiling(com.isc.edrak.enrichment.EnrichmentProperties enrichment) {
        this.enrichmentCeiling = enrichment;
    }

    public ManufacturingEngine(ExperienceJourneyService journeys, ExperienceRepository experiences,
                               ExperienceVersionRepository versions, ManufacturingTasks tasks, AreaExperts experts,
                               DomainRegistryService domains, ConstitutionService constitution,
                               CapabilityReferenceRepository capabilities, ManufacturingProperties properties,
                               AuditService audit, JdbcTemplate jdbc, PlatformTransactionManager transactions,
                               Clock clock, ObjectProvider<CapabilityGapService> gaps,
                               ObjectProvider<HelixSuggestionRegister> suggestions,
                               ObjectProvider<EnrichmentDispatcher> enrichment, ObjectProvider<McpToolService> tools,
                               ObjectProvider<ConstitutionalGate> gate,
                               ObjectProvider<ConstitutionalGateVerdicts> verdicts,
                               ObjectProvider<CapabilityAuthorityProperties> switches,
                               ObjectProvider<CustomerSide> customerSide,
                               ObjectProvider<AssemblyService> assemblies,
                               ObjectProvider<DecisionService> decisions) {
        this.journeys = journeys;
        this.experiences = experiences;
        this.versions = versions;
        this.tasks = tasks;
        this.experts = experts;
        this.domains = domains;
        this.constitution = constitution;
        this.capabilities = capabilities;
        this.properties = properties;
        this.audit = audit;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(transactions);
        this.clock = clock;
        this.gaps = gaps;
        this.suggestions = suggestions;
        this.enrichment = enrichment;
        this.tools = tools;
        this.gate = gate;
        this.verdicts = verdicts;
        this.switches = switches;
        this.customerSide = customerSide;
        this.assemblies = assemblies;
        this.decisions = decisions;
    }

    static CallerIdentity system() {
        return CallerIdentity.system(ACTOR);
    }

    // ── the sweep ─────────────────────────────────────────────────────────────

    /**
     * Every confirmed experience not yet handed over, the ones waiting longest first, at most the cap. One that cannot
     * be walked is logged and the rest go on.
     */
    public Sweep sweep(String because) {
        var walked = new ArrayList<String>();
        var opened = 0;
        var closed = 0;
        for (var ref : candidates()) {
            try {
                var before = tasks.live(ref).size();
                var r = walk(ref);
                walked.add(ref);
                var after = r.tasks().size();
                opened += Math.max(0, after - before);
                closed += Math.max(0, before - after);
            } catch (RuntimeException failed) {
                log.warn("The manufacturing engine could not walk {} ({}): {}", ref, because, failed.getMessage());
            }
        }
        var result = new Sweep(because, walked.size(), opened, closed, List.copyOf(walked));
        tx.executeWithoutResult(status -> audit.recordAllowed(system(), ACTION_SWEPT, OBJECT, null, null, null,
                Map.of("because", String.valueOf(because), "walked", walked.size())));
        return result;
    }

    /** Confirmed experiences, those with a live task first (longest-waiting), then the rest, newest first; capped. */
    List<String> candidates() {
        var out = new LinkedHashSet<String>(tasks.experiencesWaiting());
        out.addAll(jdbc.queryForList("SELECT e.public_id FROM experience e JOIN experience_version v "
                + "ON v.experience_id = e.id WHERE v.state = 'CONFIRMED' ORDER BY v.validated_at DESC NULLS LAST",
                String.class));
        return out.stream().limit(properties.cap()).toList();
    }

    /**
     * Walks one experience: what blocks it, what the engine can draft or ask for, and the tasks as they now stand.
     * Each draft is its own transaction, so one refused never undoes another.
     */
    public WalkResult walk(String reference) {
        var experience = experiences.findByPublicId(reference).or(() -> experiences.findByCode(reference))
                .orElseThrow(() -> new com.isc.edrak.experience.ExperienceNotFoundException(reference));
        var ref = experience.getPublicId();
        var confirmed = confirmedVersion(experience);
        var now = clock.instant();
        var did = new ArrayList<String>();
        if (confirmed == null) {
            closeAll(ref, "the experience has no confirmed version", now);
            return new WalkResult(ref, 0, "NOT_CONFIRMED", List.of(), List.of());
        }
        var journey = journeys.journeyAsRecorded(ref, system());
        if (journey.readiness() != null && "HANDED_OVER".equals(journey.readiness().state())) {
            closeAll(ref, "handed over to the builder", now);
            return new WalkResult(ref, journey.version(), "HANDED_OVER", List.of(), List.of());
        }
        var blockers = blockers(experience, journey);

        // The journey: drafted from the confirmed pattern when nothing is proposed yet, or drafted again when EdrakQi's
        // own draft, still waiting and untouched by any person, is not what it drafts now.
        if (has(blockers, Blockers.ASSEMBLY) && properties.draftAssembly()) {
            var drafted = draftJourney(experience, confirmed, journey);
            if (drafted != null) {
                did.add("drafted the journey " + drafted);
                journey = journeys.journeyAsRecorded(ref, system());
                blockers = blockers(experience, journey);
            }
        }
        // ADR-100 part C: the design alternatives, drafted from the record and compared again when the pain changes.
        if (alternatives != null) {
            did.addAll(alternatives.draft(experience, confirmed, journey));
        }
        // The critic, once nothing but the critic and the gate stands between it and ready. Constitutional evidence
        // (ruling A5) is not readiness: it is the gate's, so it never keeps the critic from running.
        if (has(blockers, Blockers.CRITIC) && blockers.stream().allMatch(ManufacturingEngine::afterReadiness)) {
            // A critique of the same version and journey that stands is reused: the critic is not re-run every sweep.
            journey = journeys.journey(ref, system(), false);
            did.add("ran the critic");
            blockers = blockers(experience, journey);
        }
        // The gate, once ready: EdrakQi's own verification, dry run as configured.
        if (has(blockers, Blockers.GATE) && gateOn()) {
            try {
                var verdict = gate.getObject().evaluate(ref, null, "the manufacturing engine", true);
                verdict.ifPresent(v -> did.add("asked the constitutional gate: " + v.verdict()));
                blockers = blockers(experience, journey);
            } catch (RuntimeException failed) {
                log.warn("The constitutional gate did not judge {}: {}", ref, failed.getMessage());
            }
        }

        var readings = readings(experience, confirmed, journey, blockers, did);
        var live = tasks.live(ref);
        var keys = new LinkedHashSet<String>();
        var standing = new ArrayList<ManufacturingTasks.Task>();
        for (var reading : readings) {
            keys.add(reading.blocker());
            var up = tx.execute(status -> {
                var u = tasks.upsert(reading, now);
                if (u.opened()) {
                    audit.recordAllowed(system(), ACTION_OPENED, OBJECT, u.task().id(), u.task().publicId(), null,
                            Map.of("experience", ref, "blocker", reading.blocker(), "assignees", reading.assignees(),
                                    "state", reading.state().name()));
                }
                return u;
            });
            standing.add(up.task());
        }
        var readiness = journey.readiness();
        for (var t : live) {
            if (!keys.contains(t.blocker())) {
                tx.executeWithoutResult(status -> {
                    tasks.close(t.id(), "the record no longer shows it", now);
                    // ADR-093 amendment 2: the acquisition requests for a facet the record now covers close with it.
                    var acquisitions = registers == null ? List.<GapRegisters.Closed>of()
                            : registers.closeWithTask(t, readiness, system());
                    var detail = new LinkedHashMap<String, Object>(Map.of("experience", ref, "blocker", t.blocker()));
                    if (!acquisitions.isEmpty()) {
                        detail.put("acquisitionsClosed", acquisitions.stream().map(GapRegisters.Closed::acquisition)
                                .toList());
                    }
                    audit.recordAllowed(system(), ACTION_CLOSED, OBJECT, t.id(), t.publicId(), null, detail);
                });
            }
        }
        nudge(standing, now);
        var state = journey.readiness() == null ? "NOT_READY" : journey.readiness().state();
        return new WalkResult(ref, journey.version(), state, tasks.live(ref), List.copyOf(did));
    }

    private List<Blockers.Blocker> blockers(Experience experience, ExperienceJourneyService.Journey journey) {
        var service = gaps.getIfAvailable();
        var filed = service == null ? List.<CapabilityGap>of() : List.copyOf(service.byStep(experience.getId()).values());
        GateVerdict latest = null;
        var store = verdicts.getIfAvailable();
        if (store != null) {
            latest = store.latest(experience.getPublicId()).orElse(null);
        }
        var out = new ArrayList<>(Blockers.of(journey, filed, latest, gateOn()));
        // Ruling A5: while the gate is on, each principle named and each vision statement that applies needs
        // confirmed evidence bound to the version the experience stands on; each without it is a blocker.
        var needs = requirements;
        var confirmed = confirmedVersion(experience);
        if (needs != null && gateOn() && confirmed != null && confirmed.getVersion() == journey.version()) {
            needs.unmet(experience.getPublicId(), confirmed).forEach(u -> {
                out.add(u.blocker());
                unmetRequirements.put(experience.getPublicId() + "|" + u.blocker().key(), u.requirement());
            });
        }
        return List.copyOf(out);
    }

    private ConstitutionalRequirements requirements;
    private GapRegisters registers;
    /** ADR-100 part C: who drafts and compares the design alternatives; absent where no context wires it. */
    private AlternativeDrafts alternatives;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setAlternativeDrafts(AlternativeDrafts alternatives) {
        this.alternatives = alternatives;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setGapRegisters(GapRegisters registers) {
        this.registers = registers;
    }

    /** What each unmet requirement asks a ruling to file, by experience and blocker, for the task's suggestion. */
    private final Map<String, Map<String, Object>> unmetRequirements = new java.util.concurrent.ConcurrentHashMap<>();

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setConstitutionalRequirements(ConstitutionalRequirements requirements) {
        this.requirements = requirements;
    }

    private boolean gateOn() {
        var s = switches.getIfAvailable();
        return s != null && s.on() && gate.getIfAvailable() != null;
    }

    /** The blockers that stand once readiness is otherwise met: the critic, the gate, and the gate's evidence (A5). */
    static boolean afterReadiness(Blockers.Blocker b) {
        return Blockers.CRITIC.equals(b.kind()) || Blockers.GATE.equals(b.kind()) || EVIDENCE_KINDS.contains(b.kind());
    }

    private static boolean has(List<Blockers.Blocker> blockers, String kind) {
        return blockers.stream().anyMatch(b -> kind.equals(b.kind()));
    }

    private ExperienceVersion confirmedVersion(Experience experience) {
        return versions.findByExperienceIdAndState(experience.getId(), LifecycleState.CONFIRMED).orElse(null);
    }

    private void closeAll(String ref, String because, Instant now) {
        for (var t : tasks.live(ref)) {
            tx.executeWithoutResult(status -> {
                tasks.close(t.id(), because, now);
                audit.recordAllowed(system(), ACTION_CLOSED, OBJECT, t.id(), t.publicId(), null,
                        Map.of("experience", ref, "blocker", t.blocker(), "because", because));
            });
        }
    }

    // ── the journey ───────────────────────────────────────────────────────────

    /** Whether the experience has no journey proposed or confirmed at all. */
    private boolean noAssembly(Experience experience) {
        var n = jdbc.queryForObject("SELECT count(*) FROM assembly a JOIN assembly_version v ON v.assembly_id = a.id "
                + "WHERE a.experience_id = ? AND v.state IN ('PROPOSED', 'CONFIRMED')", Long.class, experience.getId());
        return n == null || n == 0;
    }

    /**
     * The journey drafted from the first confirmed pattern behind the experience; null when there is none to follow, or
     * when a journey stands that the engine does not draft again.
     *
     * <p>Self-correction (amendment of 31 October 2026). When the only journey standing is EdrakQi's own draft, still
     * PROPOSED, and no person has decided anything on it (no confirmation, no gap owned or declined, no composition
     * decision confirmed), and the draft EdrakQi makes now is not that one, EdrakQi takes its own back and proposes the
     * new one, in one transaction: the OPEN gaps it filed for steps the new draft no longer has are WITHDRAWN, the old
     * version and its composition decision are REJECTED, each with the reason {@value #REDRAFTED}, audited. Anything a
     * person proposed, accepted or confirmed is never touched: the engine then leaves the journey as it stands.
     */
    private String draftJourney(Experience experience, ExperienceVersion version,
                                ExperienceJourneyService.Journey journey) {
        var mcp = tools.getIfAvailable();
        if (mcp == null || journey.readiness() == null) {
            return null;
        }
        var pattern = journey.readiness().transactionPatterns().stream()
                .filter(p -> "CONFIRMED".equals(p.state())).findFirst().orElse(null);
        if (pattern == null) {
            return null;
        }
        final AssemblyDraft.Draft draft;
        try {
            draft = AssemblyDraft.compose(pattern.ref(), pattern.name(), pattern.steps(), pattern.exchanges(),
                    pattern.disputeRules(), version.getCapabilityRefs(), this::registered);
        } catch (RuntimeException nothing) {
            log.warn("EdrakQi could not draft the journey of {}: {}", experience.getPublicId(), nothing.getMessage());
            return null;
        }
        var principles = constitution.confirmedPrinciples(version.getPrincipleCodes()).stream()
                .map(p -> p.getPrinciple().getCode()).toList();
        OwnDraft own = null;
        if (!noAssembly(experience)) {
            own = ownDraft(experience);
            if (own == null || own.body().equals(body(Journey.eal(experience.getCode(), version.getVersion(),
                    draft.intent(), principles, null, draft.steps(), draft.success())))) {
                return null;
            }
        }
        var earlier = own;
        try {
            var proposal = tx.execute(status -> {
                var drafted = List.<String>of();
                if (earlier != null) {
                    var keep = new java.util.HashSet<String>();
                    draft.steps().forEach(s -> keep.add(s.id()));
                    gaps.getObject().withdrawForRedraft(experience.getId(), earlier.assembly(), keep, REDRAFTED,
                            system());
                    for (var v : earlier.versions()) {
                        assemblies.getObject().withdrawOwnDraft(earlier.assembly(), v, REDRAFTED, system());
                    }
                    drafted = ownDecisions(experience, earlier);
                }
                var p = mcp.proposeJourney(experience.getPublicId(), draft.intent(), principles, null, draft.steps(),
                        draft.success(), "EdrakQi drafted the journey from the confirmed transaction pattern "
                                + pattern.ref() + " so the experience can be built; a person with authority over its "
                                + "area confirms it or corrects it (ADR-093).", null, null, pattern.ref(), system());
                if (earlier != null) {
                    if (p == null || !p.valid()) {
                        // Never trade a standing draft for one the validator refuses: all of it is undone.
                        throw new IllegalStateException("the new draft is not valid: "
                                + (p == null ? "nothing was proposed" : p.validation()));
                    }
                    for (var d : drafted) {
                        decisions.getObject().withdrawOwnDraft(d, REDRAFTED, system());
                    }
                }
                return p;
            });
            if (proposal == null) {
                return null;
            }
            var said = proposal.assembly() + " v" + proposal.version();
            tx.executeWithoutResult(status -> audit.recordAllowed(system(),
                    earlier == null ? ACTION_JOURNEY_DRAFTED : ACTION_JOURNEY_REDRAFTED, OBJECT, null,
                    proposal.assembly(), proposal.version(), detail("experience", experience.getPublicId(),
                            "transactionPattern", pattern.ref(), "steps", draft.steps().size(),
                            "branch", draft.branch(), "valid", proposal.valid(),
                            "compositionDecision", proposal.compositionDecision(),
                            "replaces", earlier == null ? null : earlier.assembly() + " v" + earlier.versions(),
                            "reason", earlier == null ? null : REDRAFTED)));
            return earlier == null ? said : said + ", replacing its own draft " + earlier.assembly() + " v"
                    + earlier.versions().getLast();
        } catch (RuntimeException refused) {
            log.warn("EdrakQi could not draft the journey of {}: {}", experience.getPublicId(), refused.getMessage());
            return null;
        }
    }

    /** EdrakQi's own draft of a journey, still waiting: the assembly, its PROPOSED versions, the newest one's body. */
    record OwnDraft(String assembly, List<Long> versions, String body) {
    }

    /**
     * The journey standing for the experience when it is EdrakQi's own draft that no person has touched: every version
     * still PROPOSED is EdrakQi's, none was ever confirmed, no gap of the experience was decided by a person and no
     * composition decision confirmed. Null otherwise.
     */
    private OwnDraft ownDraft(Experience experience) {
        var rows = jdbc.queryForList("SELECT a.public_id, v.version, v.state, v.created_by, v.eal_document "
                + "FROM assembly a JOIN assembly_version v ON v.assembly_id = a.id WHERE a.experience_id = ? "
                + "ORDER BY v.version", experience.getId());
        var proposed = new ArrayList<Long>();
        String assembly = null;
        String body = null;
        for (var r : rows) {
            var state = String.valueOf(r.get("state"));
            if ("CONFIRMED".equals(state) || "SUPERSEDED".equals(state) || "ARCHIVED".equals(state)) {
                return null;
            }
            if ("PROPOSED".equals(state)) {
                if (!ACTOR.equals(r.get("created_by"))) {
                    return null;
                }
                assembly = String.valueOf(r.get("public_id"));
                proposed.add(((Number) r.get("version")).longValue());
                body = body(String.valueOf(r.get("eal_document")));
            }
        }
        if (proposed.isEmpty()) {
            return null;
        }
        var decidedGaps = jdbc.queryForObject("SELECT count(*) FROM capability_gap WHERE experience_id = ? "
                + "AND (decided_by IS NOT NULL OR state IN ('ACCEPTED', 'RESOLVED', 'DECLINED'))", Long.class,
                experience.getId());
        var confirmedDecisions = jdbc.queryForObject("SELECT count(*) FROM decision_record WHERE experience_id = ? "
                + "AND state IN ('CONFIRMED', 'SUPERSEDED', 'ARCHIVED') AND title LIKE ?", Long.class,
                experience.getId(), CompositionDecision.TITLE_PREFIX + "%");
        if ((decidedGaps != null && decidedGaps > 0) || (confirmedDecisions != null && confirmedDecisions > 0)) {
            return null;
        }
        return new OwnDraft(assembly, List.copyOf(proposed), body);
    }

    /** The composition decisions EdrakQi drafted beside its own draft, still PROPOSED. */
    private List<String> ownDecisions(Experience experience, OwnDraft draft) {
        var out = new ArrayList<String>();
        for (var v : draft.versions()) {
            out.addAll(jdbc.queryForList("SELECT public_id FROM decision_record WHERE experience_id = ? "
                            + "AND state = 'PROPOSED' AND created_by = ? AND title LIKE ? AND context LIKE ?",
                    String.class, experience.getId(), CompositionDecision.DRAFTED_BY,
                    CompositionDecision.TITLE_PREFIX + "%", "% proposed as " + draft.assembly() + " v" + v + ",%"));
        }
        return out.stream().distinct().toList();
    }

    /** What a journey composes, from its steps on: the experience's version and principles are not the draft. */
    static String body(String eal) {
        var at = eal.indexOf("\nassembly:\n");
        return at < 0 ? eal.strip() : eal.substring(at).strip();
    }

    private boolean registered(String ref) {
        return capabilities.findByRegistryId(ref).isPresent() || capabilities.findByPublicId(ref).isPresent();
    }

    /** The journey of the experience as it stands: the confirmed version, else the latest proposed. */
    private List<String> assemblyRefs(Experience experience, String state) {
        return jdbc.queryForList("SELECT a.public_id || ' v' || v.version FROM assembly a JOIN assembly_version v "
                + "ON v.assembly_id = a.id WHERE a.experience_id = ? AND v.state = ? ORDER BY v.version DESC LIMIT 1",
                String.class, experience.getId(), state);
    }

    // ── the readings ──────────────────────────────────────────────────────────

    private List<ManufacturingTasks.Reading> readings(Experience experience, ExperienceVersion version,
                                                      ExperienceJourneyService.Journey journey,
                                                      List<Blockers.Blocker> blockers, List<String> did) {
        var ref = experience.getPublicId();
        var areas = List.copyOf(version.getDomainCodes());
        var classification = version.getClassification().name();
        var named = experts.of(areas).stream().map(e -> "person:" + e.personSub()).distinct().toList();
        var authority = authorities(areas, version.getOwnerFunction());
        var live = new LinkedHashMap<String, ManufacturingTasks.Task>();
        tasks.live(ref).forEach(t -> live.put(t.blocker(), t));

        // A newer version naming the principles waits for a person: the expert is not asked again meanwhile.
        var principlesPending = versions.findByExperienceIdOrderByVersionAsc(experience.getId()).stream()
                .anyMatch(v -> v.getVersion() > version.getVersion() && v.getState() == LifecycleState.PROPOSED
                        && !v.getPrincipleCodes().isEmpty());
        if (principlesPending) {
            blockers = blockers.stream().map(b -> Blockers.PRINCIPLES.equals(b.kind()) ? new Blockers.Blocker(b.key(),
                    b.kind(), b.subject(), "a newer version names the principles and waits for a person with authority "
                    + "over the area to confirm it", true) : b).toList();
        }
        // Helix's suggestions on the record that fit what the expert is asked for, and what is left to ask.
        var fitting = fitting(ref, areas);
        var drafts = new LinkedHashMap<String, List<String>>();
        var unanswered = new ArrayList<String>();
        for (var b : blockers) {
            // A contradicted facet is not drafted again: what covers it stands, and the contradiction is resolved.
            if (!DRAFTED_KINDS.contains(b.kind()) || b.proposed() || b.isContradiction()) {
                continue;
            }
            var code = draftCode(b);
            var task = live.get(b.key());
            var rejected = task == null ? List.<String>of() : tasks.rejected(task.id());
            var refs = fitting.getOrDefault(code, List.of()).stream().filter(r -> !rejected.contains(r)).toList();
            drafts.put(b.key(), refs);
            if (refs.isEmpty()) {
                unanswered.add(code);
            }
        }
        var asked = askHelix(experience, version, unanswered, did);

        // The people the customer-side agents talk to in the area are asked too, where there are any.
        var relayed = List.<String>of();
        var facetsMissing = blockers.stream().anyMatch(b -> Blockers.FACET.equals(b.kind()) && !b.proposed()
                && !b.isContradiction());
        var side = customerSide.getIfAvailable();
        if (facetsMissing && side != null) {
            relayed = side.insist(ref, areas, journey.version());
        }

        var out = new ArrayList<ManufacturingTasks.Reading>();
        for (var b : blockers) {
            var refs = new ArrayList<String>();
            var state = ManufacturingTasks.State.OPEN;
            String assigneeKind;
            List<String> assignees;
            Map<String, Object> suggested = new LinkedHashMap<>();
            switch (b.kind()) {
                case Blockers.FACET, Blockers.OUTCOME_METRIC, Blockers.PRINCIPLES -> {
                    if (b.isContradiction()) {
                        // ADR-093 amendment 2: the area's expert (else its authority) resolves the contradiction.
                        assigneeKind = named.isEmpty() ? "AUTHORITY" : "AREA_EXPERT";
                        assignees = named.isEmpty() ? authority : named;
                        var sides = new ArrayList<Map<String, Object>>();
                        for (var c : b.contradicted()) {
                            if (!refs.contains(c.relationship())) {
                                refs.add(c.relationship());
                            }
                            var one = new LinkedHashMap<String, Object>();
                            one.put("relationship", c.relationship());
                            one.put("covering", c.covering());
                            one.put("other", c.other());
                            one.put("withheld", c.withheld());
                            sides.add(one);
                        }
                        suggested.put("contradictions", sides);
                    } else if (b.proposed()) {
                        // Something stands for it; a person with authority over the area confirms it.
                        assigneeKind = "AUTHORITY";
                        assignees = authority;
                        state = ManufacturingTasks.State.WAITING;
                    } else {
                        assigneeKind = named.isEmpty() ? "AUTHORITY" : "AREA_EXPERT";
                        assignees = named.isEmpty() ? authority : named;
                        refs.addAll(drafts.getOrDefault(b.key(), List.of()));
                        var enr = asked.get(draftCode(b));
                        if (!refs.isEmpty()) {
                            state = ManufacturingTasks.State.DRAFTED;
                        } else if (enr != null) {
                            refs.add(enr.publicId());
                            state = "PENDING".equals(enr.status()) || "RUNNING".equals(enr.status())
                                    ? ManufacturingTasks.State.WAITING : ManufacturingTasks.State.OPEN;
                            suggested.put("helix", enr.status());
                        }
                        if (Blockers.FACET.equals(b.kind()) && !relayed.isEmpty()) {
                            refs.addAll(relayed);
                            suggested.put("customerSide", relayed);
                        }
                    }
                }
                case Blockers.TRANSACTION_PATTERN -> {
                    assigneeKind = "NAWAAR";
                    assignees = with("agent:nawaar", authority);
                    var proposed = journey.readiness().transactionPatterns().stream()
                            .filter(p -> "PROPOSED".equals(p.state())).map(p -> p.ref() + " v" + p.version()).toList();
                    refs.addAll(proposed);
                    state = proposed.isEmpty() ? ManufacturingTasks.State.OPEN : ManufacturingTasks.State.WAITING;
                }
                case Blockers.ASSEMBLY -> {
                    var proposed = assemblyRefs(experience, "PROPOSED");
                    if (!proposed.isEmpty()) {
                        refs.addAll(proposed);
                        state = ManufacturingTasks.State.DRAFTED;
                        assigneeKind = "AUTHORITY";
                        assignees = authority;
                    } else if (noAssembly(experience)) {
                        // Nothing to draft from until a transaction pattern is confirmed.
                        state = ManufacturingTasks.State.WAITING;
                        assigneeKind = "EDRAKQI";
                        assignees = with("agent:edrakqi", authority);
                    } else {
                        refs.addAll(assemblyRefs(experience, "CONFIRMED"));
                        assigneeKind = "AUTHORITY";
                        assignees = authority;
                    }
                }
                case Blockers.DECISIONS -> {
                    var m = DECISION.matcher(b.detail());
                    while (m.find()) {
                        refs.add(m.group());
                    }
                    assigneeKind = "AUTHORITY";
                    assignees = authority;
                    state = refs.isEmpty() ? ManufacturingTasks.State.OPEN : ManufacturingTasks.State.DRAFTED;
                }
                case Blockers.GAP -> {
                    var gap = gaps.getIfAvailable() == null ? null
                            : gaps.getObject().byStep(experience.getId()).values().stream()
                            .filter(g -> g.getPublicId().equals(b.subject())).findFirst().orElse(null);
                    var suggestion = gap == null ? null : GapRoutes.suggest(gap, version.getOwnerFunction());
                    assigneeKind = "FUNCTION";
                    assignees = suggestion == null ? List.of("function:KNOWLEDGE_OFFICE")
                            : with("function:" + suggestion.ownerFunction(), List.of("function:KNOWLEDGE_OFFICE"));
                    if (suggestion != null) {
                        suggested.putAll(suggestion.asMap());
                        state = ManufacturingTasks.State.DRAFTED;
                    }
                    refs.add(b.subject());
                }
                case Blockers.CRITIC -> {
                    assigneeKind = "AUTHORITY";
                    assignees = authority;
                    state = blockers.stream().allMatch(ManufacturingEngine::afterReadiness) ? ManufacturingTasks.State.OPEN
                            : ManufacturingTasks.State.WAITING;
                }
                case Blockers.GATE -> {
                    assigneeKind = "AUTHORITY";
                    assignees = authority;
                    state = ManufacturingTasks.State.WAITING;
                }
                case Blockers.PRINCIPLE_EVIDENCE, Blockers.VISION_EVIDENCE -> {
                    // Ruling A5: the area's expert, else its authority, writes the evidence; a person confirms it.
                    assigneeKind = named.isEmpty() ? "AUTHORITY" : "AREA_EXPERT";
                    assignees = named.isEmpty() ? authority : named;
                    var requirement = unmetRequirements.remove(ref + "|" + b.key());
                    if (requirement != null) {
                        suggested.putAll(requirement);
                    }
                }
                default -> {
                    assigneeKind = "AUTHORITY";
                    assignees = authority;
                }
            }
            out.add(new ManufacturingTasks.Reading(ref, journey.version(), b.key(), b.kind(), b.subject(), b.detail(),
                    state, assigneeKind, assignees, areas, classification, List.copyOf(refs), suggested));
        }
        return out;
    }

    /** The code a draft is filed under for an expert blocker: the facet, the outcome metric or the principles. */
    static String draftCode(Blockers.Blocker b) {
        return switch (b.kind()) {
            case Blockers.OUTCOME_METRIC -> EnrichmentKind.DRAFT_OUTCOME_METRIC;
            case Blockers.PRINCIPLES -> EnrichmentKind.DRAFT_PRINCIPLES;
            default -> b.subject();
        };
    }

    /** Helix's knowledge suggestions for the experience or its areas, by the code they serve as a draft for. */
    Map<String, List<String>> fitting(String experienceRef, List<String> areas) {
        var register = suggestions.getIfAvailable();
        var out = new LinkedHashMap<String, List<String>>();
        if (register == null) {
            return out;
        }
        var seen = new LinkedHashMap<String, HelixSuggestionView>();
        register.list(new HelixSuggestionRegister.Filter(null, experienceRef, SuggestionKind.KNOWLEDGE, null, 200),
                system()).forEach(s -> seen.putIfAbsent(s.ref(), s));
        for (var area : areas) {
            register.list(new HelixSuggestionRegister.Filter(area, null, SuggestionKind.KNOWLEDGE, null, 200),
                    system()).stream()
                    // Another experience's facet draft is about that experience, not this one.
                    .filter(s -> s.experienceRef() == null || s.experienceRef().equals(experienceRef)
                            || s.detail() == null || s.detail().get("facetCode") == null)
                    .forEach(s -> seen.putIfAbsent(s.ref(), s));
        }
        for (var s : seen.values()) {
            var code = FacetFit.facetOf(s);
            if (code != null) {
                out.computeIfAbsent(code, k -> new ArrayList<>()).add(s.ref());
            }
        }
        // At most three drafts a facet, the newest first: the expert reads them, not a pile.
        out.replaceAll((k, v) -> v.reversed().stream().limit(3).toList());
        return out;
    }

    /** Asks Helix for the codes nothing fits; the request that stands for them, by code. */
    private Map<String, com.isc.edrak.enrichment.actor.EnrichmentWork.Asked> askHelix(
            Experience experience, ExperienceVersion version, List<String> codes, List<String> did) {
        var out = new LinkedHashMap<String, com.isc.edrak.enrichment.actor.EnrichmentWork.Asked>();
        var dispatcher = enrichment.getIfAvailable();
        if (codes.isEmpty() || dispatcher == null || !properties.helixDrafts()) {
            return out;
        }
        // What Helix was already asked about this version and has not refused: never asked again, whatever it said.
        var fresh = new ArrayList<String>();
        for (var code : codes) {
            var standing = askedBefore(experience, version, code);
            if (standing != null) {
                out.put(code, standing);
            } else {
                fresh.add(code);
            }
        }
        if (fresh.isEmpty()) {
            return out;
        }
        codes = fresh;
        var choices = new ArrayList<Map<String, String>>();
        if (codes.contains(EnrichmentKind.DRAFT_PRINCIPLES)) {
            for (var p : constitution.confirmedPrinciples()) {
                // C-10: a principle's title goes to Helix only within its ceiling.
                if (enrichmentCeiling != null && !enrichmentCeiling.admits(p.getClassification())) {
                    continue;
                }
                choices.add(Map.of("code", p.getPrinciple().getCode(), "title", Objects.toString(p.getTitle(), "")));
            }
        }
        var asked = dispatcher.draftFacets(experience.getId(), version.getVersion(), codes, choices,
                properties.helixPatience());
        if (!asked.isEmpty()) {
            did.add("asked Helix to draft " + String.join(", ", codes) + " (" + asked.getFirst().publicId() + ")");
            codes.forEach(c -> out.put(c, asked.getFirst()));
        }
        return out;
    }

    /**
     * The engine's latest ask of Helix about this version that named the code and was sent or is on its way (ANSWERED,
     * PENDING, RUNNING); null when none was, or the ask waited for the allowance or failed (asked again as a retry).
     */
    private com.isc.edrak.enrichment.actor.EnrichmentWork.Asked askedBefore(Experience experience,
                                                                            ExperienceVersion version, String code) {
        return jdbc.query("SELECT id, public_id, status FROM enrichment_request WHERE kind = 'FACET_DRAFT' "
                        + "AND experience_id = ? AND experience_version = ? AND status IN ('ANSWERED', 'PENDING', 'RUNNING') "
                        + "AND ? = ANY(string_to_array(input->>'facets', ',')) ORDER BY requested_at DESC LIMIT 1",
                (rs, i) -> new com.isc.edrak.enrichment.actor.EnrichmentWork.Asked(rs.getObject("id", java.util.UUID.class),
                        rs.getString("public_id"), "FACET_DRAFT", rs.getString("status"), false),
                experience.getId(), (int) version.getVersion(), code).stream().findFirst().orElse(null);
    }

    /** Who confirms in these areas, as the domain registry names them; the Knowledge Office always among them. */
    private List<String> authorities(List<String> areas, String ownerFunction) {
        var out = new LinkedHashSet<String>();
        for (var d : domains.confirmedDomains()) {
            if (areas.contains(d.getDomain().getCode()) && d.getConfirmationAuthorities() != null) {
                d.getConfirmationAuthorities().forEach(f -> out.add("function:" + f.toUpperCase(Locale.ROOT)));
            }
        }
        if (out.isEmpty() && ownerFunction != null && !ownerFunction.isBlank()) {
            out.add("function:" + ownerFunction.strip().toUpperCase(Locale.ROOT));
        }
        out.add("function:KNOWLEDGE_OFFICE");
        return List.copyOf(out);
    }

    private static List<String> with(String first, List<String> rest) {
        var out = new LinkedHashSet<String>();
        out.add(first);
        out.addAll(rest);
        return List.copyOf(out);
    }

    // ── nudges ────────────────────────────────────────────────────────────────

    /**
     * A task waiting longer than the nudge allows is raised again — on "What needs you", never by a message outside
     * EdrakQi — and again each time as long passes once more.
     */
    private void nudge(List<ManufacturingTasks.Task> standing, Instant now) {
        var after = properties.nudgeAfter();
        for (var t : standing) {
            if (!t.live() || t.since().plus(after).isAfter(now)
                    || (t.lastNudgedAt() != null && t.lastNudgedAt().plus(after).isAfter(now))) {
                continue;
            }
            tx.executeWithoutResult(status -> {
                tasks.nudged(t.id(), now);
                audit.recordAllowed(system(), ACTION_NUDGED, OBJECT, t.id(), t.publicId(), null,
                        Map.of("experience", t.experienceRef(), "blocker", t.blocker(), "since", t.since().toString(),
                                "assignees", t.assignees()));
            });
        }
    }

    private static Map<String, Object> detail(Object... kv) {
        var out = new LinkedHashMap<String, Object>();
        for (var i = 0; i + 1 < kv.length; i += 2) {
            if (kv[i + 1] != null) {
                out.put(String.valueOf(kv[i]), kv[i + 1]);
            }
        }
        return out;
    }
}
