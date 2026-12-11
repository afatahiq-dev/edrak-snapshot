package com.isc.edrak.composition;

import com.isc.edrak.assembly.EalDocument;
import com.isc.edrak.assembly.EalParser;
import com.isc.edrak.assembly.Journey;
import com.isc.edrak.assembly.PatternJourney;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.capabilitycontext.CapabilityStandings;
import com.isc.edrak.common.Classification;
import com.isc.edrak.experience.ExperienceLifecycleService;
import com.isc.edrak.experience.ProposeExperienceCommand;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.mcp.McpToolService;
import com.isc.edrak.pain.PainOrigin;
import com.isc.edrak.pain.PainRegister;
import com.isc.edrak.pain.PainRelationType;
import com.isc.edrak.pain.ProposePainRelationshipCommand;
import com.isc.edrak.recall.RecallEngine;
import com.isc.edrak.recall.RecallQuery;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.transaction.TransactionPatternRegister;
import jakarta.persistence.EntityManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * EdrakQi composes an experience and its assembly from its kernels around a core pain (ADR-107, A; owner, 27 November
 * 2026: "I don't see the construction of any mature experience and I don't see the intervention of the kernels").
 *
 * <p>What it is made of, read from the record and nothing else:
 * <ul>
 *   <li><b>The cluster.</b> The core pain (a confirmed version, ruled core on any basis) and the confirmed pains of
 *       its area related to it by structure: a symptom of it, an association of the same core pain, a pain felt in
 *       the same agent draft (core-ruled ones first). Never by similarity of their words (ADR-046 ruling M(c)). One
 *       design per agent draft: a core pain felt in a draft another core pain was composed from is answered by that
 *       composition.</li>
 *   <li><b>The ingredients.</b> The confirmed personas the cluster's pains are felt by; confirmed knowledge of the
 *       area, recalled as knowledge is recalled; the area's transaction patterns (a confirmed one is composed from, a
 *       proposed one is cited as proposed); ISC capabilities their owners confirmed (any other is a declared gap,
 *       named as what it is); the principles and the outcome definition that are on the record.</li>
 *   <li><b>The material.</b> An agent's draft for the same pains (owner, Q1: kept as material): its words and its
 *       journey's steps are offered, cited in the composition, never confirmed as they stand.</li>
 * </ul>
 *
 * <p>What it writes, in one transaction: a PROPOSED experience version of origin {@code COMPOSED} (code
 * {@code composed-pain-…}, a new version each time what it is made of changes), the REMOVES edges of the pains a step
 * removes, the assembly through the same journey path an agent uses (origin {@code COMPOSED}), and the {@code CPS-}
 * composition: cluster, ingredients with their states, the material, what is still open, and EdrakQi's checks. When
 * what an experience needs is missing (no business outcome to name), nothing is proposed and the composition is
 * OPEN, saying what. Nothing here confirms anything.
 *
 * <p>The one judgement not read from the record, which step removes which pain, is {@link PainPlacement}'s, held to
 * the steps and pains offered. Composing again with nothing changed writes nothing (the fingerprint).
 */
@Service
public class KernelComposer {

    private static final Logger log = LoggerFactory.getLogger(KernelComposer.class);

    public static final String COMPOSED_BY = "edrakqi";
    public static final String OBJECT = "EXPERIENCE_COMPOSITION";
    public static final String ACTION = "EXPERIENCE_COMPOSED";
    public static final String CODE_PREFIX = "composed-";

    static final int CLUSTER_MAX = 40;
    static final int KNOWLEDGE_MAX = 5;
    static final int PATTERNS_MAX = 5;

    /** Facets a composition can leave open; each becomes a request to Nawaar in stage 3. */
    public static final String OPEN_PERSONAS = "personas";
    public static final String OPEN_KNOWLEDGE = "knowledge";
    public static final String OPEN_PATTERN = "transaction-pattern";
    public static final String OPEN_JOURNEY = "journey";
    public static final String OPEN_OUTCOME = "outcome";
    public static final String OPEN_CAPABILITIES = "capabilities";
    public static final String OPEN_PAINS = "pains-not-removed";

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;
    private final ExperienceLifecycleService experiences;
    private final McpToolService tools;
    private final PainRegister pains;
    private final EalParser parser;
    private final CapabilityStandings standings;
    private final ObjectProvider<RecallEngine> recall;
    private final ObjectProvider<TransactionPatternRegister> patterns;
    private final AuditService audit;
    private final ObjectMapper json;
    private final Clock clock;
    private final EntityManager entities;
    private final TransactionTemplate tx;
    private final TransactionTemplate own;
    private PainPlacement placement;

    public KernelComposer(JdbcTemplate jdbc, ExperienceLifecycleService experiences, McpToolService tools,
                          PainRegister pains, EalParser parser, CapabilityStandings standings,
                          ObjectProvider<RecallEngine> recall, ObjectProvider<TransactionPatternRegister> patterns,
                          AuditService audit, ObjectMapper json, Clock clock, EntityManager entities,
                          PlatformTransactionManager transactions, PainPlacement placement) {
        this.jdbc = jdbc;
        this.named = new NamedParameterJdbcTemplate(jdbc);
        this.experiences = experiences;
        this.tools = tools;
        this.pains = pains;
        this.parser = parser;
        this.standings = standings;
        this.recall = recall;
        this.patterns = patterns;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
        this.entities = entities;
        this.placement = placement;
        this.tx = new TransactionTemplate(transactions);
        this.own = new TransactionTemplate(transactions);
        this.own.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** For tests: what places the pains. Returns what it replaced. */
    public PainPlacement setPlacement(PainPlacement placement) {
        var was = this.placement;
        this.placement = placement;
        return was;
    }

    // =================================================================================================================
    // what a composition says
    // =================================================================================================================

    /** A pain of the cluster and why it is in it ({@code core}, {@code symptom}, {@code same-core}, {@code same-draft}). */
    public record ClusterPain(String pain, long version, String via, String statement, String feltBy,
                              List<String> personaCodes, String classification) {
    }

    /** One ingredient, with its standing on the record when it was composed. */
    public record Ingredient(String ref, String state, String note) {
    }

    /** One composition, as written. {@code unchanged} when composing again found nothing different. */
    public record Composition(String ref, String corePain, String state, String experience, Long experienceVersion,
                              String assembly, Long assemblyVersion, List<String> open, boolean unchanged) {
    }

    // =================================================================================================================
    // composing
    // =================================================================================================================

    /**
     * Composes for the core pain named. Writes a new composition only when what it is made of changed since the last
     * one; a composition that fails is recorded FAILED and the next run tries again.
     *
     * @throws RefusedException the pain is not a live confirmed pain ruled core ({@code NOT_A_CORE_PAIN}, 409)
     */
    public Composition compose(String corePainRef, String occasion) {
        var caller = CallerIdentity.system(COMPOSED_BY);
        var core = core(corePainRef);
        var cluster = cluster(core);
        var draft = draft(core, cluster);
        if (draft != null) {
            // One design per agent draft: every core pain felt in it is in the cluster of the first composed around it.
            var covering = composedFrom(draft.ref(), core.painId());
            if (covering.isPresent()) {
                var l = covering.get();
                return new Composition(l.ref(), core.ref(), l.state(), l.experience(), l.experienceVersion(),
                        l.assembly(), l.assemblyVersion(), l.open(), true);
            }
        }
        var assemblyDraft = draft == null ? null : assemblyDraft(draft);
        var answers = answers(subjectOf(core, draft));
        var personas = personas(cluster, draft, answers);
        var knowledge = knowledge(core, cluster, caller, answers);
        var txps = patterns(core, draft, answers);
        var outcome = outcome(core.area(), answers);
        var principles = draft == null ? List.<String>of() : principles(draft.principles());
        var fingerprint = fingerprint(core, cluster, draft, assemblyDraft, personas, knowledge, txps, outcome,
                principles, answers);
        var last = latest(core.painId());
        if (last.isPresent() && fingerprint.equals(last.get().fingerprint()) && !"FAILED".equals(last.get().state())) {
            var l = last.get();
            return new Composition(l.ref(), core.ref(), l.state(), l.experience(), l.experienceVersion(), l.assembly(),
                    l.assemblyVersion(), l.open(), true);
        }
        try {
            return composeNow(core, cluster, draft, assemblyDraft, personas, knowledge, txps, outcome, principles,
                    fingerprint, occasion, caller);
        } catch (RuntimeException failure) {
            log.warn("EdrakQi did not compose for {}: {}", core.ref(), failure.getMessage());
            var ref = own.execute(s -> {
                var r = nextRef();
                insert(r, core, "FAILED", fingerprint, cluster, Map.of(), List.of(), Map.of(), Map.of(), null, null,
                        null, null, occasion, String.valueOf(failure.getMessage()));
                return r;
            });
            return new Composition(ref, core.ref(), "FAILED", null, null, null, null, List.of(), false);
        }
    }

    private Composition composeNow(Core core, List<ClusterPain> cluster, Draft draft, AssemblyDraft assemblyDraft,
                                   Personas personas, Knowledge knowledge, List<Pattern> txps, Outcome outcome,
                                   List<String> principles, String fingerprint, String occasion,
                                   CallerIdentity caller) {
        var open = new ArrayList<String>();
        if (personas.confirmed().isEmpty() || !personas.unconfirmed().isEmpty()) {
            open.add(OPEN_PERSONAS);
        }
        if (knowledge.refs().isEmpty()) {
            open.add(OPEN_KNOWLEDGE);
        }
        var confirmedPattern = txps.stream().filter(p -> "CONFIRMED".equals(p.state())).findFirst().orElse(null);
        if (confirmedPattern == null) {
            open.add(OPEN_PATTERN);
        }

        // The journey: the agent's draft steps, else the confirmed pattern's flows; capabilities held to ISC's register.
        var capabilityNotes = new ArrayList<Ingredient>();
        var steps = new ArrayList<Journey.Step>();
        String patternRef = null;
        List<String> success = List.of();
        List<String> preconditions = List.of();
        List<String> constitution = principles;
        String journeyIntent = null;
        if (assemblyDraft != null) {
            for (var s : assemblyDraft.document().steps()) {
                steps.add(step(s, assemblyDraft.storyboard().get(s.id()), capabilityNotes));
            }
            success = assemblyDraft.document().successRequires();
            preconditions = assemblyDraft.document().preconditions();
            journeyIntent = assemblyDraft.document().intent();
        } else if (confirmedPattern != null && patterns.getIfAvailable() != null) {
            var version = patterns.getObject().require(confirmedPattern.ref(), caller);
            var derived = PatternJourney.derive(PatternJourney.flows(confirmedPattern.ref(), version.getSteps(),
                    version.getExchanges()));
            steps.addAll(derived);
            patternRef = confirmedPattern.ref();
            success = derived.isEmpty() ? List.of() : derived.get(derived.size() - 1).produces();
            journeyIntent = version.getName();
        }
        if (steps.isEmpty()) {
            open.add(OPEN_JOURNEY);
        }
        if (steps.stream().anyMatch(Journey.Step::gap)) {
            open.add(OPEN_CAPABILITIES);
        }

        // Whom it serves, what it is for: the draft's words when there is one; else the core pain and the area's outcome.
        var name = draft != null ? draft.name() : clip(core.statement(), 80);
        var intent = draft != null ? draft.intent() : "Remove the pain: " + core.statement();
        var human = draft != null ? draft.humanOutcome() : "The pain is gone: " + core.statement();
        var business = draft != null ? draft.businessOutcome()
                : outcome == null ? null : outcome.name() + (outcome.description() == null ? ""
                : ": " + outcome.description());
        if (business == null || business.isBlank()) {
            open.add(OPEN_OUTCOME);
        }

        // Which step removes which pain.
        var placed = List.<PainPlacement.Placed>of();
        var placer = placement;
        if (!steps.isEmpty() && placer != null) {
            var stepViews = steps.stream().map(s -> new PainPlacement.StepView(s.id(), s.actor(), s.label(),
                    s.produces())).toList();
            var painViews = cluster.stream().map(p -> new PainPlacement.PainView(p.pain(), p.statement(), p.feltBy()))
                    .toList();
            placed = PainPlacement.held(placer.place(name, stepViews, painViews, classification(cluster, draft)),
                    stepViews, painViews);
        }
        var removedBy = new LinkedHashMap<String, String>();
        placed.forEach(p -> p.pains().forEach(r -> removedBy.put(r, p.step())));
        var notRemoved = new ArrayList<Map<String, Object>>();
        for (var p : cluster) {
            if (!removedBy.containsKey(p.pain())) {
                notRemoved.add(Map.of("pain", p.pain(), "why", steps.isEmpty() ? "there is no journey yet"
                        : placer == null || !placer.available() ? "nothing could place it on a step (no model)"
                        : "no step of the journey removes it"));
            }
        }
        if (!notRemoved.isEmpty()) {
            open.add(OPEN_PAINS);
        }
        var placedSteps = new ArrayList<Journey.Step>();
        for (var s : steps) {
            var mine = placed.stream().filter(p -> p.step().equals(s.id())).findFirst();
            placedSteps.add(mine.map(p -> new Journey.Step(s.id(), s.actor(), s.phase(), s.label(),
                    s.gap() ? null : s.capability(), s.gap(), s.requires(), s.produces(), s.cost(), s.justification(),
                    s.covers(), p.pains(), p.how())).orElse(s));
        }

        var ingredients = new LinkedHashMap<String, Object>();
        ingredients.put("personas", personas.confirmed().stream().map(c -> new Ingredient(c, "CONFIRMED", null))
                .toList());
        ingredients.put("unconfirmedPersonas", personas.unconfirmed());
        ingredients.put("knowledge", knowledge.refs());
        if (knowledge.note() != null) {
            ingredients.put("knowledgeNote", knowledge.note());
        }
        ingredients.put("patterns", txps.stream().map(p -> new Ingredient(p.ref(), p.state(), p.name())).toList());
        ingredients.put("capabilities", capabilityNotes);
        ingredients.put("principles", principles);
        ingredients.put("outcome", outcome == null ? null : new Ingredient(outcome.ref(), outcome.state(),
                outcome.name()));
        var material = new LinkedHashMap<String, Object>();
        if (draft != null) {
            material.put("experience", draft.ref());
            material.put("experienceVersion", draft.version());
            material.put("experienceState", draft.state());
            material.put("proposedBy", draft.createdBy());
        }
        if (assemblyDraft != null) {
            material.put("assembly", assemblyDraft.ref());
            material.put("assemblyVersion", assemblyDraft.version());
        }
        if (patternRef != null) {
            material.put("journeyFrom", patternRef);
        }
        var checks = new LinkedHashMap<String, Object>();
        checks.put("placementAvailable", placer != null && placer.available());
        checks.put("removed", removedBy);
        checks.put("notRemoved", notRemoved);
        checks.put("steps", placedSteps.size());
        checks.put("onCapabilities", placedSteps.stream().filter(s -> !s.gap()).count());
        checks.put("gaps", placedSteps.stream().filter(Journey.Step::gap).count());

        if (open.contains(OPEN_OUTCOME)) {
            var ref = tx.execute(s -> {
                var r = nextRef();
                insert(r, core, "OPEN", fingerprint, cluster, ingredients, open, checks, material, null, null, null,
                        null, occasion, null);
                audit.recordAllowed(caller, ACTION, OBJECT, null, r, null, Map.of("corePain", core.ref(),
                        "state", "OPEN", "open", open));
                return r;
            });
            return new Composition(ref, core.ref(), "OPEN", null, null, null, null, List.copyOf(open), false);
        }

        var command = new ProposeExperienceCommand(CODE_PREFIX + core.ref().toLowerCase(Locale.ROOT), name, intent,
                draft == null ? null : draft.trigger(), draft == null ? List.of() : draft.preconditions(),
                personas.confirmed(), human, business, principles, draft == null ? null : draft.interactionBudget(),
                placedSteps.stream().filter(s -> !s.gap()).map(Journey.Step::capability).distinct().toList(),
                List.of(), knowledge.refs(), domains(core, draft), classification(cluster, draft), null, null,
                draft == null ? null : draft.ownerFunction());
        var recordRefs = new ArrayList<String>();
        cluster.forEach(p -> recordRefs.add(p.pain()));
        txps.stream().filter(p -> "CONFIRMED".equals(p.state())).forEach(p -> recordRefs.add(p.ref()));
        var steps2 = List.copyOf(placedSteps);
        var success2 = success;
        var preconditions2 = preconditions;
        var constitution2 = constitution;
        var journeyIntent2 = journeyIntent == null ? intent : journeyIntent;
        var patternRef2 = patternRef;

        return tx.execute(s -> {
            var ref = nextRef();
            // The core pain it was composed from is linked whether or not a journey step removes it yet: on 11 December
            // 14 composed experiences had no pain on the record because only placed pains were tied.
            var version = experiences.proposeComposed(command.withPainRefs(List.of(core.ref())),
                    List.copyOf(new LinkedHashSet<>(recordRefs)), ref,
                    caller);
            var experienceRef = version.getExperience().getPublicId();
            // The core pain's link is already made with the version; written out so tie() reads it and does not
            // propose it twice.
            entities.flush();
            for (var pain : removedBy.keySet()) {
                tie(pain, experienceRef, ref, caller);
            }
            // The journey's check that a pain it removes is tied to the experience reads the table.
            entities.flush();
            String assembly = null;
            Long assemblyVersion = null;
            if (!steps2.isEmpty()) {
                var success3 = success2.isEmpty() ? steps2.get(steps2.size() - 1).produces() : success2;
                var proposal = tools.proposeJourney(experienceRef, journeyIntent2, constitution2, preconditions2,
                        steps2, success3, "EdrakQi composed it from its kernels (" + ref + ", ADR-107).",
                        version.getClassification().name(), version.getOwnerFunction(), patternRef2, caller);
                assembly = proposal.assembly();
                assemblyVersion = proposal.version();
                checks.put("assemblyValid", proposal.valid());
                checks.put("validation", proposal.validation());
                entities.flush();
                jdbc.update("""
                        update assembly_version av set origin = 'COMPOSED', origin_ref = ?
                        from assembly a where a.id = av.assembly_id and a.public_id = ? and av.version = ?""",
                        ref, assembly, assemblyVersion);
            }
            insert(ref, core, "COMPOSED", fingerprint, cluster, ingredients, open, checks, material, experienceRef,
                    version.getVersion(), assembly, assemblyVersion, occasion, null);
            var detail = new LinkedHashMap<String, Object>();
            detail.put("corePain", core.ref());
            detail.put("experience", experienceRef);
            detail.put("experienceVersion", version.getVersion());
            detail.put("assembly", String.valueOf(assembly));
            detail.put("cluster", cluster.size());
            detail.put("open", open);
            audit.recordAllowed(caller, ACTION, OBJECT, null, ref, null, detail);
            return new Composition(ref, core.ref(), "COMPOSED", experienceRef, version.getVersion(), assembly,
                    assemblyVersion, List.copyOf(open), false);
        });
    }

    /** A draft step as a journey step: its capability kept only when ISC's register guarantees it. */
    private Journey.Step step(EalDocument.Step s, Map<String, Object> board, List<Ingredient> notes) {
        String capability = null;
        var named = s.capability();
        if (named != null && !named.startsWith("gap.")) {
            var standing = standings.of(named).status();
            if (!s.gap() && standing.guaranteed()) {
                capability = named;
                notes.add(new Ingredient(named, standing.name(), "on step " + s.id()));
            } else {
                notes.add(new Ingredient(named, standing.name(), "step " + s.id() + " is a declared gap: "
                        + (standing.guaranteed() ? "the draft declared it a gap" : "its owner has not confirmed it")));
            }
        }
        var actor = board == null ? null : text(board.get("actor"));
        var label = board == null ? null : text(board.get("label"));
        var phase = board == null ? null : text(board.get("phase"));
        var interaction = s.interaction();
        return new Journey.Step(s.id(), actor == null ? "ISC" : actor, phase,
                label == null ? s.id().replace('_', ' ') : label, capability, capability == null ? Boolean.TRUE : null,
                s.requires(), s.produces(), interaction == null ? null : interaction.cost(),
                interaction == null || interaction.justification() == null ? null
                        : Journey.Justification.valueOf(interaction.justification().name()), null);
    }

    private void tie(String pain, String experienceRef, String compositionRef, CallerIdentity caller) {
        var live = jdbc.queryForObject("""
                select count(*) from pain_relationship r join pain p on p.id = r.pain_id
                join experience e on e.id = r.experience_id
                where p.public_id = ? and e.public_id = ? and r.relation_type = 'REMOVES'
                  and r.state in ('PROPOSED', 'CONFIRMED')""", Long.class, pain, experienceRef);
        if (live != null && live > 0) {
            return;
        }
        var quotes = jdbc.queryForList("""
                select q.quote from object_source_ref q join pain_version v on v.id = q.object_id
                join pain p on p.id = v.pain_id
                where q.object_type = 'PAIN_VERSION' and p.public_id = ? and q.quote is not null
                order by v.version desc, q.created_at limit 1""", String.class, pain);
        var quote = quotes.isEmpty() ? jdbc.queryForObject("""
                select v.statement from pain_version v join pain p on p.id = v.pain_id
                where p.public_id = ? and v.state = 'CONFIRMED' order by v.version desc limit 1""", String.class, pain)
                : quotes.getFirst();
        pains.proposeRelationship(new ProposePainRelationshipCommand(PainRelationType.REMOVES, pain, experienceRef,
                quote, null, List.of(), PainOrigin.COMPOSITION, compositionRef), caller);
    }

    // =================================================================================================================
    // reading the record
    // =================================================================================================================

    record Core(UUID painId, String ref, long version, String statement, String area, String feltBy,
                List<String> personaCodes, String classification) {
    }

    record Draft(UUID experienceId, String ref, String code, long version, String state, String name, String intent,
                 String trigger, List<String> preconditions, List<String> personaCodes, String humanOutcome,
                 String businessOutcome, List<String> principles, Integer interactionBudget, List<String> domains,
                 String classification, String ownerFunction, String createdBy) {
    }

    record AssemblyDraft(String ref, long version, EalDocument document, Map<String, Map<String, Object>> storyboard) {
    }

    record Personas(List<String> confirmed, List<String> unconfirmed) {
    }

    record Knowledge(List<String> refs, String note) {
    }

    record Pattern(String ref, long version, String state, String name) {
    }

    /** The area's confirmed outcome definition; or, with none, the knowledge an agent brought for it (PROPOSED). */
    record Outcome(String ref, long version, String name, String description, String state) {
    }

    /** What an agent brought in answer to a kernel request about this draft or core pain (ADR-107 B). */
    record Answer(String request, String needed, String ref, Long version) {
    }

    /** The draft a design is composed from, else its core pain: what a kernel request is about. */
    static String subjectOf(Core core, Draft draft) {
        return draft != null ? draft.ref() : core.ref();
    }

    /** The answered kernel requests about the subject, oldest first. */
    List<Answer> answers(String subject) {
        return jdbc.query("""
                select public_id, needed, answered_ref, answered_version from kernel_request
                where subject_ref = ? and state = 'ANSWERED' order by answered_at, public_id""",
                (rs, i) -> new Answer(rs.getString(1), rs.getString(2), rs.getString(3),
                        (Long) rs.getObject(4)), subject);
    }

    private static List<String> answered(List<Answer> answers, String needed) {
        return answers.stream().filter(a -> needed.equals(a.needed())).map(Answer::ref).distinct().toList();
    }

    record Latest(String ref, String state, String fingerprint, String experience, Long experienceVersion,
                  String assembly, Long assemblyVersion, List<String> open) {
    }

    /** The live, confirmed, core-ruled pain named; refused otherwise. */
    Core core(String painRef) {
        var rows = jdbc.query("""
                select p.id, p.public_id, v.version, v.statement, v.area_code, v.felt_by, v.persona_codes,
                       v.classification
                from pain p join pain_version v on v.pain_id = p.id and v.state = 'CONFIRMED'
                where p.public_id = ? and p.archived_at is null and p.merged_into is null
                  and exists (select 1 from pain_core_ruling r where r.pain_id = p.id and r.superseded_at is null
                              and r.core)
                order by v.version desc limit 1""", (rs, i) -> new Core(rs.getObject(1, UUID.class),
                rs.getString(2), rs.getLong(3), rs.getString(4), rs.getString(5), rs.getString(6),
                strings(rs.getArray(7)), rs.getString(8)), painRef == null ? null : painRef.strip());
        if (rows.isEmpty()) {
            throw new RefusedException("NOT_A_CORE_PAIN", 409, painRef + " is not a live confirmed pain ruled core: "
                    + "EdrakQi composes an experience around a core pain only.",
                    "Confirm the pain and rule it core first (Helix's weighing does both).");
        }
        return rows.getFirst();
    }

    /** The core pain first, then the pains related to it by structure, confirmed and of its area. */
    List<ClusterPain> cluster(Core core) {
        var out = new ArrayList<ClusterPain>();
        out.add(new ClusterPain(core.ref(), core.version(), "core", core.statement(), core.feltBy(),
                core.personaCodes(), core.classification()));
        var related = named.query("""
                select p.public_id, v.version, c.via, v.statement, v.felt_by, v.persona_codes, v.classification
                from (
                    select r.pain_ref as ref, 'symptom' as via, 1 as rank from pain_relation r
                    where r.kind = 'MAY_BE_SYMPTOM_OF' and r.related_pain_ref = :core
                    union all
                    select case when a.source_pain_ref = :core then a.target_pain_ref else a.source_pain_ref end,
                           'same-core', 2 from pain_association a
                    where a.kind = 'POSSIBLE_SAME_CORE_PAIN' and coalesce(a.state, '') <> 'REJECTED'
                      and (a.source_pain_ref = :core or a.target_pain_ref = :core)
                    union all
                    select p2.public_id, 'same-draft', 3 from pain_relationship r1
                    join pain_relationship r2 on r2.experience_id = r1.experience_id and r2.relation_type = 'FELT_IN'
                         and r2.state in ('PROPOSED', 'CONFIRMED')
                    join pain p2 on p2.id = r2.pain_id
                    where r1.pain_id = :coreId and r1.relation_type = 'FELT_IN' and r1.state in ('PROPOSED', 'CONFIRMED')
                      and not exists (select 1 from experience_version x where x.experience_id = r1.experience_id
                                      and x.origin = 'COMPOSED')
                ) c
                join pain p on p.public_id = c.ref and p.archived_at is null and p.merged_into is null and p.id <> :coreId
                join pain_version v on v.pain_id = p.id and v.state = 'CONFIRMED' and v.area_code = :area
                order by c.rank,
                         exists (select 1 from pain_core_ruling cr where cr.pain_id = p.id and cr.superseded_at is null
                                 and cr.core) desc,
                         p.public_id""", Map.of("core", core.ref(), "coreId", core.painId(), "area",
                core.area()), (rs, i) -> new ClusterPain(rs.getString(1), rs.getLong(2), rs.getString(3),
                rs.getString(4), rs.getString(5), strings(rs.getArray(6)), rs.getString(7)));
        var seen = new LinkedHashSet<String>();
        seen.add(core.ref());
        for (var p : related) {
            if (out.size() >= CLUSTER_MAX) {
                break;
            }
            if (seen.add(p.pain())) {
                out.add(p);
            }
        }
        return List.copyOf(out);
    }

    /** The agent's draft the core pain is felt in, confirmed first, then one with a journey, then the newest. */
    Draft draft(Core core, List<ClusterPain> cluster) {
        var rows = jdbc.query("""
                select e.id, e.public_id, e.code, v.version, v.state, v.name, v.intent, v.trigger_description,
                       v.preconditions, v.persona_codes, v.desired_human_outcome, v.desired_business_outcome,
                       v.principle_codes, v.interaction_budget, v.domain_codes, v.classification, v.owner_function,
                       v.created_by
                from pain_relationship r join experience e on e.id = r.experience_id
                join lateral (select * from experience_version x where x.experience_id = e.id
                              order by x.version desc limit 1) v on true
                where r.pain_id = ? and r.state in ('PROPOSED', 'CONFIRMED') and r.relation_type in ('FELT_IN', 'REMOVES')
                  and v.state in ('PROPOSED', 'CONFIRMED') and coalesce(v.origin, '') <> 'COMPOSED'
                order by (v.state = 'CONFIRMED') desc,
                         exists (select 1 from assembly a where a.experience_id = e.id) desc,
                         v.created_at desc
                limit 1""", (rs, i) -> new Draft(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                rs.getLong(4), rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8),
                strings(rs.getArray(9)), strings(rs.getArray(10)), rs.getString(11), rs.getString(12),
                strings(rs.getArray(13)), (Integer) rs.getObject(14), strings(rs.getArray(15)), rs.getString(16),
                rs.getString(17), rs.getString(18)), core.painId());
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** The draft's journey, confirmed first, else its newest proposal, with its storyboard by step. */
    AssemblyDraft assemblyDraft(Draft draft) {
        var rows = jdbc.query("""
                select a.public_id, av.version, av.eal_document, sb.storyboard::text
                from assembly a join assembly_version av on av.assembly_id = a.id
                left join assembly_storyboard sb on sb.assembly_public_id = a.public_id and sb.version = av.version
                where a.experience_id = ? and av.state in ('PROPOSED', 'CONFIRMED')
                order by (av.state = 'CONFIRMED') desc, av.version desc limit 1""",
                (rs, i) -> new Object[]{rs.getString(1), rs.getLong(2), rs.getString(3), rs.getString(4)},
                draft.experienceId());
        if (rows.isEmpty()) {
            return null;
        }
        var row = rows.getFirst();
        try {
            var document = parser.parse((String) row[2]);
            var board = new LinkedHashMap<String, Map<String, Object>>();
            if (row[3] != null) {
                var tree = json.readTree((String) row[3]);
                for (var step : tree.path("steps")) {
                    var m = new LinkedHashMap<String, Object>();
                    m.put("actor", step.path("actor").asString(""));
                    m.put("label", step.path("label").asString(""));
                    m.put("phase", step.path("phase").asString(""));
                    board.put(step.path("id").asString(), m);
                }
            }
            return new AssemblyDraft((String) row[0], (Long) row[1], document, board);
        } catch (RuntimeException unreadable) {
            log.info("The journey of {} is not read for composition: {}", draft.ref(), unreadable.getMessage());
            return null;
        }
    }

    Personas personas(List<ClusterPain> cluster, Draft draft, List<Answer> answers) {
        var codes = new LinkedHashSet<String>();
        cluster.forEach(p -> codes.addAll(p.personaCodes()));
        if (draft != null) {
            codes.addAll(draft.personaCodes());
        }
        var brought = answered(answers, "PERSONA");
        if (!brought.isEmpty()) {
            codes.addAll(named.queryForList("select code from persona where public_id in (:refs) order by public_id",
                    Map.of("refs", brought), String.class));
        }
        if (codes.isEmpty()) {
            return new Personas(List.of(), List.of());
        }
        var confirmed = new LinkedHashSet<>(named.queryForList("""
                select distinct pe.code from persona pe join persona_version pv on pv.persona_id = pe.id
                where pv.state = 'CONFIRMED' and pe.code in (:codes)""", Map.of("codes", codes), String.class));
        var mine = codes.stream().filter(confirmed::contains).toList();
        var not = codes.stream().filter(c -> !confirmed.contains(c)).toList();
        return new Personas(mine, not);
    }

    /** Confirmed knowledge of the area, recalled on the cluster's words, as knowledge is recalled. */
    Knowledge knowledge(Core core, List<ClusterPain> cluster, CallerIdentity caller, List<Answer> answers) {
        var recalled = knowledge(core, cluster, caller);
        var brought = answered(answers, "KNOWLEDGE");
        if (brought.isEmpty()) {
            return recalled;
        }
        var refs = new LinkedHashSet<>(recalled.refs());
        refs.addAll(brought);
        var note = "proposed in answer to a kernel request: " + String.join(", ", brought);
        return new Knowledge(List.copyOf(refs), recalled.note() == null ? note : recalled.note() + "; " + note);
    }

    Knowledge knowledge(Core core, List<ClusterPain> cluster, CallerIdentity caller) {
        var engine = recall.getIfAvailable();
        if (engine == null) {
            return new Knowledge(List.of(), "recall is not available on this instance");
        }
        try {
            var question = clip(String.join(" ", cluster.stream().map(ClusterPain::statement).toList()), 1_000);
            var answer = engine.recall(new RecallQuery(question, List.of(core.area()), null, false, KNOWLEDGE_MAX),
                    caller);
            var refs = answer.knowledge() == null ? List.<String>of() : answer.knowledge().stream()
                    .filter(k -> "CONFIRMED".equals(k.state())).map(k -> k.canonicalPublicId()).distinct()
                    .limit(KNOWLEDGE_MAX).toList();
            return new Knowledge(refs, null);
        } catch (RuntimeException failure) {
            return new Knowledge(List.of(), "recall failed: " + failure.getMessage());
        }
    }

    /** The area's transaction patterns and those naming the draft: confirmed first. */
    List<Pattern> patterns(Core core, Draft draft, List<Answer> answers) {
        var brought = answered(answers, "TRANSACTION_PATTERN");
        var names = new ArrayList<String>();
        if (draft != null) {
            names.add(draft.code());
            names.add(draft.ref());
        } else {
            names.add("-");
        }
        return named.query("""
                select t.public_id, v.version, v.state, v.name
                from transaction_pattern t join transaction_pattern_version v on v.pattern_id = t.id
                where t.archived_at is null and v.state in ('CONFIRMED', 'PROPOSED')
                  and (t.domain_code = :area or :area = any(v.domain_codes)
                       or exists (select 1 from unnest(v.experience_refs) x where x in (:names))
                       or t.public_id in (:brought))
                order by (v.state = 'CONFIRMED') desc, (t.public_id in (:brought)) desc, v.proposed_at desc
                limit :max""", Map.of("area", core.area(), "names", names, "max", PATTERNS_MAX,
                        "brought", brought.isEmpty() ? List.of("-") : brought),
                (rs, i) -> new Pattern(rs.getString(1), rs.getLong(2), rs.getString(3), rs.getString(4)));
    }

    Outcome outcome(String area, List<Answer> answers) {
        var confirmed = outcome(area);
        if (confirmed != null) {
            return confirmed;
        }
        var brought = answers.stream().filter(a -> "OUTCOME".equals(a.needed())).reduce((a, b) -> b);
        if (brought.isEmpty()) {
            return null;
        }
        var a = brought.get();
        var rows = jdbc.query("""
                select e.public_id, v.version, v.title, v.content, v.state
                from knowledge_entry e join knowledge_version v on v.knowledge_id = e.id
                where e.public_id = ? and v.version = ?""", (rs, i) -> new Outcome(rs.getString(1), rs.getLong(2),
                rs.getString(3), rs.getString(4), rs.getString(5)), a.ref(), a.version());
        return rows.isEmpty() ? null : rows.getFirst();
    }

    Outcome outcome(String area) {
        var rows = jdbc.query("""
                select o.public_id, v.version, v.name, v.description
                from outcome_definition o join outcome_definition_version v on v.outcome_id = o.id
                where v.state = 'CONFIRMED' and ? = any(v.domain_codes)
                order by v.validated_at desc nulls last limit 1""", (rs, i) -> new Outcome(rs.getString(1),
                rs.getLong(2), rs.getString(3), rs.getString(4), "CONFIRMED"), area);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    List<String> principles(List<String> codes) {
        if (codes.isEmpty()) {
            return List.of();
        }
        var known = new LinkedHashSet<>(named.queryForList(
                "select code from constitution_principle where code in (:codes)", Map.of("codes", codes),
                String.class));
        return codes.stream().filter(known::contains).distinct().toList();
    }

    /** The newest composition around another core pain that read this draft as its material. */
    Optional<Latest> composedFrom(String draftRef, UUID otherThan) {
        var rows = jdbc.query("""
                select public_id, state, fingerprint, experience_ref, experience_version, assembly_ref,
                       assembly_version, open_facets::text
                from experience_composition where material ->> 'experience' = ? and core_pain_id <> ?
                  and state in ('COMPOSED', 'OPEN')
                order by composed_at desc, public_id desc limit 1""", (rs, i) -> new Latest(rs.getString(1),
                rs.getString(2), rs.getString(3), rs.getString(4), (Long) rs.getObject(5), rs.getString(6),
                (Long) rs.getObject(7), openOf(rs.getString(8))), draftRef, otherThan);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    Optional<Latest> latest(UUID painId) {
        var rows = jdbc.query("""
                select public_id, state, fingerprint, experience_ref, experience_version, assembly_ref,
                       assembly_version, open_facets::text
                from experience_composition where core_pain_id = ? order by composed_at desc, public_id desc
                limit 1""", (rs, i) -> new Latest(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                (Long) rs.getObject(5), rs.getString(6), (Long) rs.getObject(7), openOf(rs.getString(8))), painId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    // =================================================================================================================
    // writing the composition
    // =================================================================================================================

    private String nextRef() {
        var n = jdbc.queryForObject("select nextval('experience_composition_seq')", Long.class);
        return "CPS-%08d".formatted(n);
    }

    private void insert(String ref, Core core, String state, String fingerprint, List<ClusterPain> cluster,
                        Map<String, Object> ingredients, List<String> open, Map<String, Object> checks,
                        Map<String, Object> material, String experience, Long experienceVersion, String assembly,
                        Long assemblyVersion, String occasion, String failure) {
        jdbc.update("""
                insert into experience_composition (id, public_id, core_pain_id, core_pain_ref, core_pain_version,
                    area_code, classification, state, fingerprint, cluster, ingredients, open_facets, checks, material, experience_ref,
                    experience_version, assembly_ref, assembly_version, occasion, failure, composed_by, composed_at)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?::jsonb, ?::jsonb, ?::jsonb, ?, ?, ?, ?, ?, ?, ?, ?)""",
                UUID.randomUUID(), ref, core.painId(), core.ref(), core.version(), core.area(),
                classification(cluster, null).name(), state, fingerprint,
                json.writeValueAsString(cluster), json.writeValueAsString(ingredients), json.writeValueAsString(open),
                json.writeValueAsString(checks), json.writeValueAsString(material), experience, experienceVersion,
                assembly, assemblyVersion, occasion, failure, COMPOSED_BY, Timestamp.from(clock.instant()));
    }

    private String fingerprint(Core core, List<ClusterPain> cluster, Draft draft, AssemblyDraft assemblyDraft,
                               Personas personas, Knowledge knowledge, List<Pattern> txps, Outcome outcome,
                               List<String> principles, List<Answer> answers) {
        var canonical = new LinkedHashMap<String, Object>();
        canonical.put("core", core.ref() + "@" + core.version());
        canonical.put("cluster", cluster.stream().map(p -> p.pain() + "@" + p.version()).toList());
        canonical.put("draft", draft == null ? null : draft.ref() + "@" + draft.version());
        canonical.put("journey", assemblyDraft == null ? null : assemblyDraft.ref() + "@" + assemblyDraft.version());
        canonical.put("personas", personas.confirmed());
        canonical.put("knowledge", knowledge.refs());
        canonical.put("patterns", txps.stream().map(p -> p.ref() + "@" + p.version() + ":" + p.state()).toList());
        canonical.put("outcome", outcome == null ? null : outcome.ref() + "@" + outcome.version());
        canonical.put("principles", principles);
        canonical.put("capabilities", assemblyDraft == null ? List.of() : assemblyDraft.document().steps().stream()
                .map(EalDocument.Step::capability).filter(c -> c != null && !c.startsWith("gap."))
                .map(c -> c + ":" + standings.of(c).status()).sorted().toList());
        if (!answers.isEmpty()) {
            // Only when there are answers, so a composition written before stage 3 keeps its fingerprint.
            canonical.put("answers", answers.stream().map(a -> a.request() + "=" + a.ref() + "@" + a.version())
                    .toList());
            canonical.put("unconfirmedPersonas", personas.unconfirmed());
        }
        try {
            var digest = MessageDigest.getInstance("SHA-256")
                    .digest(json.writeValueAsString(canonical).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static List<String> domains(Core core, Draft draft) {
        var out = new LinkedHashSet<String>();
        out.add(core.area());
        if (draft != null) {
            out.addAll(draft.domains());
        }
        return List.copyOf(out);
    }

    /** At least INTERNAL, and at least as sensitive as any pain or draft it is made of. */
    private static Classification classification(List<ClusterPain> cluster, Draft draft) {
        var level = Classification.INTERNAL;
        var levels = new ArrayList<String>();
        cluster.forEach(p -> levels.add(p.classification()));
        if (draft != null) {
            levels.add(draft.classification());
        }
        for (var l : levels) {
            if (l == null) {
                continue;
            }
            var c = Classification.valueOf(l);
            if (c.isAtLeastAsSensitiveAs(level)) {
                level = c;
            }
        }
        return level;
    }

    private List<String> openOf(String text) {
        if (text == null) {
            return List.of();
        }
        var out = new ArrayList<String>();
        json.readTree(text).forEach(n -> out.add(n.asString()));
        return out;
    }

    private static List<String> strings(java.sql.Array array) throws java.sql.SQLException {
        if (array == null) {
            return List.of();
        }
        var values = (Object[]) array.getArray();
        var out = new ArrayList<String>();
        for (var v : values) {
            if (v != null) {
                out.add(v.toString());
            }
        }
        return out;
    }

    private static String text(Object o) {
        return o == null || o.toString().isBlank() ? null : o.toString();
    }

    private static String clip(String s, int max) {
        if (s == null) {
            return "";
        }
        var t = s.strip().replaceAll("\\s+", " ");
        return t.length() <= max ? t : t.substring(0, max - 1).strip() + "…";
    }

    /** The open facets, in the order a reader takes them. */
    public static final List<String> FACETS = List.of(OPEN_OUTCOME, OPEN_PERSONAS, OPEN_JOURNEY, OPEN_PAINS,
            OPEN_CAPABILITIES, OPEN_KNOWLEDGE, OPEN_PATTERN);

    /** Set for the console: what each open facet asks for. */
    static final Set<String> KNOWN = Set.copyOf(FACETS);
}
