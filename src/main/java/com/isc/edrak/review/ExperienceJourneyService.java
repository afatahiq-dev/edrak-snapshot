package com.isc.edrak.review;

import com.isc.edrak.assembly.AssemblyNode;
import com.isc.edrak.capabilitycontext.CapabilityReferenceRepository;
import com.isc.edrak.common.QuotedData;
import com.isc.edrak.constitution.ConstitutionService;
import com.isc.edrak.critic.CritiqueReport;
import com.isc.edrak.critic.ExperienceCritic;
import com.isc.edrak.decision.DecisionRecord;
import com.isc.edrak.decision.DecisionRecordRepository;
import com.isc.edrak.experience.ExperienceLifecycleService;
import com.isc.edrak.experience.ExperienceRepository;
import com.isc.edrak.experience.ExperienceVersion;
import com.isc.edrak.experience.ExperienceVersionRepository;
import com.isc.edrak.governance.AuditEventRepository;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.knowledge.KnowledgeEntryRepository;
import com.isc.edrak.knowledge.KnowledgeVersionRepository;
import com.isc.edrak.outcome.OutcomeDefinitionRepository;
import com.isc.edrak.outcome.OutcomeDefinitionVersionRepository;
import com.isc.edrak.persona.PersonaRepository;
import com.isc.edrak.persona.PersonaVersionRepository;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The experience as a review: its lifecycle in the Constitution's order —
 * pain, outcome, experience, capabilities, principles, governance, what ISC
 * does not know, learning — each stage with what the record holds, who did
 * what, and what is still missing. The measure of EdrakQi is exactly this
 * journey; this service reads it from governed state and computes nothing
 * that is not already there (the critic is deterministic).
 *
 * <p>Its readiness is ECD-001's two gates, business approval and EdrakQi's
 * feasibility. What feasibility asks of each step is ADR-086 (ISC
 * capabilities and owned gaps; amendment 1: what a readiness rests on); the
 * transaction pattern and its flows are ADR-087; a contradicted facet is not
 * covered (ADR-093 amendment 2). Both hand-offs require it
 * ({@link BuildHandoverService}), and LIVE reads it again (C-14).
 */
@Service
public class ExperienceJourneyService {

    public record Item(String id, String title, String state, String by, String at, String note) {
    }

    /** One stage of the journey: done / partial / missing, with the items behind it and what would complete it. */
    public record Stage(String key, String status, List<Item> items, List<String> missing, List<String> principles) {
    }

    public record Act(String at, String actor, String action, String object, String outcome) {
    }

    /**
     * @param area        the domains as a person reads them — one caption,
     *                    joined with commas. For display only.
     * @param domainCodes the domains as the record holds them, one code per
     *                    entry. Added 5 October 2026 because {@code area} was
     *                    being used as a domain code: the acquisition
     *                    commissioner passed it to governance, so a
     *                    single-domain experience produced the valid code
     *                    "merchant" and a two-domain one produced
     *                    "merchant, fmcg-distribution", which is not a domain,
     *                    matches no authority grant, and leaves every request
     *                    of that cycle permanently unaddressable. Fourteen
     *                    requests on staging stood that way. The fault was
     *                    invisible for exactly as long as experiences had one
     *                    domain each.
     */
    public record Journey(String publicId, String code, long version, String name, String state, String area,
                          List<String> domainCodes,
                          String proposedBy, String proposedAt, String confirmedBy, String confirmedAt,
                          List<Stage> stages, CritiqueReport critique, List<Act> acts, List<Map<String, Object>> conversations,
                          int score, int scoreOf, Graph graph, Readiness readiness, ExperienceLifecycle.Position lifecycle) {
    }

    /** ECD-001: one facet of the experience's nature, and what on the record covers it. */
    /**
     * @param confirmedBy ADR-068: who decided this aspect's confirmed evidence as an aspect —
     *                    {@code CAPABILITY:<registryId>} or {@code FALLBACK:<function>}. Display only:
     *                    COVERED still means a CONFIRMED evidence item, whoever signed it.
     */
    /**
     * @param contradictions ADR-093 amendment 2: the open contradictions (ADR-038: a CONFIRMED {@code CONTRADICTS},
     *                       acknowledged and not resolved) on the confirmed evidence that covers the facet. Not empty
     *                       exactly when the status is {@code CONTRADICTED}. Added beside the existing fields
     */
    public record FacetCoverage(String code, String title, String covers, String status, List<Item> evidence,
                                String question, boolean structural, String note, List<String> confirmedBy,
                                List<Contradiction> contradictions) {

        public FacetCoverage {
            contradictions = contradictions == null ? List.of() : List.copyOf(contradictions);
        }

        public FacetCoverage(String code, String title, String covers, String status, List<Item> evidence,
                             String question, boolean structural, String note, List<String> confirmedBy) {
            this(code, title, covers, status, evidence, question, structural, note, confirmedBy, List.of());
        }

        FacetCoverage(String code, String title, String covers, String status, List<Item> evidence,
                      String question, boolean structural) {
            this(code, title, covers, status, evidence, question, structural, null, List.of(), List.of());
        }

        FacetCoverage(String code, String title, String covers, String status, List<Item> evidence,
                      String question, boolean structural, String note) {
            this(code, title, covers, status, evidence, question, structural, note, List.of(), List.of());
        }
    }

    /**
     * ADR-093 amendment 2: one open contradiction on a facet's covering evidence — the relationship, the covering
     * side (the confirmed item the facet rested on) and the other side, by public id. The other side is named only
     * when the reader is cleared for it; otherwise {@code other} is null and {@code withheld} is true.
     */
    public record Contradiction(String relationship, String covering, String other, boolean withheld) {

        /** "REL-… (KN-… against KN-…)", as the readiness detail and the engine's task say it. */
        public String words() {
            return relationship + " (" + covering + " against " + (withheld ? "a record you are not cleared to read"
                    : other) + ")";
        }
    }

    /** ADR-093 amendment 2: a facet whose covering evidence an open contradiction disputes. Not covered. */
    public static final String CONTRADICTED = "CONTRADICTED";

    /**
     * @param promised true on the one line that says a passing check rests on promised capabilities (audit item 8);
     *                 absent from the JSON otherwise
     */
    public record Check(String key, String label, boolean ok, String detail,
                        @com.fasterxml.jackson.annotation.JsonInclude(
                                com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Boolean promised) {

        public Check(String key, String label, boolean ok, String detail) {
            this(key, label, ok, detail, null);
        }
    }

    /** The key of the readiness line that says how many steps rest on promised capabilities. */
    public static final String PROMISED_CHECK = "promised-capabilities";

    /**
     * Audit item 8 (workstream G): the accepted, unresolved gaps the feasibility check counted as covered — a step
     * resting on a promise to build or acquire, not on a capability that stands.
     *
     * @param count       how many gaps (one per step)
     * @param iscPromised of those, how many ISC builds or acquires (ISC_BUILDS, ISC_ACQUIRES): the blueprint's
     *                    PROMISED_CAPABILITY risks. The rest are BUILDER_BUILDS, the builder's to build
     */
    public record PromisedCapabilities(int count, int iscPromised,
                                       List<com.isc.edrak.capabilitygap.CapabilityGuarantee.PromisedGap> gaps) {

        public static final PromisedCapabilities NONE = new PromisedCapabilities(0, 0, List.of());

        public PromisedCapabilities {
            gaps = gaps == null ? List.of() : List.copyOf(gaps);
        }

        static PromisedCapabilities of(List<com.isc.edrak.capabilitygap.CapabilityGuarantee.PromisedGap> gaps) {
            return gaps == null || gaps.isEmpty() ? NONE : new PromisedCapabilities(gaps.size(),
                    (int) gaps.stream().filter(com.isc.edrak.capabilitygap.CapabilityGuarantee.PromisedGap::isc).count(),
                    gaps);
        }

        /** The GAP- ids, in order: what a build request records as {@code promised_gaps}. */
        public List<String> refs() {
            return gaps.stream().map(com.isc.edrak.capabilitygap.CapabilityGuarantee.PromisedGap::gap).toList();
        }
    }

    /** A gate the hand-off waits on: business approval (people's acts) or EdrakQi's feasibility verification (deterministic). */
    public record Gate(String key, String status, List<Check> checks) {
    }

    /**
     * Whether the experience may be handed to the builder: every facet covered,
     * the business's approval on the record, EdrakQi's verification passed —
     * and the build requests already issued for it.
     */
    /**
     * @param constitutionalGate EdrakQi's latest constitutional-gate verdict on the experience (ADR-068), or null when
     *                           the gate has not evaluated it. Added beside the existing fields; it changes none of
     *                           them, and the state above is still the ECD-001 readiness alone
     * @param transactionPatterns ADR-087: the transaction patterns linked to the experience, whole, and which step of
     *                           the journey carries each of their flows. Added beside the existing fields
     * @param readyOn            audit item 8: what the steps the capability check counted as covered rest on —
     *                           CAPABILITIES, PROMISES (every one on an accepted, unresolved gap) or MIXED; null when
     *                           no step was checked or the readiness is NOT_READY. It changes neither the state nor who may hand over
     * @param promisedCapabilities audit item 8: those accepted, unresolved gaps; count 0 when none
     * @param chosenDesign       audit C-3 (ADR-103 K): the design a person chose, its newest round and whether the
     *                           assembly checked here realises it; null when none is chosen
     */
    public record Readiness(String state, List<FacetCoverage> facets, int covered, int of, Gate approval, Gate feasibility,
                            List<String> gaps, List<BuildRequestStore.Row> buildRequests, String builder,
                            com.isc.edrak.aspectauthority.gate.GateVerdict constitutionalGate,
                            List<PatternBehind> transactionPatterns, String readyOn,
                            PromisedCapabilities promisedCapabilities, ChosenDesign chosenDesign) {

        public Readiness(String state, List<FacetCoverage> facets, int covered, int of, Gate approval, Gate feasibility,
                         List<String> gaps, List<BuildRequestStore.Row> buildRequests, String builder,
                         com.isc.edrak.aspectauthority.gate.GateVerdict constitutionalGate,
                         List<PatternBehind> transactionPatterns, String readyOn,
                         PromisedCapabilities promisedCapabilities) {
            this(state, facets, covered, of, approval, feasibility, gaps, buildRequests, builder, constitutionalGate,
                    transactionPatterns, readyOn, promisedCapabilities, null);
        }

        public Readiness(String state, List<FacetCoverage> facets, int covered, int of, Gate approval, Gate feasibility,
                         List<String> gaps, List<BuildRequestStore.Row> buildRequests, String builder,
                         com.isc.edrak.aspectauthority.gate.GateVerdict constitutionalGate,
                         List<PatternBehind> transactionPatterns) {
            this(state, facets, covered, of, approval, feasibility, gaps, buildRequests, builder, constitutionalGate,
                    transactionPatterns, null, PromisedCapabilities.NONE);
        }

        public Readiness(String state, List<FacetCoverage> facets, int covered, int of, Gate approval, Gate feasibility,
                         List<String> gaps, List<BuildRequestStore.Row> buildRequests, String builder) {
            this(state, facets, covered, of, approval, feasibility, gaps, buildRequests, builder, null, List.of());
        }

        public Readiness(String state, List<FacetCoverage> facets, int covered, int of, Gate approval, Gate feasibility,
                         List<String> gaps, List<BuildRequestStore.Row> buildRequests, String builder,
                         com.isc.edrak.aspectauthority.gate.GateVerdict constitutionalGate) {
            this(state, facets, covered, of, approval, feasibility, gaps, buildRequests, builder, constitutionalGate,
                    List.of());
        }

        public Readiness {
            transactionPatterns = transactionPatterns == null ? List.of() : List.copyOf(transactionPatterns);
            promisedCapabilities = promisedCapabilities == null ? PromisedCapabilities.NONE : promisedCapabilities;
        }
    }

    /**
     * Audit C-3 (goal §6.3 "preserve that distinction throughout readiness and handoff"): the design a person chose,
     * as readiness and the hand-off name it. {@code realised}: the assembly this readiness checks is that design — its
     * basis (ASSEMBLY) or a record it rests on. A design no assembly realises is a valid design, not yet buildable.
     *
     * @param name withheld (null) from a reader not cleared for the alternative's classification
     */
    public record ChosenDesign(String ref, Integer round, Integer decidedRound, String basis, String name,
                               boolean realised, String realisedBy, String detail) {
    }

    /** The check readiness adds when a design is chosen (C-3). */
    public static final String DESIGN_CHECK = "design";

    /**
     * ADR-087: a transaction pattern behind the experience, as it stands — how value changes hands, whole — and,
     * per flow, the step of the latest assembly that carries it ({@code coveredBy}, null when none does).
     *
     * @param via how it is linked to the experience: composed from it, a confirmed solution, named by it, or a
     *            confirmed service of the experience
     */
    public record PatternBehind(String ref, long version, String state, String name, String summary, String via,
                                String confirmedBy, List<com.isc.edrak.transaction.TransactionShape.Party> parties,
                                List<com.isc.edrak.transaction.TransactionShape.Exchange> exchanges,
                                List<com.isc.edrak.transaction.TransactionShape.Step> steps, String moneyFlow,
                                String settlement, List<String> trustRules, List<String> disputeRules,
                                List<com.isc.edrak.transaction.TransactionShape.RiskCarrier> riskCarriers,
                                List<com.isc.edrak.assembly.PatternJourney.FlowCoverage> flows) {
    }

    /**
     * The experience as a connected graph — a state machine: interaction
     * points (STEP), the states they require and produce (STATE), the first
     * interaction (START) and the outcome (END), with the transitions between
     * them. Source: the governed ASSEMBLY when one exists; else the flow the
     * conversation REVEALED; else a SKETCH from the record's trigger,
     * preconditions and outcome.
     */
    public record Graph(String source, String sourceNote, List<Node> nodes, List<Edge> edges) {
    }

    public record Node(String key, String kind, String title, String description, String capability, String capabilityStatus,
                       Integer cost, String justification, int ordinal, List<String> findings,
                       String actor, String phase, List<String> requires, List<String> produces) {
        Node(String key, String kind, String title, String description, String capability, String capabilityStatus,
             Integer cost, String justification, int ordinal, List<String> findings) {
            this(key, kind, title, description, capability, capabilityStatus, cost, justification, ordinal, findings, null, null, List.of(), List.of());
        }
    }

    public record Edge(String from, String to, String label) {
    }

    public record Summary(String publicId, String code, String name, String state, long version, String area, int score, int scoreOf) {
    }

    private final ExperienceLifecycleService experiences;
    private final ExperienceRepository experienceRepository;
    private final ExperienceVersionRepository versions;
    private final DecisionRecordRepository decisions;
    private final KnowledgeEntryRepository knowledgeEntries;
    private final KnowledgeVersionRepository knowledgeVersions;
    private final PersonaRepository personas;
    private final PersonaVersionRepository personaVersions;
    private final OutcomeDefinitionRepository outcomes;
    private final OutcomeDefinitionVersionRepository outcomeVersions;
    private final CapabilityReferenceRepository capabilities;
    private final ConstitutionService constitution;
    private final ExperienceCritic critic;
    private final AuditEventRepository audit;
    private final JdbcTemplate jdbc;
    private final PlatformTransactionManager transactions;
    private final com.isc.edrak.assembly.AssemblyRepository assemblies;
    private final com.isc.edrak.assembly.AssemblyVersionRepository assemblyVersions;
    private final StoryboardStore storyboards;
    private final BuildRequestStore buildRequests;
    /**
     * Optional: the conversations live with the console, and the review stands
     * without one. Absent, an experience lists no conversations and draws no
     * flow from a reveal, as it would from an empty store.
     */
    private final org.springframework.beans.factory.ObjectProvider<ConversationsOfExperience> conversationSource;
    /** Optional: the review page stands whether or not acquisition is present. */
    private final org.springframework.beans.factory.ObjectProvider<
            com.isc.edrak.acquisition.AcquisitionRequestRepository> acquisitions;
    private final String builder;
    /** Optional: EdrakQi's constitutional-gate verdicts (ADR-068), shown beside the readiness. */
    private final org.springframework.beans.factory.ObjectProvider<
            com.isc.edrak.aspectauthority.gate.ConstitutionalGateVerdicts> gateVerdicts;

    public ExperienceJourneyService(ExperienceLifecycleService experiences, ExperienceRepository experienceRepository,
                                    ExperienceVersionRepository versions, DecisionRecordRepository decisions,
                                    KnowledgeEntryRepository knowledgeEntries, KnowledgeVersionRepository knowledgeVersions,
                                    PersonaRepository personas, PersonaVersionRepository personaVersions,
                                    OutcomeDefinitionRepository outcomes, OutcomeDefinitionVersionRepository outcomeVersions,
                                    CapabilityReferenceRepository capabilities, ConstitutionService constitution,
                                    ExperienceCritic critic, AuditEventRepository audit, JdbcTemplate jdbc,
                                    PlatformTransactionManager transactions,
                                    com.isc.edrak.assembly.AssemblyRepository assemblies,
                                    com.isc.edrak.assembly.AssemblyVersionRepository assemblyVersions,
                                    StoryboardStore storyboards, BuildRequestStore buildRequests,
                                    org.springframework.beans.factory.ObjectProvider<ConversationsOfExperience> conversationSource,
                                    org.springframework.beans.factory.ObjectProvider<
                                            com.isc.edrak.acquisition.AcquisitionRequestRepository> acquisitions,
                                    @org.springframework.beans.factory.annotation.Value("${edrak.console.builder-agent:labeeb}") String builder,
                                    org.springframework.beans.factory.ObjectProvider<
                                            com.isc.edrak.aspectauthority.gate.ConstitutionalGateVerdicts> gateVerdicts) {
        this.gateVerdicts = gateVerdicts;
        this.acquisitions = acquisitions;
        this.experiences = experiences;
        this.experienceRepository = experienceRepository;
        this.versions = versions;
        this.decisions = decisions;
        this.knowledgeEntries = knowledgeEntries;
        this.knowledgeVersions = knowledgeVersions;
        this.personas = personas;
        this.personaVersions = personaVersions;
        this.outcomes = outcomes;
        this.outcomeVersions = outcomeVersions;
        this.capabilities = capabilities;
        this.constitution = constitution;
        this.critic = critic;
        this.audit = audit;
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.assemblies = assemblies;
        this.assemblyVersions = assemblyVersions;
        this.storyboards = storyboards;
        this.buildRequests = buildRequests;
        this.conversationSource = conversationSource;
        this.builder = builder;
    }

    /** ADR-086: whether each step rests on something a person of ISC stands behind. Optional, as the gates are. */
    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.capabilitygap.CapabilityGuarantee> capabilityGuarantee;

    @org.springframework.beans.factory.annotation.Autowired
    void setCapabilityGuarantee(
            org.springframework.beans.factory.ObjectProvider<com.isc.edrak.capabilitygap.CapabilityGuarantee> capabilityGuarantee) {
        this.capabilityGuarantee = capabilityGuarantee;
    }

    public String builder() {
        return builder;
    }

    /**
     * The recorded experiences this person may read, by id, code and name only: no readiness, no reveals. For a
     * caller that needs to know what exists (a pain related to an experience), not how whole each one is; one
     * experience whose readiness cannot be read never hides the rest.
     */
    @Transactional(readOnly = true)
    public List<Summary> held(CallerIdentity caller) {
        var out = new ArrayList<Summary>();
        for (var e : experienceRepository.findAll()) {
            var latest = versions.findByExperienceIdOrderByVersionAsc(e.getId());
            if (latest.isEmpty()) {
                continue;
            }
            var v = latest.get(latest.size() - 1);
            if (!caller.mayRead(v.getClassification()) || (v.getState() != LifecycleState.CONFIRMED && !caller.mayReadProposals())) {
                continue;
            }
            out.add(new Summary(e.getPublicId(), e.getCode(), v.getName(), v.getState().name(), v.getVersion(), "", 0, 0));
        }
        return out;
    }

    @Transactional(readOnly = true)
    public List<Summary> all(CallerIdentity caller) {
        var out = new ArrayList<Summary>();
        for (var e : experienceRepository.findAll()) {
            var latest = versions.findByExperienceIdOrderByVersionAsc(e.getId());
            if (latest.isEmpty()) {
                continue;
            }
            var v = latest.get(latest.size() - 1);
            if (!caller.mayRead(v.getClassification()) || (v.getState() != LifecycleState.CONFIRMED && !caller.mayReadProposals())) {
                continue;
            }
            var j = journeyOf(v, caller, false);
            out.add(new Summary(e.getPublicId(), e.getCode(), v.getName(), v.getState().name(), v.getVersion(), j.area(), j.score(), j.scoreOf()));
        }
        // Experiences EdrakQi revealed in a conversation that nobody recorded yet:
        // reviewable as they stand, so an incomplete one is never invisible.
        for (var r : unrecordedReveals(caller)) {
            var reveal = r.reveal();
            out.add(new Summary(REVEAL_REF + r.chatId(), "", String.valueOf(reveal.getOrDefault("title", "(untitled reveal)")), "REVEALED", 0,
                    reveal.get("area") instanceof String a ? a : "", 0, 6));
        }
        return out;
    }

    public static final String REVEAL_REF = "chat:";
    /** How long a critique stands for a read before the critic runs again. */

    record UnrecordedReveal(String chatId, String openedBy, String purpose, String counterpart, String openedAt, Map<String, Object> reveal) {
    }

    /**
     * The latest reveal of every conversation that produced no experience —
     * the caller's own conversations, or every conversation for a caller who
     * may read proposals (the Knowledge Office reviews what anyone revealed).
     */
    List<UnrecordedReveal> unrecordedReveals(CallerIdentity caller) {
        var out = new ArrayList<UnrecordedReveal>();
        var source = conversationSource.getIfAvailable();
        if (source == null) {
            return out;
        }
        for (var r : source.unrecordedReveals(caller.mayReadProposals() ? null : caller.subject())) {
            out.add(new UnrecordedReveal(r.id(), r.openedBy(), r.purpose(), r.counterpart(), r.openedAt(), r.reveal()));
        }
        return out;
    }

    /** A conversation's latest reveal, as the review of an experience that is not on the record yet. */
    @SuppressWarnings("unchecked")
    private Journey journeyOfReveal(String chatId, CallerIdentity caller) {
        var r = unrecordedReveals(caller).stream().filter(x -> x.chatId().equals(chatId)).findFirst()
                .orElseThrow(() -> new com.isc.edrak.experience.ExperienceNotFoundException(REVEAL_REF + chatId));
        var reveal = r.reveal();
        java.util.function.Function<String, String> str = k -> reveal.get(k) instanceof String v && !v.isBlank() ? v : null;
        java.util.function.Function<String, List<String>> list = k -> reveal.get(k) instanceof List<?> l ? l.stream().map(String::valueOf).toList() : List.<String>of();
        var stages = new ArrayList<Stage>();
        var painItems = new ArrayList<Item>();
        if (str.apply("pain") != null) painItems.add(new Item("pain", str.apply("pain"), "STATED", r.openedBy(), r.openedAt(), str.apply("forWhom") == null ? null : "for " + str.apply("forWhom")));
        stages.add(stage("pain", painItems, painItems.isEmpty() ? new ArrayList<>(List.of("the pain, in the person's words")) : new ArrayList<>(List.of("not on the record: nothing is recorded until the person records it")), List.of()));
        var outcomeItems = new ArrayList<Item>();
        if (str.apply("outcome") != null) outcomeItems.add(new Item("human", str.apply("outcome"), "STATED", null, null, "for the person"));
        stages.add(stage("outcome", outcomeItems, new ArrayList<>(List.of(outcomeItems.isEmpty() ? "what is true for the person when the pain is gone" : "what business success looks like", "no metric defined: the outcome cannot be measured")), List.of()));
        var expItems = new ArrayList<Item>();
        if (str.apply("trigger") != null) expItems.add(new Item("trigger", str.apply("trigger"), "STATED", null, null, "it starts when"));
        for (var m : list.apply("mustBeTrue")) expItems.add(new Item("precondition", m, "STATED", null, null, "must be true"));
        if (str.apply("forWhom") != null) expItems.add(new Item("forWhom", str.apply("forWhom"), "STATED", null, null, "persona"));
        stages.add(stage("experience", expItems, new ArrayList<>(List.of("whom it serves: no persona defined", "the interaction budget")), List.of()));
        var capItems = new ArrayList<Item>();
        var capMissing = new ArrayList<String>();
        if (reveal.get("capabilities") instanceof List<?> caps) {
            for (var c : caps) {
                if (c instanceof Map<?, ?> m) {
                    var name = String.valueOf(m.get("name"));
                    var status = m.get("status") == null ? "UNKNOWN" : String.valueOf(m.get("status"));
                    capItems.add(new Item(name, name, "HELD".equals(status) ? "REGISTERED" : "MISSING".equals(status) ? "NOT_REGISTERED" : "UNKNOWN", null, null, m.get("why") == null ? null : String.valueOf(m.get("why"))));
                    if (!"HELD".equals(status)) capMissing.add("capability '" + name + "' " + ("MISSING".equals(status) ? "has not identified itself" : "was not checked"));
                }
            }
        }
        if (capItems.isEmpty()) capMissing.add("what it is made of: no capability named");
        stages.add(stage("capabilities", capItems, capMissing, List.of()));
        stages.add(stage("constitution", new ArrayList<>(), new ArrayList<>(List.of("no principle named: which of the Constitution's does this experience answer to?")), List.of()));
        stages.add(stage("governance", new ArrayList<>(), new ArrayList<>(List.of("not recorded: EdrakQi revealed it in a conversation; the person records it with one press on the reveal card, then the area's authority confirms")), List.of()));
        var unknown = new ArrayList<String>(list.apply("unknowns"));
        stages.forEach(st -> unknown.addAll(st.missing()));
        stages.add(new Stage("unknown", "partial", List.of(), unknown, List.of()));
        stages.add(stage("learning", new ArrayList<>(), new ArrayList<>(List.of("nothing has run and returned yet")), List.of()));

        var graph = graphFromReveal(reveal, str.apply("trigger") == null ? "It begins" : str.apply("trigger"), str.apply("outcome") == null ? "The outcome" : str.apply("outcome"), Map.of());
        var facets = new ArrayList<FacetCoverage>();
        for (var f : ExperienceFacets.ALL) {
            var stated = switch (f.code()) {
                case "pain" -> str.apply("pain") != null;
                case "outcome" -> str.apply("outcome") != null;
                case "personas" -> str.apply("forWhom") != null;
                case "journey" -> !list.apply("steps").isEmpty();
                case "capabilities" -> !capItems.isEmpty();
                default -> false;
            };
            facets.add(new FacetCoverage(f.code(), f.title(), f.covers(), stated ? "STATED" : "MISSING", List.of(), f.question(), f.structural()));
        }
        var notRecorded = new Check("record", "The experience is on the record", false, "revealed in conversation " + chatId + ", not recorded — the person records it from the reveal card");
        var readiness = new Readiness("NOT_READY", facets, 0, facets.size(), new Gate("approval", "BLOCKED", List.of(notRecorded)),
                new Gate("feasibility", "BLOCKED", List.of(notRecorded)), List.of(), List.of(), builder);
        var conversations = List.<Map<String, Object>>of(Map.of("id", chatId, "purpose", r.purpose() == null ? "" : r.purpose(), "opened_by", r.openedBy(), "counterpart", r.counterpart(), "opened_at", r.openedAt()));
        return new Journey(REVEAL_REF + chatId, "", 0, String.valueOf(reveal.getOrDefault("title", "(untitled reveal)")), "REVEALED",
                str.apply("area") == null ? "" : str.apply("area"),
                // A reveal is not on the record and is filed under no domain.
                // Empty rather than the caption: an unrecorded experience has
                // no governed domain, and inventing one from a caption is the
                // fault this field exists to stop.
                List.of(), r.openedBy(), r.openedAt(), null, null,
                stages, null, List.of(), conversations, 0, 6, graph, readiness, ExperienceLifecycle.at("REVEALED"));
    }

    /**
     * The critic writes its report (a governed object) and may refuse; it runs
     * in its own transaction so a refusal never poisons the read-only walk.
     */
    public Journey journey(String reference, CallerIdentity caller) {
        return journey(reference, caller, false);
    }

    /**
     * @param freshCritique run the critic even when a recent critique of the same version stands -
     *                      the hand-over and an explicit request want the record's word as of now
     */
    public Journey journey(String reference, CallerIdentity caller, boolean freshCritique) {
        if (reference.startsWith(REVEAL_REF)) {
            var read = new TransactionTemplate(transactions);
            read.setReadOnly(true);
            return read.execute(status -> journeyOfReveal(reference.substring(REVEAL_REF.length()), caller));
        }
        var critique = new TransactionTemplate(transactions);
        critique.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        String[] failure = new String[1];
        var report = critique.execute(status -> {
            try {
                // The critic checks a proposal too, when asked for its version explicitly.
                var e = experiences.require(reference);
                var all = versions.findByExperienceIdOrderByVersionAsc(e.getId());
                var latest = all.isEmpty() ? null : all.get(all.size() - 1).getVersion();
                if (!freshCritique && latest != null) {
                    // A read does not write a new governed critique every time the page is opened:
                    // a recent one of the same version and assembly stands for it.
                    var recent = critic.reusable(e.getPublicId(), latest, caller);
                    if (recent.isPresent()) {
                        return recent.get();
                    }
                }
                return critic.critique(e.getPublicId(), latest, caller);
            } catch (RuntimeException notCritiquable) {
                failure[0] = notCritiquable.getMessage();
                status.setRollbackOnly();
                return null;
            }
        });
        var read = new TransactionTemplate(transactions);
        read.setReadOnly(true);
        return read.execute(status -> journeyRead(reference, caller, report, failure[0]));
    }

    /**
     * The journey as far as it can be read without writing anything.
     *
     * <p>{@link #journey(String, CallerIdentity)} may run the critic, which
     * writes a governed report and, cold, costs seconds. That is right when a
     * person opens the review page and wrong when a conversation composes what
     * a model is given on every turn: eight experiences would be eight
     * critiques, paid by the person waiting and written into the record for
     * nothing.
     *
     * <p>So this uses a critique that already stands and, where none does,
     * reads on without one. The facets are the record's either way — what is
     * lost is only the critic's own check, which is marked as not run rather
     * than guessed.
     */
    public Journey journeyAsRecorded(String reference, CallerIdentity caller) {
        if (reference.startsWith(REVEAL_REF)) {
            var reveal = new TransactionTemplate(transactions);
            reveal.setReadOnly(true);
            return reveal.execute(status -> journeyOfReveal(reference.substring(REVEAL_REF.length()), caller));
        }
        var read = new TransactionTemplate(transactions);
        read.setReadOnly(true);
        return read.execute(status -> {
            CritiqueReport standing = null;
            try {
                var e = experiences.require(reference);
                var all = versions.findByExperienceIdOrderByVersionAsc(e.getId());
                var latest = all.isEmpty() ? null : all.get(all.size() - 1).getVersion();
                if (latest != null) {
                    standing = critic.reusable(e.getPublicId(), latest, caller).orElse(null);
                }
            } catch (RuntimeException noCritique) {
                standing = null;
            }
            return journeyRead(reference, caller, standing, null);
        });
    }

    private Journey journeyRead(String reference, CallerIdentity caller, CritiqueReport critique, String criticFailure) {
        var e = experiences.require(reference);
        var all = versions.findByExperienceIdOrderByVersionAsc(e.getId());
        var v = all.stream().filter(x -> x.getState() == LifecycleState.CONFIRMED).reduce((a, b) -> b)
                .orElse(all.isEmpty() ? null : all.get(all.size() - 1));
        if (v == null || !caller.mayRead(v.getClassification())) {
            throw new com.isc.edrak.experience.ExperienceNotFoundException(reference);
        }
        return journeyOf(v, caller, true, critique, criticFailure);
    }

    /**
     * ADR-087: whether a transaction pattern is linked to the experience at this version, by the rule readiness reads
     * (composed from it, naming the experience, a confirmed solution running through it, or naming a confirmed service
     * of the experience), as the caller may read it.
     */
    @Transactional(readOnly = true)
    public boolean patternLinked(com.isc.edrak.experience.Experience e, ExperienceVersion v, String patternRef,
                                 CallerIdentity caller) {
        return patternRef != null && RecordEvidence.read(jdbc, e, v, caller).patterns().stream()
                .anyMatch(p -> patternRef.equals(p.ref()));
    }

    /** An experience on the manufacturing board: the version its journey reads, and that journey without the page's detail. */
    record BoardRead(ExperienceVersion version, Journey journey, Long pendingVersion) {
    }

    /**
     * Every experience the caller may see, at the stage its journey says it
     * stands — read exactly as {@link #journeyAsRecorded} reads one (the same
     * version, a critique that already stands, the critic never run), so the
     * board and the journey page cannot disagree about where an experience is.
     * What the board does not show is not computed: no acts, no conversations,
     * no graph. Call inside a read-only transaction.
     */
    List<BoardRead> forBoard(CallerIdentity caller) {
        var out = new ArrayList<BoardRead>();
        for (var e : experienceRepository.findAll()) {
            var all = versions.findByExperienceIdOrderByVersionAsc(e.getId());
            if (all.isEmpty()) {
                continue;
            }
            var latest = all.get(all.size() - 1);
            var v = all.stream().filter(x -> x.getState() == LifecycleState.CONFIRMED).reduce((a, b) -> b).orElse(latest);
            if (!caller.mayRead(v.getClassification()) || (v.getState() != LifecycleState.CONFIRMED && !caller.mayReadProposals())) {
                continue;
            }
            CritiqueReport standing = null;
            try {
                standing = critic.reusable(e.getPublicId(), latest.getVersion(), caller).orElse(null);
            } catch (RuntimeException noCritique) {
                standing = null;
            }
            Long pending = latest != v && latest.getState() == LifecycleState.PROPOSED && caller.mayReadProposals()
                    && caller.mayRead(latest.getClassification()) ? latest.getVersion() : null;
            out.add(new BoardRead(v, journeyOf(v, caller, true, standing, null, true), pending));
        }
        return out;
    }

    private Journey journeyOf(ExperienceVersion v, CallerIdentity caller, boolean full) {
        return journeyOf(v, caller, full, null, null);
    }

    private Journey journeyOf(ExperienceVersion v, CallerIdentity caller, boolean full, CritiqueReport critique, String criticFailure) {
        return journeyOf(v, caller, full, critique, criticFailure, false);
    }

    /** @param lean the readiness and the stage without the page's detail (acts, conversations, graph) — for the board */
    private Journey journeyOf(ExperienceVersion v, CallerIdentity caller, boolean full, CritiqueReport critique, String criticFailure, boolean lean) {
        var e = v.getExperience();
        var stages = new ArrayList<Stage>();
        var score = 0;
        var scoreOf = 0;

        // The governed records behind it — the pains, solutions and transaction patterns it was composed from or
        // is linked to — read once for the pain stage and the readiness (the line's rehearsal, gap 1).
        var records = RecordEvidence.read(jdbc, e, v, caller);

        // 1. The pain — the pain in the person's words and the knowledge the experience rests on, and the human
        // outcome as the pain's mirror.
        var painItems = new ArrayList<Item>(records.painItems());
        var painMissing = new ArrayList<String>();
        for (var ref : nz(v.getKnowledgeRefs())) {
            knowledgeEntries.findByPublicId(ref).flatMap(k -> knowledgeVersions.findByEntryIdAndState(k.getId(), LifecycleState.CONFIRMED)
                            .or(() -> knowledgeVersions.findFirstByEntryIdAndStateOrderByVersionDesc(k.getId(), LifecycleState.PROPOSED)))
                    .ifPresentOrElse(kv -> painItems.add(new Item(ref, kv.getTitle(), kv.getState().name(), kv.getCreatedBy(),
                                    kv.getCreatedAt().toString(), null)),
                            () -> painItems.add(new Item(ref, ref, "UNKNOWN", null, null, "not found")));
        }
        // Knowledge it rests on is not a pain (the owner's rule, 11 December 2026): the facet is covered only by a pain
        // on the record, linked to this experience or carried by the version.
        if (records.painItems().isEmpty()) {
            painMissing.add("no pain on the record: EdrakQi manufactures no experience before its pain is found, "
                    + "registered and linked");
        }
        stages.add(stage("pain", painItems, painMissing, List.of()));
        scoreOf++; if (painMissing.isEmpty()) score++;

        // 2. The outcome — human, business, and the metrics that would measure it.
        var outcomeItems = new ArrayList<Item>();
        var outcomeMissing = new ArrayList<String>();
        if (nb(v.getDesiredHumanOutcome())) outcomeItems.add(new Item("human", v.getDesiredHumanOutcome(), "STATED", null, null, "for the person"));
        else outcomeMissing.add("what is true for the person when the pain is gone");
        if (nb(v.getDesiredBusinessOutcome())) outcomeItems.add(new Item("business", v.getDesiredBusinessOutcome(), "STATED", null, null, "for ISC"));
        else outcomeMissing.add("what business success looks like");
        var metricItems = new ArrayList<Item>();
        // Metrics of this experience's areas: the array overlap uses the GIN index and does not match substrings of other codes.
        for (var m : jdbc.queryForList("SELECT o.public_id, o.code, v.name, v.state FROM outcome_definition o "
                + "JOIN outcome_definition_version v ON v.outcome_id = o.id WHERE v.state IN ('CONFIRMED','PROPOSED') AND v.domain_codes && ?::text[] ORDER BY o.code",
                (Object) nz(v.getDomainCodes()).toArray(String[]::new))) {
            metricItems.add(new Item(String.valueOf(m.get("public_id")), String.valueOf(m.get("name")), String.valueOf(m.get("state")), null, null, "metric"));
        }
        outcomeItems.addAll(metricItems);
        if (metricItems.isEmpty()) outcomeMissing.add("no metric defined for this area: the outcome cannot be measured");
        stages.add(stage("outcome", outcomeItems, outcomeMissing, List.of()));
        scoreOf++; if (outcomeMissing.isEmpty()) score++;

        // 3. The experience — trigger, preconditions, personas, interaction budget.
        var expItems = new ArrayList<Item>();
        var expMissing = new ArrayList<String>();
        if (nb(v.getTrigger())) expItems.add(new Item("trigger", v.getTrigger(), "STATED", null, null, "it starts when")); else expMissing.add("the trigger");
        for (var p : nz(v.getPreconditions())) expItems.add(new Item("precondition", p, "STATED", null, null, "must be true"));
        if (nz(v.getPreconditions()).isEmpty()) expMissing.add("what must be true before it starts");
        for (var code : nz(v.getPersonaCodes())) {
            personas.findByCode(code).or(() -> personas.findByPublicId(code)).flatMap(p -> personaVersions.findByPersonaIdAndState(p.getId(), LifecycleState.CONFIRMED)
                            .or(() -> personaVersions.findFirstByPersonaIdAndStateOrderByVersionDesc(p.getId(), LifecycleState.PROPOSED)))
                    .ifPresentOrElse(pv -> expItems.add(new Item(code, pv.getName(), pv.getState().name(), pv.getCreatedBy(), pv.getCreatedAt().toString(), "persona")),
                            () -> { expItems.add(new Item(code, code, "MISSING", null, null, "persona")); expMissing.add("persona '" + code + "' is not defined"); });
        }
        if (nz(v.getPersonaCodes()).isEmpty()) expMissing.add("whom it serves: no persona");
        if (v.getInteractionBudget() != null) expItems.add(new Item("budget", v.getInteractionBudget() + " deliberate actions", "STATED", null, null, "interaction budget"));
        stages.add(stage("experience", expItems, expMissing, List.of()));
        scoreOf++; if (expMissing.isEmpty()) score++;

        // 4. Capabilities — composed, and whether each has identified itself in ISC's register.
        var capItems = new ArrayList<Item>();
        var capMissing = new ArrayList<String>();
        for (var ref : nz(v.getCapabilityRefs())) {
            capabilities.findByRegistryId(ref).or(() -> capabilities.findByPublicId(ref))
                    .ifPresentOrElse(c -> capItems.add(new Item(ref, c.getName(), "REGISTERED", null, null, "identified itself in ISC's register")),
                            () -> { capItems.add(new Item(ref, ref, "NOT_REGISTERED", null, null, "no capability by this id has identified itself")); capMissing.add("capability '" + ref + "' has not identified itself"); });
        }
        if (nz(v.getCapabilityRefs()).isEmpty()) capMissing.add("what it is made of: no capability named");
        stages.add(stage("capabilities", capItems, capMissing, List.of()));
        scoreOf++; if (capMissing.isEmpty()) score++;

        // 5. The Constitution — the principles it answers to, and the critic's deterministic findings.
        var principleItems = new ArrayList<Item>();
        var principleMissing = new ArrayList<String>();
        var principleCodes = nz(v.getPrincipleCodes());
        for (var cv : constitution.confirmedPrinciples(principleCodes)) {
            principleItems.add(new Item(cv.getPrinciple().getCode(), cv.getTitle(), "CONFIRMED", null, null, "answers to"));
        }
        if (principleCodes.isEmpty()) principleMissing.add("no principle named: which of the Constitution's does this experience answer to?");
        if (critique != null) {
            for (var f : critique.findings()) {
                if ("VIOLATION".equalsIgnoreCase(f.severity())) principleMissing.add(f.principleCode() + ": " + f.message());
            }
        } else if (criticFailure != null) {
            principleMissing.add("the critic could not run: " + QuotedData.json(criticFailure, LONG_CHARS));
        }
        stages.add(stage("constitution", principleItems, principleMissing, principleCodes));
        scoreOf++; if (principleMissing.isEmpty()) score++;

        // 6. Governance — who proposed, who confirmed, the decisions, the versions.
        var govItems = new ArrayList<Item>();
        var govMissing = new ArrayList<String>();
        for (var d : decisions.findConfirmedForExperience(e.getId())) {
            govItems.add(new Item(d.getPublicId(), d.getTitle(), d.getState().name(), d.getValidatedBy(), d.getValidatedAt() == null ? null : d.getValidatedAt().toString(), "decision"));
        }
        if (caller.mayReadProposals()) {
            for (var d : decisions.findProposedForExperience(e.getId())) {
                govItems.add(new Item(d.getPublicId(), d.getTitle(), d.getState().name(), d.getCreatedBy(), d.getCreatedAt().toString(), "decision"));
            }
        }
        for (var ver : versions.findByExperienceIdOrderByVersionAsc(e.getId())) {
            govItems.add(new Item(e.getPublicId() + " v" + ver.getVersion(), ver.getName(), ver.getState().name(),
                    ver.getValidatedBy() != null ? ver.getValidatedBy() : ver.getCreatedBy(),
                    (ver.getValidatedAt() != null ? ver.getValidatedAt() : ver.getCreatedAt()).toString(), "version"));
        }
        if (v.getState() != LifecycleState.CONFIRMED) govMissing.add("the experience is " + v.getState().name().toLowerCase() + ": " + party(v.getOwnerFunction()) + " has not confirmed it");
        stages.add(stage("governance", govItems, govMissing, List.of()));
        scoreOf++; if (govMissing.isEmpty()) score++;

        // 7. What ISC does not know — every 'missing' above, gathered as the demand list.
        var unknown = new ArrayList<String>();
        stages.forEach(s -> unknown.addAll(s.missing()));
        stages.add(new Stage("unknown", unknown.isEmpty() ? "done" : "partial", List.of(), unknown, List.of()));

        // 8. Learning — episodes and learnings that returned.
        var learnItems = new ArrayList<Item>();
        for (var m : jdbc.queryForList("SELECT l.public_id, v.statement, v.state FROM learning l JOIN learning_version v ON v.learning_id = l.id "
                + "WHERE l.experience_id = ? ORDER BY v.version", e.getId())) {
            learnItems.add(new Item(String.valueOf(m.get("public_id")), String.valueOf(m.get("statement")), String.valueOf(m.get("state")), null, null, "learning"));
        }
        var learnMissing = new ArrayList<String>();
        if (learnItems.isEmpty()) learnMissing.add("nothing has run and returned yet");
        stages.add(stage("learning", learnItems, learnMissing, List.of()));

        // The acts: who did what, from the audit trail of every version.
        var acts = new ArrayList<Act>();
        if (full && !lean) {
            for (var ver : versions.findByExperienceIdOrderByVersionAsc(e.getId())) {
                for (var a : audit.findByObjectIdAndObjectTypeOrderByOccurredAtAsc(ver.getId(), AuditService.OBJECT_EXPERIENCE_VERSION)) {
                    acts.add(new Act(a.getOccurredAt().toString(), a.getActor(), a.getAction(), e.getPublicId() + " v" + ver.getVersion(), a.getOutcome().name()));
                }
            }
        }
        // The conversations that produced it.
        var conversations = full && !lean ? conversationsThatProduced(e.getPublicId()) : List.<Map<String, Object>>of();

        var graph = full && !lean ? graphOf(e, v, critique) : null;
        var readiness = full ? readinessOf(e, v, stages, records, critique, criticFailure, caller) : null;
        var lifecycle = full ? ExperienceLifecycle.at(lifecycleCode(e, v, readiness, learnItems)) : null;
        var area = v.getDomainCodes().isEmpty() ? "" : String.join(", ", v.getDomainCodes());
        var confirmedBy = v.getState() == LifecycleState.CONFIRMED ? v.getValidatedBy() : null;
        return new Journey(e.getPublicId(), e.getCode(), v.getVersion(), v.getName(), v.getState().name(), area,
                List.copyOf(v.getDomainCodes()),
                v.getCreatedBy(), v.getCreatedAt().toString(), confirmedBy, v.getValidatedAt() == null ? null : v.getValidatedAt().toString(),
                stages, critique, acts, conversations, score, scoreOf, graph, readiness, lifecycle);
    }

    /** The state of the machine, read from the record: version state, gates, build request, runs, learnings. */
    private String lifecycleCode(com.isc.edrak.experience.Experience e, ExperienceVersion v, Readiness readiness, List<Item> learnItems) {
        if (v.getState() == LifecycleState.REJECTED) return "REJECTED";
        if (v.getState() == LifecycleState.SUPERSEDED || v.getState() == LifecycleState.ARCHIVED) return "SUPERSEDED";
        if (v.getState() == LifecycleState.PROPOSED) return "PROPOSED";
        // CONFIRMED and beyond
        if (!learnItems.isEmpty()) return "LEARNING";
        var runs = jdbc.queryForObject("SELECT count(*) FROM episode WHERE experience_id = ?", Long.class, e.getId());
        if (runs != null && runs > 0) return "RUNNING";
        if (readiness != null) {
            var open = readiness.buildRequests().stream().filter(b -> !BuildRequestStore.WITHDRAWN.equals(b.state())).findFirst();
            // Acknowledged and after (ADR-089: building, built, live) the builder has it: BUILDING until runs come back.
            if (open.isPresent()) return BuildRequestStore.ISSUED.equals(open.get().state())
                    || BuildRequestStore.DELIVERED.equals(open.get().state()) ? "HANDED_OVER" : "BUILDING";
            if ("BUILD_READY".equals(readiness.state())) return "READY";
        }
        return "CONFIRMED";
    }

    // ── readiness: ECD-001 facets, the two gates, the hand-off ─────────────

    /** The confirmed assembly of an experience; else its latest proposal. */
    java.util.Optional<com.isc.edrak.assembly.AssemblyVersion> latestAssembly(com.isc.edrak.experience.Experience e) {
        return assemblies.findByExperienceId(e.getId()).flatMap(a -> {
            var all = assemblyVersions.findByAssemblyIdOrderByVersionAsc(a.getId());
            return all.stream().filter(x -> x.getState() == LifecycleState.CONFIRMED).reduce((x, y) -> y)
                    .or(() -> all.stream().filter(x -> x.getState() == LifecycleState.PROPOSED).reduce((x, y) -> y));
        });
    }

    /**
     * What the enterprise brought back for one facet of one cycle, if anything.
     *
     * <p>{@code PROPOSED} on the request means an answer is on the record and
     * nobody has signed it; {@code CLOSED} means a validator confirmed it. The
     * state returned is the state of the <em>answer</em>, so the facet reads
     * PROPOSED while the answer waits and COVERED once it is truth — which is
     * the same rule every other kind of evidence in this method follows.
     *
     * <p>Optional dependency: the review page stands whether or not acquisition
     * is on the classpath, as the rest of this class does for the critic.
     */
    private java.util.Optional<Item> broughtBack(String cyclePublicId, String facetCode, CallerIdentity caller) {
        var dock = acquisitions.getIfAvailable();
        if (dock == null || facetCode == null) {
            return java.util.Optional.empty();
        }
        return dock.findByForCycleOrderByOpenedAtDesc(cyclePublicId).stream()
                .filter(r -> facetCode.equals(r.getFacetCode()))
                .filter(r -> r.getProposedPublicId() != null)
                // Closed because the record already covered the facet (ADR-093 amendment 2), not because its answer
                // was confirmed: what it carried back is not evidence of anything.
                .filter(r -> !r.isClosedByRecord())
                .findFirst()
                .map(r -> {
                    var closed = r.getState() == com.isc.edrak.acquisition.AcquisitionState.CLOSED;
                    return new Item(r.getProposedPublicId(),
                            r.getPublicId() + " — answered"
                                    + (r.getAnsweredOnAuthorityOf() == null ? ""
                                            : " on the authority of " + party(r.getAnsweredOnAuthorityOf())),
                            closed ? "CONFIRMED" : "PROPOSED",
                            r.getAnsweredOnAuthorityOf() == null ? r.getAnswerOwedBy() : r.getAnsweredOnAuthorityOf(),
                            r.getProposedAt() == null ? "" : r.getProposedAt().toString(),
                            "acquired");
                });
    }

    private Readiness readinessOf(com.isc.edrak.experience.Experience e, ExperienceVersion v, List<Stage> stages,
                                  RecordEvidence records, CritiqueReport critique, String criticFailure,
                                  CallerIdentity caller) {
        var byKey = new LinkedHashMap<String, Stage>();
        stages.forEach(st -> byKey.put(st.key(), st));
        var assembly = latestAssembly(e);
        var facets = new ArrayList<FacetCoverage>();
        // A critique that never ran is not a pass. This sentinel used to be -1,
        // and `-1 > 0` is false, so the `principles` facet of an experience
        // nobody had critiqued read as COVERED - the one place in this method
        // that treated "unknown" as "fine", and it did so silently.
        //
        // journeyAsRecorded reads a critique that already stands and does not
        // run one, which is right: eight experiences on a conversation turn
        // would be eight critiques, paid for by the person waiting. Its own
        // documentation says what should then happen - the critic's check "is
        // marked as not run rather than guessed" - and the code did the
        // opposite. So the review page, which may run the critic, and the
        // conversation, which may not, reported different coverage for the same
        // experience, and a person had no way to tell which was right.
        //
        // Sixty lines down the feasibility gate asks the same question and gets
        // it right: `critique != null && violations == 0`. This now matches it.
        var critiqued = critique != null;
        var violations = critiqued ? critique.violations() : 0;

        for (var f : ExperienceFacets.ALL) {
            String status;
            var evidence = new ArrayList<Item>();
            switch (f.code()) {
                case "pain" -> {
                    var st = byKey.get("pain");
                    evidence.addAll(st.items());
                    status = painStatus(st.items());
                }
                case "outcome" -> {
                    var st = byKey.get("outcome");
                    evidence.addAll(st.items());
                    status = !st.missing().isEmpty() ? "MISSING" : st.items().stream().anyMatch(i -> "PROPOSED".equals(i.state())) ? "PROPOSED" : "COVERED";
                }
                case "personas" -> {
                    var st = byKey.get("experience");
                    var ps = st.items().stream().filter(i -> "persona".equals(i.note())).toList();
                    evidence.addAll(ps);
                    status = ps.isEmpty() || ps.stream().anyMatch(i -> "MISSING".equals(i.state())) ? "MISSING"
                            : ps.stream().allMatch(i -> "CONFIRMED".equals(i.state())) ? "COVERED" : "PROPOSED";
                    // Whom a solution is proposed for, beside them: words about the audience, not a persona.
                    evidence.addAll(records.forFacet(f.code()));
                }
                case "journey" -> {
                    if (assembly.isPresent() && !assembly.get().getNodes().isEmpty()) {
                        var av = assembly.get();
                        evidence.add(new Item(av.getAssembly().getPublicId() + " v" + av.getVersion(), av.getNodes().size() + " interaction points", av.getState().name(), av.getCreatedBy(), av.getCreatedAt().toString(), "assembly"));
                        status = av.getState() == LifecycleState.CONFIRMED ? "COVERED" : "PROPOSED";
                    } else {
                        status = "MISSING";
                    }
                    // A solution's steps are the journey in words. ECD-001 asks for it drawn, so without an assembly
                    // they leave the facet PROPOSED, confirmed or not: something stands, and the drawing is owed.
                    var steps = records.forFacet(f.code());
                    evidence.addAll(steps);
                    if ("MISSING".equals(status) && !steps.isEmpty()) {
                        status = "PROPOSED";
                    }
                }
                case "capabilities" -> {
                    var st = byKey.get("capabilities");
                    evidence.addAll(st.items());
                    var declaredGaps = assembly.map(av -> av.getNodes().stream().filter(AssemblyNode::isCapabilityGap).map(AssemblyNode::getCapabilityRef).toList()).orElse(List.of());
                    // ADR-086: covered only by what a person stands behind — a confirmed ISC capability or builder
                    // block, or a gap a person of ISC owns. A declared gap nobody owns is not covered.
                    var guarantee = capabilityGuarantee == null ? null : capabilityGuarantee.getIfAvailable();
                    var unaccounted = guarantee != null
                            ? guarantee.unaccounted(e.getId(), st.items().stream().map(Item::id).toList(), declaredGaps)
                            : st.items().stream().filter(i -> "NOT_REGISTERED".equals(i.state()) && !declaredGaps.contains(i.id())).map(Item::id).toList();
                    status = st.items().isEmpty() ? "MISSING" : !unaccounted.isEmpty() ? "PROPOSED" : "COVERED";
                }
                case "principles" -> {
                    var st = byKey.get("constitution");
                    evidence.addAll(st.items());
                    status = st.items().isEmpty() ? "MISSING"
                            : !critiqued || criticFailure != null || violations > 0 ? "PROPOSED"
                            : "COVERED";
                }
                default -> {
                    // A transaction pattern behind it speaks for how value, money, trust, disputes and costs move;
                    // knowledge and decisions filed against the facet speak for any of them.
                    var fromPatterns = records.forFacet(f.code());
                    evidence.addAll(fromPatterns);
                    evidence.addAll(taggedEvidence(e, v, f.code(), caller));
                    status = ExperienceFacets.PATTERN_ONLY.contains(f.code()) ? taggedStatus(fromPatterns, evidence)
                            : taggedStatus(evidence);
                }
            }
            // An answer the enterprise brought back on EdrakQi's own commission
            // is evidence for the facet that asked for it.
            //
            // Until 5 October 2026 nothing here read an acquisition request at
            // all, and the consequence was quiet: EdrakQi could ask the
            // enterprise for a facet, the enterprise could answer, a validator
            // could confirm the answer, the request could close as settled —
            // and the facet would still read MISSING, because the only
            // evidence this method looked for was knowledge tagged onto the
            // experience and a closed request tags nothing. The whole
            // acquisition line could run to completion and move the gauge by
            // zero.
            //
            // The request is the better place to read from, not merely an
            // available one: it records WHICH FACET its answer serves, and the
            // experience's knowledge_refs is a flat list with no facet
            // granularity at all.
            // ADR-087: money, trust and disputes are the transaction pattern's to answer; an answer brought back is
            // evidence beside it and does not cover them.
            var patternOnly = ExperienceFacets.PATTERN_ONLY.contains(f.code());
            // ADR-093 amendment 2: a confirmed item that lost a resolved contradiction no longer covers the facet.
            // Read before the answer brought back, so a facet that rested on the loser alone looks for one.
            var contested = !f.structural() && !patternOnly;
            var standing = contested ? contradictionsOf(evidence, caller) : ContradictionReading.NONE;
            if (contested && "COVERED".equals(status) && !standing.lost().isEmpty()) {
                status = taggedStatus(evidence.stream().filter(i -> !standing.lost().containsKey(i.id())).toList());
            }
            if (!"COVERED".equals(status)) {
                var brought = broughtBack(e.getPublicId(), f.code(), caller);
                if (brought.isPresent()) {
                    evidence.add(brought.get());
                    status = patternOnly ? "PROPOSED"
                            : "CONFIRMED".equals(brought.get().state()) ? "COVERED" : "PROPOSED";
                }
            }
            var contradictions = List.<Contradiction>of();
            var lostNote = (String) null;
            if (contested) {
                // The answer brought back may itself be disputed: read once more over everything that stands.
                var all = contradictionsOf(evidence, caller);
                if ("COVERED".equals(status) && !all.lost().isEmpty() && evidence.stream()
                        .noneMatch(i -> "CONFIRMED".equals(i.state()) && !all.lost().containsKey(i.id()))) {
                    status = taggedStatus(evidence.stream().filter(i -> !all.lost().containsKey(i.id())).toList());
                }
                if ("COVERED".equals(status) && !all.open().isEmpty()) {
                    status = CONTRADICTED;
                    contradictions = all.open();
                }
                lostNote = all.lost().isEmpty() ? null : String.join(" ", all.lost().entrySet().stream()
                        .map(x -> x.getKey() + " lost " + x.getValue() + ", resolved against it: it no longer covers "
                                + "this facet.").toList());
            }
            var note = f.structural() ? mistaggedFor(e, v, f, caller)
                    : patternOnly && !"COVERED".equals(status) && !evidence.isEmpty() ? PATTERN_ONLY_NOTE
                    : CONTRADICTED.equals(status) ? contradictedNote(contradictions, lostNote)
                    : lostNote;
            facets.add(new FacetCoverage(f.code(), f.title(), f.covers(), status, evidence, f.question(),
                    f.structural(), note, aspectConfirmers(e.getPublicId(), f.code(), evidence), contradictions));
        }
        var covered = (int) facets.stream().filter(fc -> "COVERED".equals(fc.status())).count();

        // Business approval: the people's acts, all on the record.
        var approval = new ArrayList<Check>();
        approval.add(new Check("experience", "The experience is confirmed", v.getState() == LifecycleState.CONFIRMED,
                v.getState() == LifecycleState.CONFIRMED ? "confirmed by " + v.getValidatedBy() : v.getState().name().toLowerCase() + " — " + party(v.getOwnerFunction()) + " decides"));
        approval.add(new Check("assembly", "The assembly is confirmed", assembly.isPresent() && assembly.get().getState() == LifecycleState.CONFIRMED,
                assembly.map(av -> av.getAssembly().getPublicId() + " v" + av.getVersion() + " is " + av.getState().name().toLowerCase()).orElse("no assembly proposed yet")));
        var personaFacet = facets.stream().filter(fc -> fc.code().equals("personas")).findFirst().orElseThrow();
        var personaItems = personaFacet.evidence().stream().filter(i -> "persona".equals(i.note())).count();
        approval.add(new Check("personas", "Every persona is confirmed", "COVERED".equals(personaFacet.status()),
                personaItems == 0 ? "no persona named" : personaItems + " persona(s), " + personaFacet.status().toLowerCase()));
        var openDecisions = caller.mayReadProposals() ? decisions.findProposedForExperience(e.getId()) : List.<DecisionRecord>of();
        approval.add(new Check("decisions", "No decision is left open", openDecisions.isEmpty(),
                openDecisions.isEmpty() ? "every decision for it is confirmed" : openDecisions.stream().map(d -> d.getPublicId() + " " + words(d.getTitle())).reduce((a, b) -> a + "; " + b).orElse("")));
        // ADR-087: the experience is delivered only as value changes hands in it, so a confirmed transaction pattern
        // must say how: who takes part, the steps, the money, the trust and the disputes.
        approval.add(patternCheck(records.patterns(), facets));
        // A contradicted facet says which contradiction blocks it (ADR-093 amendment 2).
        var uncovered = facets.stream().filter(fc -> !"COVERED".equals(fc.status()))
                .map(fc -> CONTRADICTED.equals(fc.status()) ? fc.title() + " (contradicted: "
                        + String.join("; ", fc.contradictions().stream().map(Contradiction::words).toList())
                        + " — a person with authority resolves it)" : fc.title()).toList();
        approval.add(new Check("facets", "Every facet of its nature is covered by something confirmed", uncovered.isEmpty(),
                uncovered.isEmpty() ? covered + " of " + facets.size() : "still open: " + String.join(", ", uncovered)));

        // EdrakQi's verification: deterministic, from the record — nothing inferred.
        var feasibility = new ArrayList<Check>();
        var gaps = new ArrayList<String>();
        String readyOn = null;
        var promised = PromisedCapabilities.NONE;
        if (assembly.isEmpty()) {
            feasibility.add(new Check("assembly", "An assembly with its steps exists", false, "no assembly: the flow is not governed"));
        } else {
            var av = assembly.get();
            var steps = new ArrayList<>(av.getNodes());
            steps.sort(java.util.Comparator.comparingInt(AssemblyNode::getOrdinal));
            feasibility.add(new Check("assembly", "An assembly with its steps exists", !steps.isEmpty(), av.getAssembly().getPublicId() + " v" + av.getVersion() + ", " + steps.size() + " step(s)"));
            feasibility.add(new Check("validator", "The EAL validator accepts it", av.isValid(), av.isValid() ? "valid" : "the validator refused it; see the assembly"));
            var story = storyboards.find(av.getAssembly().getPublicId(), av.getVersion()).orElse(Map.of());
            // ADR-086: every step rests on a confirmed ISC capability, a builder block a person confirmed, or a gap
            // a person of ISC owns (accepted with a route and an owner, or resolved). Anything else names its step.
            var guaranteeService = capabilityGuarantee == null ? null : capabilityGuarantee.getIfAvailable();
            var inputs = new ArrayList<com.isc.edrak.capabilitygap.CapabilityGuarantee.StepInput>();
            for (var n : steps) {
                var sb = story.get(n.getNodeKey());
                var label = sb != null && nb(sb.label()) ? sb.label() : n.getNodeKey();
                inputs.add(new com.isc.edrak.capabilitygap.CapabilityGuarantee.StepInput(n.getNodeKey(), words(label),
                        n.getCapabilityRef(), n.isCapabilityGap()));
            }
            if (guaranteeService != null) {
                var verdict = guaranteeService.check(e.getId(), inputs);
                gaps.addAll(verdict.gaps());
                feasibility.add(new Check("capabilities", "Every step rests on a confirmed ISC capability or builder block, or on a gap a person of ISC owns",
                        verdict.ok(), verdict.detail()));
                // Audit item 8: an accepted gap passes the check as a promise, not as a capability that stands. Said
                // in its own line, which passes and changes nothing, so the readiness never reads as built on
                // capabilities when it rests on promises.
                readyOn = verdict.readyOn();
                promised = PromisedCapabilities.of(verdict.promised());
                if (promised.count() > 0) {
                    feasibility.add(new Check(PROMISED_CHECK, "What the steps rest on, beside capabilities that stand",
                            true, promisedLine(promised), true));
                }
            } else {
                // C-14: without the guarantee nothing is verified, and an unverified step is never a pass. (The
                // weaker list that stood here let a declared gap through with nobody owning it.)
                feasibility.add(new Check("capabilities", "Every step rests on a confirmed ISC capability or builder "
                        + "block, or on a gap a person of ISC owns", false,
                        "the capability guarantee is not available, so no step is verified"));
            }
            var cost = steps.stream().mapToInt(n -> n.getInteractionCost() == null ? 0 : n.getInteractionCost()).sum();
            var budget = v.getInteractionBudget();
            feasibility.add(new Check("budget", "It stays within the interaction budget", budget == null || cost <= budget,
                    budget == null ? cost + " deliberate action(s); no budget set on the experience" : cost + " of " + budget + " deliberate actions"));
            var storyboarded = steps.stream().allMatch(n -> story.get(n.getNodeKey()) != null && nb(story.get(n.getNodeKey()).label()));
            feasibility.add(new Check("blueprint", "Every step is drawn for a person (actor, chapter, action)", storyboarded,
                    storyboarded ? "the blueprint is complete" : "some steps have no actor or action in words"));
        }
        // Audit C-3 (ADR-103 K): the design a person chose is what is built; readiness checks the assembly, so it says
        // whether that assembly is the chosen design, and blocks while no assembly realises it.
        var chosenDesign = chosenDesign(e, assembly.map(av -> av.getAssembly().getPublicId()).orElse(null), caller);
        if (chosenDesign != null) {
            feasibility.add(new Check(DESIGN_CHECK, "The journey checked here is the design a person chose",
                    chosenDesign.realised(), chosenDesign.detail()));
        }
        // ADR-087: every flow of a confirmed pattern is a step of the journey, or the journey does not deliver it.
        var behind = patternsBehind(records.patterns(), assembly);
        feasibility.add(flowCheck(behind, assembly.isPresent()));
        feasibility.add(new Check("critic", "The critic finds no violation of the Constitution", critique != null && violations == 0,
                critique == null ? "the critic could not run" + (criticFailure == null ? "" : ": " + QuotedData.json(criticFailure, LONG_CHARS)) : violations + " violation(s), " + critique.advisories() + " advisory"));
        // An agent reading the journey never reads a person's override reason (ADR-068 amendment 1).
        var requests = buildRequests.forExperience(e.getPublicId()).stream().map(r -> r.forReader(caller)).toList();
        var handed = requests.stream().anyMatch(r -> r.experienceVersion() == v.getVersion() && !BuildRequestStore.WITHDRAWN.equals(r.state()));
        var approvalPass = approval.stream().allMatch(Check::ok);
        var feasibilityPass = feasibility.stream().allMatch(Check::ok);
        var state = handed ? "HANDED_OVER" : approvalPass && feasibilityPass ? "BUILD_READY" : "NOT_READY";
        // What a readiness rests on is said only of one that stands (BUILD_READY, or handed over); the list stays.
        if ("NOT_READY".equals(state)) {
            readyOn = null;
        }
        var verdicts = gateVerdicts.getIfAvailable();
        var gate = verdicts == null ? null : verdicts.latest(e.getPublicId()).map(x -> x.forReader(caller)).orElse(null);
        return new Readiness(state, facets, covered, facets.size(),
                new Gate("approval", approvalPass ? "PASS" : "BLOCKED", approval),
                new Gate("feasibility", feasibilityPass ? "PASS" : "BLOCKED", feasibility), gaps, requests, builder, gate,
                behind, readyOn, promised, chosenDesign);
    }

    /**
     * Audit C-3: the design a person chose for the experience (the CHOSEN DAL-), its newest round and the round it was
     * chosen on, and whether {@code assemblyRef} realises it: an ASSEMBLY design drawn on that assembly, or any design
     * resting on it (its rests_on names it). Null when none is chosen.
     */
    ChosenDesign chosenDesign(com.isc.edrak.experience.Experience e, String assemblyRef, CallerIdentity caller) {
        var rows = jdbc.queryForList("SELECT a.public_id, a.name, a.basis, a.basis_key, a.rests_on, a.classification, "
                + "(SELECT max(c.round) FROM design_alternative_comparison c WHERE c.alternative_id = a.id) AS round, "
                + "(SELECT max(c.round) FROM design_alternative_comparison c WHERE c.alternative_id = a.id "
                + "AND c.compared_at <= a.decided_at) AS decided_round "
                + "FROM design_alternative a WHERE a.experience_id = ? AND a.state = 'CHOSEN'", e.getId());
        if (rows.isEmpty()) {
            return null;
        }
        var r = rows.getFirst();
        var ref = String.valueOf(r.get("public_id"));
        var basis = String.valueOf(r.get("basis"));
        var round = r.get("round") == null ? null : ((Number) r.get("round")).intValue();
        var decided = r.get("decided_round") == null ? null : ((Number) r.get("decided_round")).intValue();
        var restsOn = new ArrayList<String>();
        try {
            if (r.get("rests_on") instanceof java.sql.Array a) {
                for (var o : (Object[]) a.getArray()) {
                    restsOn.add(String.valueOf(o));
                }
            }
        } catch (java.sql.SQLException unreadable) {
            // read as resting on nothing: not realised, which blocks rather than passes
        }
        var basisKey = String.valueOf(r.get("basis_key"));
        var realised = assemblyRef != null && (("ASSEMBLY".equals(basis)
                && (basisKey.equals(assemblyRef) || basisKey.startsWith(assemblyRef + " ")))
                || restsOn.contains(assemblyRef));
        var classification = r.get("classification") == null ? null
                : com.isc.edrak.common.Classification.valueOf(String.valueOf(r.get("classification")));
        var name = classification != null && caller.mayRead(classification) ? String.valueOf(r.get("name")) : null;
        var at = ref + (round == null ? "" : "@" + round);
        var detail = realised ? at + " (" + basis + ") is realised by " + assemblyRef
                : "the chosen design " + at + " (" + basis + ") is not yet realised by an assembly"
                + (assemblyRef == null ? "" : ": " + assemblyRef + " is not it")
                + "; draw the journey of the chosen design, or choose the journey as drawn";
        return new ChosenDesign(ref, round, decided, basis, name, realised, realised ? assemblyRef : null, detail);
    }

    /** ADR-086: register standings, read as everywhere else (aliases resolve). Optional, as the gates are. */
    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.capabilitycontext.CapabilityStandings> standings;

    @org.springframework.beans.factory.annotation.Autowired
    void setCapabilityStandings(
            org.springframework.beans.factory.ObjectProvider<com.isc.edrak.capabilitycontext.CapabilityStandings> standings) {
        this.standings = standings;
    }

    /**
     * Audit C-12: whether ISC holds a capability a step names — a register row a person of ISC confirmed, not retired
     * ({@code CapabilityStandings.Status#guaranteed}). A row only proposed, a builder's announcement or a retired row
     * is not held, whatever the register lists.
     */
    boolean held(String cap) {
        var s = standings == null ? null : standings.getIfAvailable();
        if (s != null) {
            return s.of(cap).status().guaranteed();
        }
        return capabilities.findByRegistryId(cap).or(() -> capabilities.findByPublicId(cap))
                .map(c -> com.isc.edrak.capabilitycontext.CapabilityStandings.statusOf(c).guaranteed()).orElse(false);
    }

    /** "capabilities: 8 steps rest on promised capabilities (GAP-…, …); 4 of them ISC builds or acquires". */
    static String promisedLine(PromisedCapabilities p) {
        var n = p.count();
        return "capabilities: " + n + (n == 1 ? " step rests" : " steps rest") + " on promised capabilities ("
                + String.join(", ", p.refs()) + "); " + p.iscPromised() + " of them ISC builds or acquires, "
                + (n - p.iscPromised()) + " the builder builds; none is resolved yet";
    }

    /**
     * ADR-093 amendment 2: what the contradictions on a facet's confirmed evidence say. {@code lost}: a covering item
     * on the losing side of a resolved {@code CONTRADICTS} (archived, resolved in favour of the other side), by item,
     * with the relationship; {@code open}: each CONFIRMED {@code CONTRADICTS} on a covering item that did not lose.
     */
    record ContradictionReading(Map<String, String> lost, List<Contradiction> open) {
        static final ContradictionReading NONE = new ContradictionReading(Map.of(), List.of());
    }

    /**
     * The contradictions touching the confirmed knowledge and decisions among a facet's evidence, either end of the
     * relation (ADR-038: directed for storage, symmetric in meaning). Open is CONFIRMED — acknowledged and not
     * resolved; a PROPOSED contradiction is somebody's claim nobody has acknowledged, and changes nothing here. A
     * resolution that names no surviving side (scoped, withdrawn) leaves both standing.
     *
     * <p>A transaction pattern is not an end a {@code CONTRADICTS} may take (RelationshipType), and a pattern has no
     * contest of its own yet, so the facets only a pattern covers (money, trust, disputes) are not read here.
     */
    ContradictionReading contradictionsOf(List<Item> evidence, CallerIdentity caller) {
        var ids = evidence.stream().filter(i -> "CONFIRMED".equals(i.state()) && i.id() != null
                        && (i.id().startsWith("KN") || i.id().startsWith("DEC-")))
                .map(Item::id).distinct().toArray(String[]::new);
        if (ids.length == 0) {
            return ContradictionReading.NONE;
        }
        var rows = jdbc.queryForList("""
                SELECT x.rel, x.state, x.covering, x.won, x.decided,
                       coalesce((SELECT public_id FROM knowledge_entry WHERE id = x.other),
                                (SELECT public_id FROM decision_record WHERE id = x.other),
                                (SELECT public_id FROM experience WHERE id = x.other),
                                (SELECT public_id FROM learning WHERE id = x.other)) AS other_ref,
                       array_to_string(ARRAY(SELECT classification FROM knowledge_version WHERE knowledge_id = x.other
                                 UNION SELECT classification FROM decision_record WHERE id = x.other
                                 UNION SELECT classification FROM experience_version WHERE experience_id = x.other
                                 UNION SELECT classification FROM learning_version WHERE learning_id = x.other), ',')
                           AS classes
                FROM (SELECT r.public_id AS rel, r.state, s.public_id AS covering,
                             CASE WHEN r.source_object_id = s.id THEN r.target_object_id ELSE r.source_object_id END
                                 AS other,
                             coalesce(r.resolved_in_favour_of = s.id, false) AS won,
                             r.resolved_in_favour_of IS NOT NULL AS decided
                      FROM knowledge_relationship r
                      JOIN (SELECT id, public_id FROM knowledge_entry WHERE public_id = ANY(?)
                            UNION ALL SELECT id, public_id FROM decision_record WHERE public_id = ANY(?)) s
                        ON s.id IN (r.source_object_id, r.target_object_id)
                      WHERE r.relationship_type = 'CONTRADICTS' AND r.state IN ('CONFIRMED', 'ARCHIVED')) x
                ORDER BY x.rel, x.covering""", ids, ids);
        var lost = new LinkedHashMap<String, String>();
        var open = new ArrayList<Contradiction>();
        for (var r : rows) {
            var covering = String.valueOf(r.get("covering"));
            var rel = String.valueOf(r.get("rel"));
            if ("ARCHIVED".equals(r.get("state"))) {
                if (Boolean.TRUE.equals(r.get("decided")) && !Boolean.TRUE.equals(r.get("won"))) {
                    lost.putIfAbsent(covering, rel);
                }
                continue;
            }
            var classes = String.valueOf(r.get("classes"));
            var cleared = classes.isBlank() || java.util.Arrays.stream(classes.split(",")).allMatch(c -> {
                try {
                    return caller.mayRead(com.isc.edrak.common.Classification.valueOf(c.strip()));
                } catch (IllegalArgumentException unknown) {
                    return false;
                }
            });
            var other = r.get("other_ref") == null ? null : String.valueOf(r.get("other_ref"));
            open.add(new Contradiction(rel, covering, cleared ? other : null, !cleared));
        }
        open.removeIf(c -> lost.containsKey(c.covering()));
        return new ContradictionReading(java.util.Collections.unmodifiableMap(lost), List.copyOf(open));
    }

    /** What a contradicted facet says beside its evidence. */
    private static String contradictedNote(List<Contradiction> open, String lostNote) {
        var said = "Contradicted: " + String.join("; ", open.stream().map(Contradiction::words).toList())
                + ". The record holds two things that cannot both hold, so the facet is not covered until a person "
                + "with authority over the area resolves the contradiction (ADR-038): in favour of the covering "
                + "side, and the facet is covered again; against it, and it is missing.";
        return lostNote == null ? said : said + " " + lostNote;
    }

    /** What a facet only a confirmed transaction pattern covers says when something else was filed for it. */
    static final String PATTERN_ONLY_NOTE = "Only a confirmed transaction pattern (TXP-) linked to the experience "
            + "covers this facet (ADR-087). What else is filed here is shown, and does not cover it.";

    /** The approval line: a confirmed pattern stands behind the experience and says money, trust and disputes. */
    static Check patternCheck(List<RecordEvidence.Pattern> patterns, List<FacetCoverage> facets) {
        var label = "A confirmed transaction pattern says how value changes hands: its money flow, trust and dispute rules";
        var confirmed = patterns.stream().filter(RecordEvidence.Pattern::confirmed).toList();
        if (confirmed.isEmpty()) {
            var waiting = patterns.stream().map(p -> p.ref() + " v" + p.version() + " is " + p.state().toLowerCase())
                    .toList();
            return new Check("transaction-pattern", label, false, waiting.isEmpty()
                    ? "no transaction pattern is linked to it — by the version's record, the experience, a confirmed "
                    + "service of it or a confirmed solution; Nawaar brings one with the experts, and a person confirms it"
                    : "no confirmed transaction pattern: " + String.join("; ", waiting)
                    + " — a person with authority over its area confirms it");
        }
        var missing = new ArrayList<String>();
        for (var code : ExperienceFacets.PATTERN_ONLY) {
            var fc = facets.stream().filter(x -> x.code().equals(code)).findFirst().orElse(null);
            if (fc == null || !"COVERED".equals(fc.status())) {
                missing.add(ExperienceFacets.byCode(code).title().toLowerCase());
            }
        }
        var refs = String.join(", ", confirmed.stream().map(p -> p.ref() + " v" + p.version()).toList());
        return missing.isEmpty()
                ? new Check("transaction-pattern", label, true, refs + " confirmed: money flow, trust and dispute rules "
                + "on the record")
                : new Check("transaction-pattern", label, false, refs + " confirmed, and no confirmed pattern says: "
                + String.join(", ", missing) + " — propose the pattern's next version with them");
    }

    /** The patterns whole, each flow beside the step of the latest assembly that carries it. */
    private List<PatternBehind> patternsBehind(List<RecordEvidence.Pattern> patterns,
                                               java.util.Optional<com.isc.edrak.assembly.AssemblyVersion> assembly) {
        var covering = new ArrayList<com.isc.edrak.assembly.PatternJourney.Covering>();
        if (assembly.isPresent()) {
            var av = assembly.get();
            var story = storyboards.find(av.getAssembly().getPublicId(), av.getVersion()).orElse(Map.of());
            var nodes = new ArrayList<>(av.getNodes());
            nodes.sort(java.util.Comparator.comparingInt(AssemblyNode::getOrdinal));
            for (var n : nodes) {
                var sb = story.get(n.getNodeKey());
                covering.add(new com.isc.edrak.assembly.PatternJourney.Covering(n.getNodeKey(),
                        sb == null ? null : sb.actor(), sb == null ? null : sb.label(),
                        sb == null ? List.of() : sb.covers()));
            }
        }
        var out = new ArrayList<PatternBehind>();
        for (var p : patterns) {
            var flows = com.isc.edrak.assembly.PatternJourney.coverage(
                    com.isc.edrak.assembly.PatternJourney.flows(p.ref(), p.steps(), p.exchangeList()), covering);
            out.add(new PatternBehind(p.ref(), p.version(), p.state(), p.name(), p.summary(), p.via(),
                    p.validatedBy(), p.parties(), p.exchangeList(), p.steps(), p.moneyFlow(), p.settlement(),
                    p.trustRules(), p.disputeRules(), p.riskCarrierList(), flows));
        }
        return out;
    }

    /** The feasibility line: every flow of every confirmed pattern is carried by a step of the journey. */
    static Check flowCheck(List<PatternBehind> behind, boolean hasAssembly) {
        var label = "Every flow of the confirmed transaction pattern is a step of the journey";
        var confirmed = behind.stream().filter(p -> "CONFIRMED".equals(p.state())).toList();
        if (confirmed.isEmpty()) {
            return new Check("pattern-flows", label, false, "no confirmed transaction pattern for the journey to follow");
        }
        if (!hasAssembly) {
            return new Check("pattern-flows", label, false, "no assembly: no step carries " + String.join(", ",
                    confirmed.stream().map(PatternBehind::ref).toList()));
        }
        var open = new ArrayList<String>();
        var flows = 0;
        for (var p : confirmed) {
            flows += p.flows().size();
            var uncovered = com.isc.edrak.assembly.PatternJourney.uncovered(p.flows());
            if (!uncovered.isEmpty()) {
                open.add(p.ref() + ": " + uncovered.size() + " of " + p.flows().size() + " flow(s) carried by no step — "
                        + String.join("; ", uncovered.stream().map(c -> new com.isc.edrak.assembly.PatternJourney.Flow(
                        c.key(), c.actor(), c.action(), c.kind()).said()).toList()));
            }
        }
        return open.isEmpty()
                ? new Check("pattern-flows", label, true, flows + " flow(s) of " + String.join(", ",
                confirmed.stream().map(PatternBehind::ref).toList()) + ", each carried by a step")
                : new Check("pattern-flows", label, false, String.join(". ", open)
                + ". Propose the journey with edrak.propose_assembly naming the transactionPattern; a step says the "
                + "flows it carries in covers");
    }

    /**
     * The pain facet: COVERED by a confirmed pain in the person's words (a {@code PAIN-} the version was composed
     * from or is confirmed to be felt in), or when everything cited for it is confirmed; PROPOSED while something
     * stands that a person has not confirmed; MISSING when nothing does.
     */
    static String painStatus(List<Item> items) {
        if (items.isEmpty()) {
            return "MISSING";
        }
        var confirmedPain = items.stream().anyMatch(i -> RecordEvidence.NOTE_PAIN.equals(i.note())
                && "CONFIRMED".equals(i.state()));
        return confirmedPain || items.stream().allMatch(i -> "CONFIRMED".equals(i.state())) ? "COVERED" : "PROPOSED";
    }

    /** A facet read from evidence: COVERED by any confirmed item, PROPOSED by a proposal alone, else MISSING. */
    static String taggedStatus(List<Item> evidence) {
        return evidence.isEmpty() ? "MISSING"
                : evidence.stream().anyMatch(i -> "CONFIRMED".equals(i.state())) ? "COVERED" : "PROPOSED";
    }

    /**
     * ADR-087: a facet only a confirmed transaction pattern covers — COVERED by a confirmed pattern's item, PROPOSED
     * while anything else stands for it, MISSING when nothing does.
     */
    static String taggedStatus(List<Item> fromPatterns, List<Item> evidence) {
        return fromPatterns.stream().anyMatch(i -> "CONFIRMED".equals(i.state())) ? "COVERED"
                : evidence.isEmpty() ? "MISSING" : "PROPOSED";
    }

    /**
     * What covers a tagged facet: knowledge whose concept codes carry
     * {@code facet:<code>} and are bound to this experience (by tag or by the
     * experience citing it), and decisions filed for it whose text carries the
     * same token. Confirmed first, proposed after; rejected never.
     */
    /**
     * Knowledge filed against a facet that knowledge cannot cover.
     *
     * <p>Six of the sixteen are read from the record's own fields: who acts
     * in it is a confirmed persona, what it achieves is a confirmed outcome,
     * the journey is a confirmed assembly. A sentence about any of them is
     * worth having and is not the thing itself.
     *
     * <p>EdrakQi filed two of these from a conversation on 27 September —
     * "نتيجة تجربة تأجير المعدات" tagged {@code facet:outcome}, the delivery
     * options tagged {@code facet:personas} — and they sit there looking like
     * coverage. Confirming them would move nothing, and the person who
     * confirmed them would have no way to know why. So the facet says it.
     */
    private String mistaggedFor(com.isc.edrak.experience.Experience e, ExperienceVersion v,
                                ExperienceFacets.Facet f, CallerIdentity caller) {
        var filed = taggedEvidence(e, v, f.code(), caller);
        if (filed.isEmpty()) {
            return null;
        }
        return filed.size() + " item(s) of knowledge are filed against this facet — "
                + filed.stream().map(Item::id).reduce((a, b) -> a + ", " + b).orElse("")
                + " — and cannot cover it: this facet is read from what the record holds, not from "
                + "what was said about it. " + whatCoversIt(f.code());
    }

    /** What a structural facet is actually read from. */
    private static String whatCoversIt(String code) {
        return switch (code) {
            case "pain" -> "It is covered by a confirmed pain the experience was composed from or is confirmed to be "
                    + "felt in, or by confirmed knowledge of the pain, cited by the experience.";
            case "outcome" -> "It is covered by a confirmed outcome definition — the metric, its unit and its target.";
            case "personas" -> "It is covered by a confirmed persona for every actor, each defined by name.";
            case "journey" -> "It is covered by the assembly, confirmed.";
            case "capabilities" -> "It is covered when every capability it names is confirmed in ISC's register, or is a gap a person of ISC owns.";
            case "principles" -> "It is covered by the critic finding no violation against the Constitution.";
            default -> "";
        };
    }

    /**
     * ADR-068: who confirmed this facet's confirmed knowledge as an aspect of
     * this experience, as the aspect record holds it. Empty when nobody did —
     * which is every facet confirmed through the ordinary confirmation.
     */
    private List<String> aspectConfirmers(String experienceRef, String code, List<Item> evidence) {
        var confirmed = evidence.stream()
                .filter(i -> "knowledge".equals(i.note()) && "CONFIRMED".equals(i.state()))
                .map(Item::id).distinct().toArray(String[]::new);
        if (confirmed.length == 0) {
            return List.of();
        }
        return jdbc.queryForList("SELECT DISTINCT confirmed_by_kind || ':' || CASE WHEN confirmed_by_kind = 'CAPABILITY' "
                        + "THEN registry_id ELSE coalesce(signatory_function, signatory_subject) END AS who "
                        + "FROM aspect_confirmation WHERE experience_ref = ? AND facet_code = ? AND decision = 'CONFIRMED' "
                        + "AND knowledge_public_id = ANY(?) ORDER BY 1",
                String.class, experienceRef, code, confirmed);
    }

    private List<Item> taggedEvidence(com.isc.edrak.experience.Experience e, ExperienceVersion v, String code, CallerIdentity caller) {
        var out = new ArrayList<Item>();
        var tag = ExperienceFacets.tag(code);
        var bound = ExperienceFacets.EXPERIENCE_TAG_PREFIX + e.getPublicId();
        var cited = nz(v.getKnowledgeRefs()).toArray(String[]::new);
        var states = caller.mayReadProposals() ? "('CONFIRMED','PROPOSED')" : "('CONFIRMED')";
        for (var m : jdbc.queryForList("SELECT DISTINCT ON (k.public_id) k.public_id, kv.title, kv.state, kv.created_by, kv.created_at::text AS at "
                + "FROM knowledge_version kv JOIN knowledge_entry k ON k.id = kv.knowledge_id "
                + "WHERE kv.state IN " + states + " AND kv.concept_codes @> ARRAY[?]::text[] AND (kv.concept_codes @> ARRAY[?]::text[] OR k.public_id = ANY(?)) "
                + "ORDER BY k.public_id, CASE kv.state WHEN 'CONFIRMED' THEN 0 ELSE 1 END, kv.version DESC", tag, bound, cited)) {
            out.add(new Item(String.valueOf(m.get("public_id")), String.valueOf(m.get("title")), String.valueOf(m.get("state")),
                    String.valueOf(m.get("created_by")), String.valueOf(m.get("at")), "knowledge"));
        }
        var all = new ArrayList<DecisionRecord>(decisions.findConfirmedForExperience(e.getId()));
        if (caller.mayReadProposals()) all.addAll(decisions.findProposedForExperience(e.getId()));
        for (var d : all) {
            var text = String.join(" ", nz(d.getTitle()), nz(d.getContext()), nz(d.getDecision()), nz(d.getRationale()));
            if (text.contains(tag)) {
                out.add(new Item(d.getPublicId(), d.getTitle(), d.getState().name(), d.getCreatedBy(), d.getCreatedAt().toString(), "decision"));
            }
        }
        return out;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    // ── the graph ──────────────────────────────────────────────────────────


    private Graph graphOf(com.isc.edrak.experience.Experience e, ExperienceVersion v, CritiqueReport critique) {
        var findingsByStep = new LinkedHashMap<String, List<String>>();
        if (critique != null) {
            for (var f : critique.findings()) {
                if (f.step() != null && !f.step().isBlank()) {
                    findingsByStep.computeIfAbsent(f.step(), k -> new ArrayList<>()).add(f.severity() + " " + f.principleCode() + ": " + f.message());
                }
            }
        }
        // 1. The governed assembly, when one exists: steps, the outcomes they require and produce, the dependencies.
        // The confirmed assembly; else the latest proposal (several may be proposed at once).
        var assembly = latestAssembly(e);
        if (assembly.isPresent()) {
            var av = assembly.get();
            var nodes = new ArrayList<Node>();
            var edges = new ArrayList<Edge>();
            nodes.add(new Node("start", "START", nb(v.getTrigger()) ? v.getTrigger() : "It begins", "The first interaction: what starts the experience.", null, null, null, null, 0, List.of()));
            var states = new LinkedHashMap<String, String>();
            var steps = new ArrayList<>(av.getNodes());
            steps.sort(java.util.Comparator.comparingInt(AssemblyNode::getOrdinal));
            var story = storyboards.find(av.getAssembly().getPublicId(), av.getVersion()).orElse(Map.of());
            for (var n : steps) {
                var cap = n.getCapabilityRef();
                // Audit C-12: REGISTERED only for a capability ISC confirmed and has not retired.
                var registered = cap != null && held(cap);
                var sb = story.get(n.getNodeKey());
                var words = n.getNodeKey().replace('_', ' ').replace('-', ' ');
                // Without a storyboard: the actor is the first word of the key when it names a person, else ISC.
                var first = words.split(" ")[0];
                var inferredActor = java.util.Set.of("holder", "seeker", "owner", "renter", "merchant", "customer", "person", "applicant", "employee", "user", "buyer", "seller", "driver", "patient", "citizen").contains(first)
                        ? Character.toUpperCase(first.charAt(0)) + first.substring(1) : "ISC";
                var actor = sb != null && nb(sb.actor()) ? sb.actor() : inferredActor;
                var phase = sb != null && nb(sb.phase()) ? sb.phase() : "";
                var label = sb != null && nb(sb.label()) ? sb.label() : Character.toUpperCase(words.charAt(0)) + words.substring(1);
                nodes.add(new Node(n.getNodeKey(), "STEP", label,
                        "Interaction point " + n.getOrdinal() + (cap == null ? "" : ", performed by " + cap) + ".",
                        cap, cap == null ? null : registered ? "REGISTERED" : "NOT_REGISTERED", n.getInteractionCost(),
                        n.getInteractionJustification() == null ? null : n.getInteractionJustification().name(), n.getOrdinal(),
                        findingsByStep.getOrDefault(n.getNodeKey(), List.of()), actor, phase,
                        nz(n.getRequiresOutcomes()), nz(n.getProducesOutcomes())));
                for (var o : nz(n.getRequiresOutcomes())) {
                    states.putIfAbsent("state:" + o, o);
                    edges.add(new Edge("state:" + o, n.getNodeKey(), "requires"));
                }
                for (var o : nz(n.getProducesOutcomes())) {
                    states.putIfAbsent("state:" + o, o);
                    edges.add(new Edge(n.getNodeKey(), "state:" + o, "produces"));
                }
            }
            states.forEach((k, o) -> nodes.add(new Node(k, "STATE", o, "A state of the world the experience relies on or brings about.", null, null, null, null, 0, List.of())));
            if (!steps.isEmpty()) {
                edges.add(new Edge("start", steps.get(0).getNodeKey(), "then"));
            }
            for (var ed : av.getEdges()) {
                edges.add(new Edge(ed.getFromNodeKey(), ed.getToNodeKey(), ed.getOutcome()));
            }
            nodes.add(new Node("end", "END", nb(v.getDesiredHumanOutcome()) ? v.getDesiredHumanOutcome() : "The outcome", "What is true for the person when the pain is gone.", null, null, null, null, steps.size() + 1, List.of()));
            if (!steps.isEmpty()) {
                edges.add(new Edge(steps.get(steps.size() - 1).getNodeKey(), "end", "then"));
            }
            return new Graph("ASSEMBLY", "From the governed assembly " + av.getAssembly().getPublicId() + " v" + av.getVersion() + " (" + av.getState().name().toLowerCase() + ").", nodes, edges);
        }
        // 2. The flow the conversation revealed: the last reveal in a conversation that produced this experience.
        var reveal = latestReveal(e.getPublicId());
        if (reveal != null && reveal.get("steps") instanceof List<?> steps && !steps.isEmpty()) {
            return graphFromReveal(reveal, nb(v.getTrigger()) ? v.getTrigger() : "It begins",
                    nb(v.getDesiredHumanOutcome()) ? v.getDesiredHumanOutcome() : "The outcome", findingsByStep);
        }
        // 3. A sketch from the record alone.
        var nodes = new ArrayList<Node>();
        var edges = new ArrayList<Edge>();
        nodes.add(new Node("start", "START", nb(v.getTrigger()) ? v.getTrigger() : "It begins", "The first interaction: what starts the experience.", null, null, null, null, 0, List.of()));
        var k = 0;
        for (var pc : nz(v.getPreconditions())) {
            k++;
            nodes.add(new Node("pre" + k, "STATE", pc, "Must be true before it starts.", null, null, null, null, 0, List.of()));
            edges.add(new Edge("pre" + k, "start", "requires"));
        }
        var c = 0;
        var prev = "start";
        for (var cap : nz(v.getCapabilityRefs())) {
            c++;
            var registered = capabilities.findByRegistryId(cap).isPresent() || capabilities.findByPublicId(cap).isPresent();
            nodes.add(new Node("cap" + c, "STEP", cap, "A capability the experience composes; its place in the flow is not yet described.", cap, registered ? "REGISTERED" : "NOT_REGISTERED", null, null, c, List.of()));
            edges.add(new Edge(prev, "cap" + c, "then"));
            prev = "cap" + c;
        }
        nodes.add(new Node("end", "END", nb(v.getDesiredHumanOutcome()) ? v.getDesiredHumanOutcome() : "The outcome", "What is true for the person when the pain is gone.", null, null, null, null, c + 1, List.of()));
        edges.add(new Edge(prev, "end", "then"));
        return new Graph("SKETCH", "A sketch from the record: trigger, preconditions, capabilities, outcome. No flow has been revealed or assembled yet.", nodes, edges);
    }

    /** The last reveal in any conversation that produced this experience, as a plain map; null when none. */
    @SuppressWarnings("unchecked")

    /** The blueprint from a reveal's steps, capabilities and what must be true. */
    private Graph graphFromReveal(Map<String, Object> reveal, String fallbackTrigger, String fallbackOutcome, Map<String, List<String>> findingsByStep) {
        var steps = reveal.get("steps") instanceof List<?> l ? l : List.of();
        if (steps.isEmpty()) {
            return new Graph("REVEAL", "EdrakQi revealed this experience without its steps yet.", List.of(), List.of());
        }
            var nodes = new ArrayList<Node>();
            var edges = new ArrayList<Edge>();
            var trigger = reveal.get("trigger") instanceof String tr && !tr.isBlank() ? tr : fallbackTrigger;
            nodes.add(new Node("start", "START", trigger, "The first interaction: what starts the experience.", null, null, null, null, 0, List.of()));
            var caps = new ArrayList<Map<?, ?>>();
            if (reveal.get("capabilities") instanceof List<?> cl) {
                for (var c : cl) {
                    if (c instanceof Map<?, ?> m) caps.add(m);
                }
            }
            var prev = "start";
            var i = 0;
            for (var st : steps) {
                i++;
                var key = "step" + i;
                var text = String.valueOf(st);
                // A capability named in the reveal whose words appear in the step is attached to it.
                String cap = null;
                String capStatus = null;
                for (var c : caps) {
                    var name = String.valueOf(c.get("name"));
                    var first = name.toLowerCase().split("[ ,]")[0];
                    if (first.length() > 3 && text.toLowerCase().contains(first)) {
                        cap = name;
                        capStatus = c.get("status") == null ? "UNKNOWN" : String.valueOf(c.get("status"));
                        break;
                    }
                }
                var firstWord = text.strip().split("[\\s:,]+")[0].toLowerCase();
                var actor = java.util.Set.of("holder", "seeker", "owner", "renter", "merchant", "customer", "person", "both", "applicant", "employee", "user", "buyer", "seller").contains(firstWord)
                        ? Character.toUpperCase(firstWord.charAt(0)) + firstWord.substring(1) : "ISC";
                nodes.add(new Node(key, "STEP", text, text, cap,
                        capStatus == null ? null : capStatus.equals("HELD") ? "REGISTERED" : capStatus.equals("MISSING") ? "NOT_REGISTERED" : "UNKNOWN",
                        null, null, i, findingsByStep.getOrDefault(key, List.of()), actor, "", List.of(), List.of()));
                edges.add(new Edge(prev, key, "then"));
                prev = key;
            }
            var outcome = reveal.get("outcome") instanceof String o && !o.isBlank() ? o : fallbackOutcome;
            nodes.add(new Node("end", "END", outcome, "What is true for the person when the pain is gone.", null, null, null, null, i + 1, List.of()));
            edges.add(new Edge(prev, "end", "then"));
            var must = reveal.get("mustBeTrue") instanceof List<?> mb ? mb : List.of();
            var k = 0;
            for (var m : must) {
                k++;
                nodes.add(new Node("must" + k, "STATE", String.valueOf(m), "Must be true for the experience to work.", null, null, null, null, 0, List.of()));
                edges.add(new Edge("must" + k, "start", "requires"));
            }
            return new Graph("REVEAL", "From the flow EdrakQi revealed in the conversation — not yet assembled; an assembly (EAL) makes it governed.", nodes, edges);
    }

    private Map<String, Object> latestReveal(String experiencePublicId) {
        var source = conversationSource.getIfAvailable();
        return source == null ? null : source.latestRevealFor(experiencePublicId);
    }

    /**
     * The conversations that produced an experience, in the shape the journey
     * has always published: one map per conversation, keyed as the columns
     * were, a missing purpose left null.
     */
    private List<Map<String, Object>> conversationsThatProduced(String experiencePublicId) {
        var source = conversationSource.getIfAvailable();
        if (source == null) {
            return List.of();
        }
        var out = new ArrayList<Map<String, Object>>();
        for (var c : source.producing(experiencePublicId)) {
            var row = new java.util.LinkedHashMap<String, Object>();
            row.put("id", c.id());
            row.put("purpose", c.purpose());
            row.put("opened_by", c.openedBy());
            row.put("counterpart", c.counterpart());
            row.put("opened_at", c.openedAt());
            out.add(row);
        }
        return out;
    }

    private static Stage stage(String key, List<Item> items, List<String> missing, List<String> principles) {
        var status = missing.isEmpty() ? "done" : items.isEmpty() ? "missing" : "partial";
        return new Stage(key, status, items, missing, principles);
    }

    /** How much of a name or label the readiness quotes, and of anything longer. */
    static final int NAME_CHARS = 200;
    static final int LONG_CHARS = 500;

    /**
     * Words a proposer or an agent wrote, inside a sentence EdrakQi composes.
     *
     * <p>The readiness checks and gaps are not only for the review page: the
     * conversation's readiness tool hands them to the model, and the build
     * package carries them to the builder. A decision title, a storyboard label
     * or an exception message written raw reads there as part of EdrakQi's
     * sentence; as a JSON string it cannot leave its quotes.
     */
    static String words(String s) {
        return QuotedData.json(s, NAME_CHARS);
    }

    /** A function code or registry id as it is; anything else — a free-text owner, an old answerer — quoted. */
    static String party(String name) {
        if (name != null && (com.isc.edrak.ecosystem.AnswerAuthorityService.FUNCTION_CODE.matcher(name).matches()
                || (name.length() <= 128 && com.isc.edrak.ecosystem.AnswerAuthorityService.REGISTRY_ID.matcher(name).matches()))) {
            return name;
        }
        return QuotedData.json(name, 64);
    }

    /** A capability reference as it is when it is shaped like one (no space, quote or line break); else quoted. */
    static String ref(String r) {
        return r != null && r.matches("[A-Za-z0-9][A-Za-z0-9_.:/-]{0,127}") ? r : words(r);
    }

    private static boolean nb(String s) {
        return s != null && !s.isBlank();
    }

    private static <T> List<T> nz(List<T> l) {
        return l == null ? List.of() : l;
    }
}
