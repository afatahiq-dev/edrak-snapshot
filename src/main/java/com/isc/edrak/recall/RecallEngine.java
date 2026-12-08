package com.isc.edrak.recall;

import com.isc.edrak.common.Classification;
import com.isc.edrak.common.TextSimilarity;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.graph.CanonicalObjectType;
import com.isc.edrak.graph.CognitiveGraph;
import com.isc.edrak.graph.GraphProperties;
import com.isc.edrak.experience.ExperienceRecallService;
import com.isc.edrak.experience.SimilarExperienceQuery;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.knowledge.KnowledgeVersion;
import com.isc.edrak.knowledge.KnowledgeVersionRepository;
import com.isc.edrak.recall.shadow.ShadowDistinctivenessProbe;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.semantic.EmbeddingModel;
import com.isc.edrak.semantic.SemanticIndex;
import com.isc.edrak.semantic.EmbeddingException;
import com.isc.edrak.semantic.SemanticCircuitBreaker;
import com.isc.edrak.semantic.SemanticIndexException;
import com.isc.edrak.semantic.SemanticSearchFilter;
import com.isc.edrak.semantic.SemanticBackground;
import com.isc.edrak.semantic.SemanticFloor;
import com.isc.edrak.semantic.SemanticPayload;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The Edrak Recall Engine (specification section 11).
 *
 * <p>Section 11 opens by saying what this is not: "It is not 'retrieve top 5
 * chunks and prompt an LLM'." The difference is the order of operations. Hard
 * gates — authorization, lifecycle, effective date, integrity — run before
 * anything is ranked, and ranking only ever reorders what has already been
 * permitted. No weight, score or similarity can promote a record the caller may
 * not see, because such records never reach the ranking stage at all.
 *
 * <p>The steps of section 11 map onto this class in order:
 *
 * <ol>
 *   <li>Authenticate caller — done by the resource server before we are called.</li>
 *   <li>Interpret recall intent — {@link IntentInterpreter}.</li>
 *   <li>Build authorization/security filter — from the caller's clearance.</li>
 *   <li>Build domain, lifecycle and effective-date filter — from the intent.</li>
 *   <li>Semantic candidate search — Qdrant.</li>
 *   <li>Lexical/metadata search — PostgreSQL full text.</li>
 *   <li>Relationship expansion — M6; the seam is marked below.</li>
 *   <li>Merge and deduplicate candidate canonical IDs.</li>
 *   <li>Fetch canonical versions from PostgreSQL.</li>
 *   <li>Validate content hash.</li>
 *   <li>Apply authority, time, lifecycle and security gates.</li>
 *   <li>Detect contradictory candidates.</li>
 *   <li>Rank.</li>
 *   <li>Assemble the minimum relevant context.</li>
 *   <li>LLM reasoning — optional in section 11, and absent: no model adapter is
 *       configured, and the contract of section 11.2 returns structured objects
 *       rather than prose.</li>
 *   <li>Return structured objects, provenance and warnings.</li>
 * </ol>
 */
@Service
public class RecallEngine {

    private static final Logger log = LoggerFactory.getLogger(RecallEngine.class);

    static final String ACTION_RECALL = "KNOWLEDGE_RECALLED";
    static final String OBJECT_RECALL = "RECALL_QUERY";

    /** Two claims this similar are treated as covering the same ground. */
    private static final double CONFLICT_THRESHOLD = 0.6;

    /**
     * How many candidates each retrieval arm may contribute before merging.
     * Wider than the result limit on purpose: a candidate that one arm ranks
     * tenth may be the one the other arm ranks first.
     */
    private static final int CANDIDATE_POOL = 50;

    /**
     * How many prior experiences accompany a knowledge answer. Small on
     * purpose: this is context for assembling, not a catalogue, and section 11
     * step 14 asks for the minimum relevant context rather than everything
     * that matched.
     */
    private static final int EXPERIENCE_LIMIT = 5;

    private static final int DEFAULT_LIMIT = 10;

    /**
     * How many retrieved candidates seed the graph expansion. Expanding from
     * every hit would multiply the candidate pool by the average degree of the
     * graph, and the tail of a result list is the least worth exploring.
     */
    private static final int GRAPH_SEED_LIMIT = 10;

    private final IntentInterpreter intentInterpreter;
    private final SemanticIndex semanticIndex;
    private final EmbeddingModel embeddingModel;
    private final SemanticCircuitBreaker circuitBreaker;
    private final KnowledgeVersionRepository versionRepository;
    private final CognitiveGraph cognitiveGraph;
    private final GraphProperties graphProperties;
    private final RankingProperties ranking;
    private final AnswerabilityMeasure answerability;

    /** C-12: each result held to the floor that decided the answer (edrak.recall.floor-each-result). */
    private boolean floorEachResult = true;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setFloorEachResult(@org.springframework.beans.factory.annotation.Value(
            "${edrak.recall.floor-each-result:true}") boolean floorEachResult) {
        this.floorEachResult = floorEachResult;
    }
    private final ExperienceRecallService experienceRecallService;
    private final ExperienceContextAssembler experienceContext;
    private final com.isc.edrak.domain.DomainRegistryService domainRegistry;
    private final AuditService auditService;
    private final com.isc.edrak.graph.RelationshipService relationships;
    private final com.isc.edrak.observability.LatencyMetrics latencyMetrics;
    /**
     * Ruling R-A4-02's shadow measurement, absent unless its switch is on.
     * An ObjectProvider rather than the bean, so "it changed no decision" is a
     * fact about the wiring: with the switch off there is no bean to call.
     */
    private final ObjectProvider<ShadowDistinctivenessProbe> shadow;
    /** The corpus background the knowledge answerability floor is read from (see {@link AnswerabilityMeasure}). */
    private final SemanticBackground semanticBackground;
    private final Clock clock;

    public RecallEngine(IntentInterpreter intentInterpreter,
                        SemanticIndex semanticIndex,
                        EmbeddingModel embeddingModel,
                        SemanticCircuitBreaker circuitBreaker,
                        KnowledgeVersionRepository versionRepository,
                        CognitiveGraph cognitiveGraph,
                        GraphProperties graphProperties,
                        RankingProperties ranking,
                        ExperienceRecallService experienceRecallService,
                        ExperienceContextAssembler experienceContext,
                        com.isc.edrak.domain.DomainRegistryService domainRegistry,
                        AuditService auditService,
                        com.isc.edrak.observability.LatencyMetrics latencyMetrics,
                        com.isc.edrak.graph.RelationshipService relationships,
                        ObjectProvider<ShadowDistinctivenessProbe> shadow,
                        SemanticBackground semanticBackground,
                        Clock clock) {
        this.shadow = shadow;
        this.semanticBackground = semanticBackground;
        this.relationships = relationships;
        this.domainRegistry = domainRegistry;
        this.intentInterpreter = intentInterpreter;
        this.semanticIndex = semanticIndex;
        this.embeddingModel = embeddingModel;
        this.circuitBreaker = circuitBreaker;
        this.versionRepository = versionRepository;
        this.cognitiveGraph = cognitiveGraph;
        this.graphProperties = graphProperties;
        this.ranking = ranking;
        this.answerability = new AnswerabilityMeasure(ranking.answerabilityFloor());
        this.experienceRecallService = experienceRecallService;
        this.experienceContext = experienceContext;
        this.auditService = auditService;
        this.latencyMetrics = latencyMetrics;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public RecallResponse recall(RecallQuery query, CallerIdentity caller) {
        // Section 25 states this target as a p95, so it is measured here rather
        // than at the HTTP edge: an HTTP timer misses every call arriving over
        // MCP, which is most of them.
        return latencyMetrics.timeRecall(() -> doRecall(query, caller));
    }

    private RecallResponse doRecall(RecallQuery query, CallerIdentity caller) {
        var queryId = UUID.randomUUID().toString();
        var warnings = new ArrayList<String>();

        // Step 2.
        var intent = intentInterpreter.interpret(query, caller);
        if (intent.normalizedQuestion().isBlank()) {
            return empty(queryId, intent, List.of("The question was empty."));
        }

        // Steps 3 and 4: one filter, built once, applied to both retrieval arms
        // so neither can be laxer than the other.
        var states = intent.states();
        var filter = new SemanticSearchFilter(
                states, caller.clearance(), intent.domains(), intent.asOf());

        // Steps 5 and 6.
        if (query.includeProposed() && !caller.mayReadProposals()) {
            // A statement about this caller's own authority, which is safe to
            // make: it says nothing about whether any proposal exists.
            warnings.add("Proposed work was requested and this identity may not read it, so "
                    + "only confirmed knowledge was searched. Reading work in progress needs "
                    + "the scope to take part in it.");
        }

        var leg = new SemanticLeg();
        var semantic = semanticCandidates(intent, filter, warnings, leg);
        var lexical = lexicalCandidates(intent, caller, warnings);
        // Each arm reports the other's emptiness; when both are empty the two
        // reports contradict each other. Say the one true thing instead.
        if (semantic.isEmpty() && lexical.isEmpty()) {
            warnings.removeIf(w -> w.contains("results come from lexical search alone")
                    || w.contains("results come from semantic similarity alone"));
            warnings.add("Neither the semantic index nor lexical search found a candidate for this question"
                    + (leg.failed ? " (the semantic index was unavailable)." : "."));
            // An empty memory and a miss look alike from outside; say which it is.
            var confirmedDomains = domainRegistry.confirmedDomains().size();
            if (confirmedDomains == 0) {
                var proposed = domainRegistry.proposedDomainCodes();
                warnings.add("ISC's memory holds no confirmed knowledge yet: no area of work has been recognised"
                        + (proposed.isEmpty() ? "." : " (" + proposed.size() + " proposed, awaiting the Knowledge Office: "
                        + String.join(", ", proposed) + ")."));
            }
        }

        // Step 7: relationship expansion. The graph adds what the other two
        // arms structurally cannot - a rule nobody phrased like the question
        // and no embedding places nearby, reached because something already
        // relevant is connected to it.
        var graph = graphCandidates(semantic, lexical, warnings);

        // Step 8.
        var merged = merge(semantic, lexical, graph);
        if (merged.isEmpty()) {
            return experienceOnly(queryId, intent, query, caller, warnings, leg, null);
        }

        // Steps 9, 10 and 11.
        var survivors = resolveAndGate(merged, intent, caller, warnings);
        // ADR-029: a business question never receives system knowledge. What
        // is withheld here is also withdrawn from the semantic pool, so the
        // answerability measure judges the business objects against business
        // objects and the withheld ones leave no trace in the evidence.
        survivors = withoutSystemKnowledge(survivors, intent, semantic);
        if (survivors.isEmpty()) {
            // Nothing survived the gates. The caller is told there is no
            // answer, never how many records were withheld: a count is itself
            // a disclosure that something exists (section 17).
            return experienceOnly(queryId, intent, query, caller, warnings, leg, null);
        }

        // Step 12.
        var conflicts = new ArrayList<>(detectConflicts(survivors));
        if (!conflicts.isEmpty()) {
            warnings.add("%d pair(s) of confirmed knowledge appear to cover the same ground and "
                    .formatted(conflicts.size())
                    + "differ. Both are governed; neither has been preferred here.");
        }
        // Remembered contradictions (ADR-038): confirmed CONTRADICTS touching a
        // returned object are reported beside it, with the reason the enterprise
        // recorded — memory that noticed, not similarity that guessed. Ranking
        // and answerability are untouched; the reader sees both sides.
        // The REL- of each, for the audit row only (ADR-099): what was surfaced is evidence of what recall did.
        var contradictionRefs = new ArrayList<String>();
        var remembered = rememberedContradictions(survivors, caller, contradictionRefs);
        if (!remembered.isEmpty()) {
            conflicts.addAll(remembered);
            warnings.add("%d recorded contradiction(s) touch what was returned; each names the other side and why. "
                    .formatted(remembered.size())
                    + "Both sides are governed; the contradiction is open until an authority resolves it.");
        }

        // Step 13.
        var scored = rank(survivors, semantic, lexical, graph, intent);

        // Step 14: the minimum relevant context, not everything that matched.
        // Step 14: answerability. Everything above this line asked "what is
        // nearest?"; this asks "does any of it bear on the question?", and they
        // are different questions. The lexical arm is an OR over the query's
        // terms, so a single shared word — "merchant" in a question about cold
        // chain temperatures — is enough to admit the whole domain at a rank
        // that still sorts. Those candidates are confirmed, authoritative and
        // completely unrelated to what was asked, and handing them back is how
        // an agent comes to cite a policy the enterprise never wrote.
        //
        // Under a real model the decision is the corpus-relative semantic
        // floor (owner direction of 2026-10-12, see AnswerabilityMeasure). The
        // background is read only if the measure asks for it, so the hashing
        // and small-pool paths never sample the index; what was read is kept
        // for the audit row.
        var floorRead = new SemanticFloor[1];
        var evidence = answerability.evaluate(embeddingModel.profile(), semantic, scored, intent,
                () -> floorRead[0] = SemanticFloor.read(semanticBackground, SemanticPayload.OBJECT_TYPE_KNOWLEDGE));
        var answerabilityDetail = AnswerabilityMeasure.describe(evidence, floorRead[0]);
        shadow.ifAvailable(p -> p.observe(intent, embeddingModel.profile(), semantic, scored, evidence));
        if (!evidence.answerable()) {
            warnings.add(("No confirmed knowledge bears on this question. %d object(s) were "
                    + "reachable and none supported what was asked well enough to be an answer, "
                    + "so none is returned: the enterprise does not know this. %s")
                    .formatted(scored.size(), evidence.reason()));
            return experienceOnly(queryId, intent, query, caller, warnings, leg, evidence, answerabilityDetail);
        }

        var limit = query.limit() == null || query.limit() <= 0 ? DEFAULT_LIMIT : query.limit();
        // Mining checklist C-12: no result below the floor fills the answer. The floor decided that the best
        // candidate answers; each other one is held to the same floor, so the list is what bears on the question,
        // not the ten nearest. How many of the ten were held back goes to the audit row only.
        var ranked = scored.stream().limit(limit).toList();
        var selected = floorEachResult
                ? scored.stream().filter(c -> answerability.bears(evidence, c, semantic, intent)).limit(limit).toList()
                : ranked;
        var belowFloor = floorEachResult
                ? (int) ranked.stream().filter(c -> !answerability.bears(evidence, c, semantic, intent)).count()
                : 0;
        if (belowFloor > 0) {
            warnings.add("Only the results that bear on the question are returned; nearer-ranked ones that did not "
                    + "clear the relevance floor are left out rather than offered to fill the answer.");
        }
        var support = selected.stream()
                .map(c -> {
                    var value = answerability.supportOf(evidence, c, semantic, intent);
                    return value == null ? null : Math.round(value * 10000.0) / 10000.0;
                })
                .map(v -> v == null ? (Object) "not measured" : (Object) v)
                .toList();

        // recordRead, not recordAllowed: this method is read-only, and an audit
        // row written into a read-only transaction is never flushed.
        //
        // The audited object is the query itself, so the query id goes in the
        // object id column, which is a UUID. It was previously passed as the
        // public id, a VARCHAR(32) that a 36-character UUID does not fit - an
        // insert that could never have succeeded, and never did, because it was
        // never flushed.
        auditService.recordRead(caller, ACTION_RECALL, OBJECT_RECALL,
                UUID.fromString(queryId), null, null,
                Map.ofEntries(Map.entry("queryId", queryId),
                        Map.entry("question", intent.normalizedQuestion()),
                        Map.entry("returned", selected.size()),
                        // C-12: what each returned result scored on the deciding measure, and how many of the
                        // nearest the limit would have taken were held back below the floor.
                        Map.entry("returnedSupport", support),
                        Map.entry("belowFloor", belowFloor),
                        Map.entry("floorEachResult", floorEachResult),
                        // Which objects were relied on (ADR-039): standing counts these.
                        Map.entry("returnedIds", selected.stream().map(c -> c.version().getEntry().getPublicId()).toList()),
                        Map.entry("conflicts", conflicts.size()),
                        // ADR-099, audit only: which recorded contradictions were surfaced, and the areas asked
                        // about, so what recall did can be measured. The response is not touched.
                        Map.entry("contradictionRefs", List.copyOf(contradictionRefs)),
                        Map.entry("domains", List.copyOf(intent.domains())),
                        Map.entry("temporalIntent", intent.temporalIntent().name()),
                        // Which rule decided, and against what floor from where.
                        Map.entry("answerability", answerabilityDetail)));

        // Step 14, continued: experience memory. Section 24 asks Edrak to
        // return "prior Merchant Onboarding experience, reusable pattern,
        // known capabilities, decisions" alongside the knowledge — recalling
        // experience before assembling is the point of the repository, and an
        // agent should not have to make a second call to get it.
        var experiences = similarExperiences(intent, query, caller, warnings);

        // Step 16.
        return new RecallResponse(
                queryId,
                intent,
                RecallResponse.Answerability.ANSWERED,
                evidence,
                selected.stream().map(this::toKnowledge).toList(),
                experiences,
                experienceContext.patternsFor(experiences),
                experienceContext.decisionsFor(experiences, workingMemory(query, caller), caller),
                experienceContext.learningsFor(experiences, workingMemory(query, caller), caller),
                experienceContext.principlesFor(experiences),
                conflicts,
                List.copyOf(warnings),
                selected.stream().map(this::toGrounding).toList());
    }

    /**
     * Experience recall, scoped to the same question and domains.
     *
     * <p>A failure here costs the experience arm and nothing else, exactly as
     * a failing semantic index does: the knowledge answer is already gated,
     * ranked and correct without it.
     */
    private List<ExperienceRecallService.SimilarExperience> similarExperiences(
            RecallIntent intent, RecallQuery query, CallerIdentity caller,
            List<String> warnings) {
        try {
            // The experience arm reaches working memory on the same explicit
            // request as the knowledge legs (ADR-033), and refuses it the same
            // way: silently, for a caller who may not read proposals.
            return experienceRecallService.findSimilar(new SimilarExperienceQuery(
                    intent.normalizedQuestion(), null, List.of(), List.of(), List.of(),
                    intent.domains(), EXPERIENCE_LIMIT, workingMemory(query, caller)), caller);
        } catch (RuntimeException failure) {
            log.warn("Experience recall failed for query {}: {}",
                    query.question(), failure.getMessage());
            warnings.add("Experience memory was unavailable for this answer.");
            return List.of();
        }
    }

    /** Working memory is reached only when asked for by a caller entitled to it. */
    private static boolean workingMemory(RecallQuery query, CallerIdentity caller) {
        return query.includeProposed() && caller.mayReadProposals();
    }

    /**
     * Whether the semantic leg of one recall actually ran. Set by
     * {@link #semanticCandidates} and read where a verdict is written: an
     * empty result reached without the semantic leg is an outage, not a
     * finding about what the enterprise knows (§18 of the A1 runbook).
     */
    private static final class SemanticLeg {
        private boolean failed;
    }

    /** Step 5. A failing index costs discovery, never correctness. */
    private Map<UUID, Double> semanticCandidates(RecallIntent intent, SemanticSearchFilter filter,
                                                 List<String> warnings, SemanticLeg leg) {
        var scores = new LinkedHashMap<UUID, Double>();

        // Measured against a frozen index, every recall paid the full timeout:
        // 10.04s three calls running, against 23ms healthy. The timeout bounds
        // one call; the breaker bounds how many calls pay it. While it is open
        // the semantic leg is skipped outright, so the degradation is instant
        // rather than ten seconds late.
        if (!circuitBreaker.allowRequest()) {
            leg.failed = true;
            warnings.add("The semantic index is unavailable; recall is degraded to lexical "
                    + "search over canonical memory.");
            return scores;
        }

        try {
            for (var candidate : semanticIndex.search(
                    embeddingModel.embedQuery(intent.normalizedQuestion()), filter, CANDIDATE_POOL)) {
                scores.merge(candidate.canonicalObjectId(), candidate.score(), Math::max);
            }
            circuitBreaker.recordSuccess();
            if (scores.isEmpty()) {
                warnings.add("The semantic index returned no candidates; "
                        + "results come from lexical search alone.");
            }
        } catch (SemanticIndexException exception) {
            leg.failed = true;
            circuitBreaker.recordFailure();
            log.warn("Semantic retrieval failed; continuing with lexical search only.", exception);
            warnings.add("The semantic index is unavailable; recall is degraded to lexical "
                    + "search over canonical memory.");
        } catch (com.isc.edrak.semantic.EmbeddingWithheldException withheld) {
            // C-10: the question carries a confidentiality marker and the provider runs outside ISC. Not an outage,
            // so the breaker is not told; the answer comes from lexical search, and the caller is told why.
            leg.failed = true;
            warnings.add("Your question carries a confidentiality marker, so it was not sent to the embedding "
                    + "provider outside ISC; results come from lexical search alone.");
        } catch (EmbeddingException exception) {
            leg.failed = true;
            // Counted too: a provider that cannot embed the question leaves
            // nothing to search with, and asking the index anyway on the next
            // call would pay a timeout for a query that was never built.
            circuitBreaker.recordFailure();
            // The question was never turned into a vector, so there is nothing
            // to search the index with. Same consequence as an unreachable
            // index and the same answer: less discovery, no loss of truth.
            // Distinguished in the warning because the thing to restore is a
            // different one, and an operator told "the index is unavailable"
            // will go and look at a Qdrant that is perfectly healthy
            // (ADR-019).
            log.warn("The embedding model could not embed the question; "
                    + "continuing with lexical search only.", exception);
            warnings.add("The embedding model is unavailable; recall is degraded to lexical "
                    + "search over canonical memory.");
        }
        return scores;
    }

    /**
     * Step 6.
     *
     * <p>The intent's significant terms become an OR expression rather than the
     * raw question. Terms are already restricted to letters and digits by the
     * tokeniser, so the expression is safe to hand to {@code to_tsquery}, which
     * unlike {@code plainto_tsquery} does not force every word to match.
     */
    private Map<UUID, Double> lexicalCandidates(RecallIntent intent, CallerIdentity caller,
                                                List<String> warnings) {
        var scores = new LinkedHashMap<UUID, Double>();
        var orQuery = String.join(" | ", intent.terms());
        if (orQuery.isBlank()) {
            warnings.add("The question carried no searchable terms; "
                    + "results come from semantic similarity alone.");
            return scores;
        }
        var matches = versionRepository.searchLexically(
                orQuery,
                intent.states().stream().map(Enum::name).toArray(String[]::new),
                readableClassifications(caller.clearance()),
                intent.domains().toArray(String[]::new),
                CANDIDATE_POOL);
        for (var match : matches) {
            scores.merge(match.getKnowledgeId(), match.getRank(), Math::max);
        }
        if (matches.isEmpty()) {
            warnings.add("Lexical search matched nothing; results come from semantic "
                    + "similarity alone.");
        }
        return scores;
    }

    /**
     * Step 7: expand one hop from what the retrieval arms already found.
     *
     * <p>Seeded from those results rather than from the question, because a
     * traversal needs somewhere to start and the graph has no text to match.
     * Expansion contributes candidates; it does not admit them — every one goes
     * through the same gates as anything else, so a neighbour the caller may not
     * read is dropped exactly as a search hit would be.
     */
    private Map<UUID, Double> graphCandidates(Map<UUID, Double> semantic,
                                              Map<UUID, Double> lexical,
                                              List<String> warnings) {
        var scores = new LinkedHashMap<UUID, Double>();
        if (ranking.graphRelevance() <= 0.0) {
            return scores;
        }
        var seeds = new ArrayList<>(semantic.keySet());
        lexical.keySet().stream().filter(id -> !semantic.containsKey(id)).forEach(seeds::add);
        if (seeds.isEmpty()) {
            return scores;
        }
        try {
            for (var seed : seeds.subList(0, Math.min(seeds.size(), GRAPH_SEED_LIMIT))) {
                for (var neighbour : cognitiveGraph.neighbours(
                        seed, List.of(), graphProperties.expansionLimit())) {
                    if (neighbour.type() != CanonicalObjectType.KNOWLEDGE) {
                        // A capability or a domain is a real neighbour but not a
                        // claim, and recall returns knowledge.
                        continue;
                    }
                    if (seeds.contains(neighbour.canonicalObjectId())
                            && neighbour.canonicalObjectId().equals(seed)) {
                        continue;
                    }
                    // Neighbours already found by another arm are scored too,
                    // not skipped. A claim that search found and the graph also
                    // connects is better corroborated than one found only by
                    // search, and skipping it would make a candidate's score
                    // depend on which arm happened to reach it first.
                    //
                    // One flat score: an edge either connects or it does not,
                    // and inventing a distance decay over a single hop would be
                    // precision Edrak has not earned.
                    scores.putIfAbsent(neighbour.canonicalObjectId(), 1.0);
                }
            }
        } catch (RuntimeException exception) {
            log.warn("Graph expansion failed; continuing without it.", exception);
            warnings.add("The cognitive graph is unavailable; recall did not expand across "
                    + "relationships.");
        }
        return scores;
    }

    /** Step 8: the union, so a candidate any arm found is considered. */
    private List<UUID> merge(Map<UUID, Double> semantic, Map<UUID, Double> lexical,
                             Map<UUID, Double> graph) {
        var merged = new ArrayList<UUID>(semantic.keySet());
        lexical.keySet().stream().filter(id -> !semantic.containsKey(id)).forEach(merged::add);
        graph.keySet().stream().filter(id -> !merged.contains(id)).forEach(merged::add);
        return merged;
    }

    /**
     * Steps 9, 10 and 11.
     *
     * <p>The canonical row is fetched and re-checked even though both arms
     * already filtered. The semantic payload is a projection and can be stale by
     * the projection lag; the lexical arm reads canonical rows but was written
     * separately. Neither is allowed to be the last word on what a caller may
     * see.
     */
    private List<KnowledgeVersion> resolveAndGate(List<UUID> candidateIds, RecallIntent intent,
                                                  CallerIdentity caller, List<String> warnings) {
        var survivors = new ArrayList<KnowledgeVersion>();
        for (var entryId : candidateIds) {
            // Every version in the requested states, not one per state. An entry
            // has at most one CONFIRMED version but any number of SUPERSEDED
            // ones, so the singular lookup was only ever correct for the default
            // question. Asking for history over an entry revised twice made it
            // return more rows than an Optional can hold.
            for (var version : versionRepository
                    .findByEntryIdAndStateInOrderByVersionDesc(entryId, intent.states())) {
                if (!caller.mayRead(version.getClassification())) {
                    continue;
                }
                if (!version.isEffectiveOn(intent.asOf())) {
                    continue;
                }
                // Step 10: content that does not match its recorded hash is not
                // returned. A silently altered claim is worse than no claim.
                if (!version.hasIntactContent()) {
                    warnings.add("%s version %d failed its integrity check and was withheld."
                            .formatted(version.getEntry().getPublicId(), version.getVersion()));
                    continue;
                }
                survivors.add(version);
            }
        }
        return survivors;
    }

    /**
     * ADR-029, the separation in recall. System knowledge is returned only to
     * a question that names its domain; an unscoped question, or one scoped to
     * business domains, is answered from business knowledge alone. Nothing is
     * said about what was withheld — the count of system objects a question
     * could have reached is not the business agent's to learn.
     */
    private List<KnowledgeVersion> withoutSystemKnowledge(List<KnowledgeVersion> survivors,
                                                          RecallIntent intent,
                                                          Map<UUID, Double> semanticPool) {
        // System knowledge, and cross-domain authority scopes with it: the
        // ruling of 1 October forbids query expansion, so a cross-domain
        // experience is reached by a question that names its scope and never
        // by one that merely might benefit from it.
        var systemDomains = domainRegistry.onlyWhenNamedCodes();
        if (systemDomains.isEmpty()) {
            return survivors;
        }
        var askedForSystem = intent.domains().stream().anyMatch(systemDomains::contains);
        if (askedForSystem) {
            return survivors;
        }
        var kept = new ArrayList<KnowledgeVersion>(survivors.size());
        for (var version : survivors) {
            var isSystem = version.getDomainCodes().stream().anyMatch(systemDomains::contains);
            if (isSystem) {
                semanticPool.remove(version.getEntry().getId());
            } else {
                kept.add(version);
            }
        }
        return kept;
    }

    private List<RecallConflict> rememberedContradictions(List<KnowledgeVersion> survivors, CallerIdentity caller,
                                                          List<String> refs) {
        var out = new ArrayList<RecallConflict>();
        var seen = new java.util.HashSet<String>();
        for (var version : survivors) {
            // The returned side passed the gates; the other side did not have
            // to. A contradiction names it, with the reason, so it is reported
            // only to a caller who may see the edge, as a relationship read is.
            for (var r : relationships.visibleTo(relationships.openContradictionsOf(version.getEntry().getId()), caller)) {
                if (!seen.add(r.getPublicId())) {
                    continue;
                }
                refs.add(r.getPublicId());
                var otherIsTarget = r.getSourceObjectId().equals(version.getEntry().getId());
                var other = otherIsTarget
                        ? relationships.publicIdOf(r.getTargetObjectType(), r.getTargetObjectId())
                        : relationships.publicIdOf(r.getSourceObjectType(), r.getSourceObjectId());
                out.add(new RecallConflict(
                        version.getEntry().getPublicId(), version.getVersion(),
                        other, 0,
                        1.0,
                        "Recorded contradiction " + r.getPublicId()
                                + (r.getRationale() == null ? "" : ": " + r.getRationale())
                                + " — confirmed by " + String.valueOf(r.getValidatedBy()) + "; open until resolved."));
            }
        }
        return out;
    }

    /** Step 12. */
    private List<RecallConflict> detectConflicts(List<KnowledgeVersion> survivors) {
        var conflicts = new ArrayList<RecallConflict>();
        for (var left = 0; left < survivors.size(); left++) {
            for (var right = left + 1; right < survivors.size(); right++) {
                var first = survivors.get(left);
                var second = survivors.get(right);
                if (first.getEntry().getId().equals(second.getEntry().getId())) {
                    // Different versions of one entry are history, not conflict.
                    continue;
                }
                if (java.util.Collections.disjoint(first.getDomainCodes(),
                        second.getDomainCodes())) {
                    continue;
                }
                var similarity = TextSimilarity.jaccard(first.getTitle(), second.getTitle());
                if (similarity >= CONFLICT_THRESHOLD
                        && !first.getContentHash().equals(second.getContentHash())) {
                    conflicts.add(new RecallConflict(
                            first.getEntry().getPublicId(), first.getVersion(),
                            second.getEntry().getPublicId(), second.getVersion(),
                            round(similarity),
                            "Both are confirmed and cover overlapping domains %s, but their "
                                    .formatted(first.getDomainCodes())
                                    + "content differs. An authority should reconcile them."));
                }
            }
        }
        return conflicts;
    }

    /** Step 13, using the factors of section 11.1. */
    private List<ScoredCandidate> rank(List<KnowledgeVersion> survivors,
                                       Map<UUID, Double> semantic,
                                       Map<UUID, Double> lexical,
                                       Map<UUID, Double> graph,
                                       RecallIntent intent) {
        var today = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
        var scored = new ArrayList<ScoredCandidate>(survivors.size());
        for (var version : survivors) {
            var candidate = new ScoredCandidate(version);
            var entryId = version.getEntry().getId();

            candidate.addFactor("semanticRelevance",
                    ranking.semanticRelevance() * semantic.getOrDefault(entryId, 0.0));
            candidate.addFactor("lexicalRelevance",
                    ranking.lexicalRelevance() * lexical.getOrDefault(entryId, 0.0));
            candidate.addFactor("graphRelevance",
                    ranking.graphRelevance() * graph.getOrDefault(entryId, 0.0));
            candidate.addFactor("domainRelevance",
                    ranking.domainRelevance() * domainOverlap(version, intent));
            // Authority is a preference among permitted candidates, never a
            // gate: the gate already ran (section 11.1).
            candidate.addFactor("authorityPreference",
                    ranking.authorityPreference() * (version.getAuthorityLevel() / 100.0));
            candidate.addFactor("recency", ranking.recency() * recency(version, today));
            candidate.addFactor("evidenceQuality",
                    ranking.evidenceQuality() * evidenceQuality(version));

            scored.add(candidate);
        }
        scored.sort(java.util.Comparator.comparingDouble(ScoredCandidate::score).reversed());
        return scored;
    }

    private String nullSafe(String value) {
        return value == null ? "" : value;
    }

    private double domainOverlap(KnowledgeVersion version, RecallIntent intent) {
        if (intent.domains().isEmpty()) {
            return 0.0;
        }
        var matched = version.getDomainCodes().stream()
                .filter(domain -> intent.domains().stream().anyMatch(domain::equalsIgnoreCase))
                .count();
        return (double) matched / intent.domains().size();
    }

    /**
     * Recent effectiveness, decaying over roughly five years. Deliberately a
     * gentle slope: a rule that has stood unchanged for a decade is not less
     * true than one written last month, and section 11.1 qualifies this factor
     * as applying only "where semantically appropriate".
     */
    private double recency(KnowledgeVersion version, LocalDate today) {
        if (version.getEffectiveFrom() == null) {
            return 0.0;
        }
        var days = java.time.temporal.ChronoUnit.DAYS.between(version.getEffectiveFrom(), today);
        if (days < 0) {
            return 1.0;
        }
        return Math.max(0.0, 1.0 - (days / (365.0 * 5)));
    }

    /** Grounded claims rank above ungrounded ones; four spans is full marks. */
    private double evidenceQuality(KnowledgeVersion version) {
        return Math.min(1.0, version.getSourceRefs().size() / 4.0);
    }

    private String[] readableClassifications(Classification clearance) {
        var allowed = clearance == null ? Classification.PUBLIC : clearance;
        return java.util.Arrays.stream(Classification.values())
                .filter(allowed::isAtLeastAsSensitiveAs)
                .map(Enum::name)
                .toArray(String[]::new);
    }

    private RecallResponse.RecalledKnowledge toKnowledge(ScoredCandidate candidate) {
        var version = candidate.version();
        return new RecallResponse.RecalledKnowledge(
                version.getEntry().getId().toString(),
                version.getEntry().getPublicId(),
                version.getVersion(),
                version.getState().name(),
                version.getState() == com.isc.edrak.governance.LifecycleState.CONFIRMED,
                version.getAuthorityLevel(),
                version.getOwnerFunction(),
                version.getEntry().getType().name(),
                version.getTitle(),
                version.getContent(),
                version.getDomainCodes(),
                version.getConceptCodes(),
                version.getClassification().name(),
                version.getEffectiveFrom() == null ? null : version.getEffectiveFrom().toString(),
                version.getEffectiveTo() == null ? null : version.getEffectiveTo().toString(),
                version.getContentHash(),
                version.hasIntactContent(),
                round(candidate.score()),
                candidate.factors());
    }

    private RecallResponse.Grounding toGrounding(ScoredCandidate candidate) {
        var version = candidate.version();
        return new RecallResponse.Grounding(
                version.getEntry().getId().toString(),
                version.getEntry().getPublicId(),
                version.getVersion(),
                version.getSourceRefs().stream()
                        .map(fragment -> fragment.getId().toString())
                        .sorted()
                        .toList());
    }

    private RecallResponse empty(String queryId, RecallIntent intent, List<String> warnings) {
        return empty(queryId, intent, warnings, RecallResponse.Answerability.INSUFFICIENT_KNOWLEDGE);
    }

    private RecallResponse empty(String queryId, RecallIntent intent, List<String> warnings,
                                 RecallResponse.Answerability verdict) {
        return empty(queryId, intent, warnings, verdict, null);
    }

    private RecallResponse empty(String queryId, RecallIntent intent, List<String> warnings,
                                 RecallResponse.Answerability verdict,
                                 AnswerabilityMeasure.Evidence evidence) {
        return new RecallResponse(queryId, intent, verdict, evidence, List.of(),
                List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.copyOf(warnings), List.of());
    }

    /**
     * The verdict for a recall that found no knowledge. "The enterprise does
     * not know this" is only claimable when the enterprise was fully asked;
     * with the semantic leg down, the honest answer is that the question could
     * not be put, which is a different thing an agent must not act on the same
     * way.
     */
    private static RecallResponse.Answerability nothingFound(SemanticLeg leg) {
        return leg.failed
                ? RecallResponse.Answerability.SEMANTIC_PROVIDER_UNAVAILABLE
                : RecallResponse.Answerability.INSUFFICIENT_KNOWLEDGE;
    }

    /**
     * No knowledge matched, but experience memory is a separate question.
     *
     * <p>These two paths used to return {@link #empty} outright, which meant the
     * experience, pattern, decision and learning arms were never reached when
     * the knowledge arms came back with nothing. An experience matching the
     * question at a score of 1.0 was answered with silence.
     *
     * <p>That is the wrong way round for this system in particular. §24 asks
     * recall to return "prior Merchant Onboarding experience, reusable pattern,
     * known capabilities, decisions" alongside the knowledge, and the case where
     * it matters most is the one the early return broke: a domain where
     * experiences have been assembled and documented knowledge has not caught up
     * yet, which is every new domain at the start. The Experience Factory
     * bootstraps in exactly that order.
     *
     * <p>§17 is unaffected. The reason the gated path must not report a count is
     * that a count discloses the existence of records the caller may not read;
     * the experience arm applies its own {@code mayRead} gate to each candidate,
     * so what comes back here is only ever what this caller was entitled to
     * anyway.
     *
     * <p>Returning experience does not make the recall answered. The verdict
     * stays the knowledge verdict — {@code INSUFFICIENT_KNOWLEDGE}, or
     * {@code SEMANTIC_PROVIDER_UNAVAILABLE} when the semantic leg was down —
     * because {@code ANSWERED} is a claim that the enterprise holds an answer,
     * and only knowledge can carry that claim.
     */
    private RecallResponse experienceOnly(String queryId, RecallIntent intent, RecallQuery query,
                                          CallerIdentity caller, List<String> warnings,
                                          SemanticLeg leg, AnswerabilityMeasure.Evidence evidence) {
        return experienceOnly(queryId, intent, query, caller, warnings, leg, evidence, null);
    }

    /**
     * @param answerabilityDetail how the answerability decision was reached, for
     *                            the audit row only; {@code null} when none was made
     */
    private RecallResponse experienceOnly(String queryId, RecallIntent intent, RecallQuery query,
                                          CallerIdentity caller, List<String> warnings,
                                          SemanticLeg leg, AnswerabilityMeasure.Evidence evidence,
                                          Map<String, Object> answerabilityDetail) {
        // A question the enterprise could not answer is still a question that
        // was asked, and the record of what people needed and did not find is
        // the record a knowledge office most needs. Only answered recalls used
        // to be audited, so every "the enterprise does not know this" left no
        // trace. Nothing was returned, so nothing is named: the row says that
        // the question went unanswered, never how many records were withheld.
        var detail = new LinkedHashMap<String, Object>();
        detail.put("queryId", queryId);
        detail.put("question", intent.normalizedQuestion());
        detail.put("returned", 0);
        detail.put("returnedIds", List.of());
        detail.put("unanswered", nothingFound(leg).name());
        detail.put("temporalIntent", intent.temporalIntent().name());
        // ADR-099, audit only: the areas asked about, as an answered recall's row records them.
        detail.put("domains", List.copyOf(intent.domains()));
        if (answerabilityDetail != null) {
            detail.put("answerability", answerabilityDetail);
        }
        auditService.recordRead(caller, ACTION_RECALL, OBJECT_RECALL,
                UUID.fromString(queryId), null, null, detail);
        var experiences = similarExperiences(intent, query, caller, warnings);
        if (experiences.isEmpty()) {
            return empty(queryId, intent, warnings, nothingFound(leg), evidence);
        }
        // Answerability is the verdict on knowledge, and there is none. This
        // used to say ANSWERED whenever an experience came back, so the same
        // response told the caller "the enterprise does not know this" in its
        // warnings and "answered" in its label — and the label is what agents
        // and the KNOWLEDGE_GAP intervention read. An experience is what was
        // tried in nearby work, not what the enterprise holds to be so; it is
        // returned, and named for what it is.
        var verdict = nothingFound(leg);
        warnings.add(("No knowledge answers this question. The %d experience(s) returned are "
                + "what ISC has tried in nearby work, not what it knows, so answerability is %s.")
                .formatted(experiences.size(), verdict.name()));
        return new RecallResponse(
                queryId,
                intent,
                verdict,
                evidence,
                List.of(),
                experiences,
                experienceContext.patternsFor(experiences),
                experienceContext.decisionsFor(experiences, workingMemory(query, caller), caller),
                experienceContext.learningsFor(experiences, workingMemory(query, caller), caller),
                experienceContext.principlesFor(experiences),
                List.of(),
                List.copyOf(warnings),
                List.of());
    }

    private double round(double value) {
        return Math.round(value * 10_000.0) / 10_000.0;
    }

    /** Exposed for the state list so callers can see what default recall means. */
    public static List<LifecycleState> defaultStates() {
        return List.of(LifecycleState.CONFIRMED);
    }
}
