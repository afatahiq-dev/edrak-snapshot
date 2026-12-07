package com.isc.edrak.experience;

import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Similar-experience recall (specification section 12, MCP
 * {@code edrak.find_similar_experiences}).
 *
 * <p>This is the question the Experience Repository exists to answer, and the
 * one section 24 puts at the centre of the acceptance scenario: before anyone
 * designs merchant onboarding again, what has this enterprise already done that
 * is shaped like it?
 *
 * <p>The order is the order of section 11, and not negotiable: gates first,
 * ranking second. Only currently effective experiences the caller is cleared
 * to read are ever scored — confirmed ones by default, and the latest proposal
 * of each experience as well when the caller asked for working memory and may
 * read it (ADR-033). No similarity weight can surface an experience a caller
 * may not see, because such experiences never reach the scoring stage.
 */
@Service
public class ExperienceRecallService {

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(ExperienceRecallService.class);

    static final String ACTION_RECALL = "EXPERIENCE_RECALLED";

    // The bar a candidate must clear is no longer a constant here. It was a
    // fixed 0.10 on the blended score, calibrated under the hashing
    // placeholder, and under a real model every experience cleared it for
    // every question. ExperienceRecallFloor holds the old blend floor and the
    // noise floor a real model's cosine is held to (ADR-063).

    /** How many experiences the index is asked for; the plane is small and the gates prune after. */
    private static final int SEMANTIC_POOL = 50;

    /** Which code path produced the result, so two retrievals are never confused in the record. */
    private static final String RETRIEVAL_PATH = "experience.findSimilar/lexical+semantic";

    private final ExperienceRepository experienceRepository;
    private final ExperienceVersionRepository versionRepository;
    private final AuditService auditService;
    private final Clock clock;
    private final com.isc.edrak.semantic.EmbeddingModel embeddingModel;
    private final com.isc.edrak.semantic.SemanticIndex semanticIndex;
    private final com.isc.edrak.semantic.SemanticCircuitBreaker circuitBreaker;
    private final ExperienceReferenceSuggester referenceSuggester;
    private final com.isc.edrak.semantic.SemanticBackground background;
    private final com.isc.edrak.semantic.NoiseCalibration noiseCalibration;

    public ExperienceRecallService(ExperienceRepository experienceRepository,
                                   ExperienceVersionRepository versionRepository,
                                   AuditService auditService,
                                   Clock clock,
                                   com.isc.edrak.semantic.EmbeddingModel embeddingModel,
                                   com.isc.edrak.semantic.SemanticIndex semanticIndex,
                                   com.isc.edrak.semantic.SemanticCircuitBreaker circuitBreaker,
                                   ExperienceReferenceSuggester referenceSuggester,
                                   com.isc.edrak.semantic.SemanticBackground background,
                                   com.isc.edrak.semantic.NoiseCalibration noiseCalibration) {
        this.experienceRepository = experienceRepository;
        this.versionRepository = versionRepository;
        this.auditService = auditService;
        this.clock = clock;
        this.embeddingModel = embeddingModel;
        this.semanticIndex = semanticIndex;
        this.circuitBreaker = circuitBreaker;
        this.referenceSuggester = referenceSuggester;
        this.background = background;
        this.noiseCalibration = noiseCalibration;
    }

    /**
     * The rule this recall's candidates are held to (see
     * {@link ExperienceRecallFloor}). The hashing placeholder keeps the fixed
     * blend floor it was calibrated on; a real model is held to the noise floor
     * of its own profile, measured on known-unrelated texts (ADR-063). The
     * corpus median is read for the record only. A calibration that cannot be
     * taken is no bar, never a constant.
     */
    private ExperienceRecallFloor floorFor(Neighbours neighbours, String question) {
        if (embeddingModel.profile().provider() == com.isc.edrak.semantic.EmbeddingProvider.HASHING) {
            return ExperienceRecallFloor.fixed();
        }
        if (neighbours.scores().isEmpty()) {
            return ExperienceRecallFloor.noSemanticEvidence();
        }
        var corpus = com.isc.edrak.semantic.SemanticFloor.read(
                background, com.isc.edrak.semantic.SemanticPayload.OBJECT_TYPE_EXPERIENCE);
        com.isc.edrak.semantic.NoiseCalibration.Calibration calibration;
        try {
            calibration = noiseCalibration.current();
        } catch (RuntimeException failure) {
            log.warn("The noise calibration could not be read; the cosine is set aside: {}", failure.getMessage());
            calibration = null;
        }
        return ExperienceRecallFloor.calibrated(calibration, question, corpus);
    }

    /** The index's cosines for the question, keyed by version. */
    private record Neighbours(java.util.Map<String, Double> scores) {
    }

    /**
     * The index's view of the question over the experience plane (A3 ruling,
     * 2026-09-12): which confirmed experiences its meaning is near, and how
     * near. Candidate discovery only — every gate below still applies to what
     * comes back, and an experience the index ranks first is still refused if
     * the caller may not read it.
     *
     * <p>A failing index or provider costs this factor, never the arm: the
     * lexical factors still score, as recall's knowledge leg degrades to
     * lexical search. The breaker shared with recall bounds how often a frozen
     * store is asked.
     */
    private Neighbours semanticNeighbours(String question, List<String> domains,
                                          List<LifecycleState> states,
                                          CallerIdentity caller, LocalDate today) {
        var scores = new java.util.HashMap<String, Double>();
        if (question == null || question.isBlank() || !circuitBreaker.allowRequest()) {
            return new Neighbours(scores);
        }
        try {
            // Lifecycle is a filter inside the index (ADR-033): default recall
            // asks for the institutional plane only, and working memory is
            // searched solely when the caller asked for it and may read it.
            var filter = new com.isc.edrak.semantic.SemanticSearchFilter(
                    states, caller.clearance(), domains, today)
                    .forExperiences();
            for (var candidate : semanticIndex.search(
                    embeddingModel.embedQuery(question), filter, SEMANTIC_POOL)) {
                scores.merge(neighbourKey(candidate.canonicalObjectId(), candidate.version()),
                        candidate.score(), Math::max);
            }
            circuitBreaker.recordSuccess();
        } catch (com.isc.edrak.semantic.EmbeddingWithheldException withheld) {
            // C-10: words above the ceiling are not sent to an outside embedder; lexical factors alone, no outage.
            log.debug("Semantic experience discovery skipped: {}", withheld.getMessage());
        } catch (com.isc.edrak.semantic.SemanticIndexException
                 | com.isc.edrak.semantic.EmbeddingException failure) {
            circuitBreaker.recordFailure();
            log.warn("Semantic experience discovery unavailable; scoring on lexical factors only: {}",
                    failure.getMessage());
        }
        return new Neighbours(scores);
    }

    /**
     * One experience can hold two points — its confirmed version and a later
     * proposal — and each is scored on its own text, so the neighbour map is
     * keyed by version rather than by experience.
     */
    private static String neighbourKey(java.util.UUID experienceId, long version) {
        return experienceId + "@" + version;
    }

    /**
     * Experiences shaped like the one being described, best first.
     *
     * <p>A reference experience, when given, contributes its capabilities,
     * personas and principles to the comparison and is then excluded from the
     * results: an experience is not a precedent for itself.
     */
    @Transactional(readOnly = true)
    public List<SimilarExperience> findSimilar(SimilarExperienceQuery query,
                                               CallerIdentity caller) {
        var today = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);

        var reference = query.referenceCode() == null
                ? null
                : confirmedVersionOf(query.referenceCode());

        var capabilities = new ArrayList<>(query.capabilityRefs());
        var personas = new ArrayList<>(query.personaCodes());
        var principles = new ArrayList<>(query.principleCodes());
        var question = query.question();
        if (reference != null) {
            capabilities.addAll(reference.getCapabilityRefs());
            personas.addAll(reference.getPersonaCodes());
            principles.addAll(reference.getPrincipleCodes());
            if (question == null || question.isBlank()) {
                question = reference.getIntent();
            }
        }

        var domains = query.domainCodes();
        // Working memory is reached only on request, and only by a caller who
        // may take part in proposals. A caller who asked and may not is served
        // the institutional plane exactly as if it had not asked: the refusal
        // must not disclose whether any proposal exists (ADR-033).
        var workingMemory = query.includeProposed() && caller.mayReadProposals();
        var states = workingMemory
                ? List.of(LifecycleState.CONFIRMED, LifecycleState.PROPOSED)
                : List.of(LifecycleState.CONFIRMED);
        var candidates = new ArrayList<>(versionRepository.confirmedInDomains(
                domains.toArray(String[]::new), domains.isEmpty()));
        if (workingMemory) {
            candidates.addAll(latestProposals(domains));
        }
        var neighbours = semanticNeighbours(question, domains, states, caller, today);
        var floor = floorFor(neighbours, question);

        var results = new ArrayList<SimilarExperience>();
        var nearest = new ArrayList<Map<String, Object>>();
        for (var candidate : candidates) {
            // Hard gates, before anything is scored (section 11, step 11).
            if (!caller.mayRead(candidate.getClassification())) {
                continue;
            }
            if (!candidate.isEffectiveOn(today)) {
                continue;
            }
            if (reference != null && candidate.getId().equals(reference.getId())) {
                continue;
            }

            var factors = ExperienceSimilarity.factors(
                    candidate, question,
                    neighbours.scores().get(neighbourKey(candidate.getExperience().getId(), candidate.getVersion())),
                    capabilities, personas, principles);
            // Each candidate is held to the noise floor of its own script
            // against the question's (ADR-063).
            var script = com.isc.edrak.semantic.TextScript.of(
                    com.isc.edrak.semantic.ExperienceSemanticDocument.of(candidate));
            var admitted = floor.admits(factors, script);
            var cosine = factors.get(ExperienceRecallFloor.SEMANTIC);
            if (cosine != null) {
                var seen = new java.util.LinkedHashMap<String, Object>();
                seen.put("id", candidate.getExperience().getPublicId());
                seen.put("semantic", Math.round(cosine * 10000.0) / 10000.0);
                seen.put("script", script.name());
                var bar = floor.semanticFloorFor(script);
                if (!Double.isNaN(bar)) {
                    seen.put("floor", Math.round(bar * 10000.0) / 10000.0);
                }
                seen.put("admitted", admitted);
                nearest.add(seen);
            }
            if (!admitted) {
                continue;
            }
            var score = ExperienceSimilarity.score(factors);
            results.add(SimilarExperience.of(candidate, score, factors));
        }

        results.sort((left, right) -> Double.compare(right.score(), left.score()));
        var limited = results.size() > query.limit()
                ? new ArrayList<>(results.subList(0, query.limit()))
                : results;

        // Section 25 requires reads to be audited, and this one especially:
        // it reveals what the enterprise has built, which is competitive
        // knowledge in its own right.
        //
        // Since the ruling of 2026-10-01 the record also says WHICH experiences
        // came back, at what rank and what score, and under which perception.
        // It used to keep only the two counts, so a recall that returned eight
        // experiences left no trace of which eight unless one of them happened
        // to raise an intervention — and the Gainz incident had to be
        // reconstructed from the interventions it produced. A retrieval whose
        // output cannot be reconstructed is not evidence. This is the shape
        // Architecture asked for.
        var profile = embeddingModel.profile();
        auditService.recordRead(caller, ACTION_RECALL, AuditService.OBJECT_EXPERIENCE_VERSION,
                null, null, null,
                Map.ofEntries(
                        Map.entry("question", question == null ? "" : question),
                        Map.entry("queryRef", queryRef(question)),
                        Map.entry("domains", domains),
                        Map.entry("reference", query.referenceCode() == null ? "" : query.referenceCode()),
                        Map.entry("candidateCount", candidates.size()),
                        // Kept under its old name as well: dashboards, alerts and
                        // the measurement notes all read these two.
                        Map.entry("candidatesConsidered", candidates.size()),
                        Map.entry("returned", limited.size()),
                        Map.entry("returnedIds", limited.stream().map(SimilarExperience::canonicalPublicId).toList()),
                        Map.entry("ranked", ranked(limited)),
                        Map.entry("semanticProfileId", profile.semanticProfileId()),
                        Map.entry("projectionCompatibilityId", profile.projectionCompatibilityId()),
                        Map.entry("semanticLeg", neighbours.scores().isEmpty() ? "ABSENT" : "PRESENT"),
                        // What rule the candidates were held to — the noise floor
                        // per pair of scripts (ADR-063), nothing measured, or the
                        // hashing placeholder's fixed floor — so a recall can be
                        // reconstructed. Audit only: a caller is
                        // never told the floor or what it withheld (section 17).
                        Map.entry("floor", floor.describe()),
                        // The five candidates nearest the question by cosine,
                        // admitted or not, with the floor each was held to: what
                        // the floor refused is as much evidence as what it let
                        // through. Audit only.
                        Map.entry("nearest", nearest.stream()
                                .sorted((a, b) -> Double.compare((Double) b.get("semantic"), (Double) a.get("semantic")))
                                .limit(5).toList()),
                        Map.entry("filtersApplied", filtersApplied(states, domains, caller)),
                        Map.entry("retrievalPath", RETRIEVAL_PATH),
                        Map.entry("workingMemory", workingMemory)));
        return limited;
    }

    /**
     * The working-memory candidate set: the latest proposed version of each
     * experience touching the domains. Exactly what the projector placed in
     * the index, so a point the index nominates always has a candidate to
     * score, and a version the index no longer holds never scores as a
     * neighbour.
     */
    private List<ExperienceVersion> latestProposals(List<String> domains) {
        var latest = new java.util.LinkedHashMap<java.util.UUID, ExperienceVersion>();
        for (var version : versionRepository.proposedInDomains(
                domains.toArray(String[]::new), domains.isEmpty())) {
            latest.merge(version.getExperience().getId(), version,
                    (earlier, later) -> later.getVersion() > earlier.getVersion() ? later : earlier);
        }
        return new ArrayList<>(latest.values());
    }

    /**
     * One confirmed experience, gated for the caller (MCP
     * {@code edrak.get_experience}).
     *
     * <p>Returns the same shape similarity search returns, with a score of 1:
     * a caller that asked for this experience by name is not being told how
     * similar it is to itself, and giving it a different shape would make two
     * response types for one object.
     */
    @Transactional(readOnly = true)
    public SimilarExperience confirmed(String reference, CallerIdentity caller) {
        return visible(reference, false, caller);
    }

    /**
     * One experience the caller is entitled to see, confirmed by preference.
     *
     * <p>A confirmed version wins whenever there is one. Only when there is
     * none, and only for a caller who asked and may take part in proposals,
     * does this fall back to the latest proposal — so ordinary recall is
     * unchanged and continuity becomes possible.
     *
     * <p><strong>Every refusal here is the same refusal.</strong> This used to
     * say "no confirmed version" when an experience existed but was unconfirmed,
     * and "No experience X" when nothing existed at all, which handed any caller
     * an oracle: probe identifiers, read the wording, and learn which ones are
     * real without being allowed to read any of them. A caller not entitled to
     * see an object now cannot tell it apart from one that was never created.
     */
    @Transactional(readOnly = true)
    public SimilarExperience visible(String reference, boolean includeProposed,
                                     CallerIdentity caller) {
        var version = visibleVersionOf(reference, includeProposed, caller);
        if (!caller.mayRead(version.getClassification())) {
            auditService.recordDenied(caller, ACTION_RECALL,
                    AuditService.OBJECT_EXPERIENCE_VERSION, version.getExperience().getId(),
                    version.getExperience().getPublicId(), version.getVersion(),
                    Map.of("classification", version.getClassification().name()));
            throw new NotAuthorizedException("Caller is not cleared to read this experience.");
        }
        auditService.recordRead(caller, ACTION_RECALL, AuditService.OBJECT_EXPERIENCE_VERSION,
                version.getExperience().getId(), version.getExperience().getPublicId(),
                version.getVersion(), Map.of("code", version.getExperience().getCode()));
        return SimilarExperience.of(version, 1.0, Map.of());
    }

    /**
     * Every confirmed experience this caller may read.
     *
     * <p>A browse of the repository, not recall: no question, no ranking, and a
     * similarity of 1.0 on each because nothing was compared. It exists so an
     * operator can see what the enterprise has designed, which during an
     * ingestion pilot is mostly a way of seeing what ingestion did
     * <em>not</em> produce — documents yield knowledge proposals, and an
     * experience is designed by a person. The two lists sitting side by side is
     * the clearest way to make that visible.
     */
    @Transactional(readOnly = true)
    public List<SimilarExperience> confirmedExperiences(CallerIdentity caller) {
        return versionRepository.findByState(LifecycleState.CONFIRMED).stream()
                .filter(version -> caller.mayRead(version.getClassification()))
                .map(version -> SimilarExperience.of(version, 1.0, Map.of()))
                .toList();
    }

    /**
     * Every experience this caller may see, proposed ones included on request.
     *
     * <p>The same browse, widened to working memory (ADR-033): a caller who may
     * read proposals — whoever may propose or confirm — asks for
     * {@code includeProposed} and sees each proposed version beside the
     * confirmed ones, each row saying which it is. A caller holding only the
     * read scope gets the confirmed list whatever they ask for, without being
     * told that anything was left out. Clearance applies on top.
     */
    @Transactional(readOnly = true)
    public List<SimilarExperience> visibleExperiences(boolean includeProposed, CallerIdentity caller) {
        var visible = new java.util.ArrayList<>(confirmedExperiences(caller));
        if (includeProposed && caller.mayReadProposals()) {
            // One row per experience: the latest open proposal, not every draft.
            var latest = new java.util.LinkedHashMap<String, ExperienceVersion>();
            for (var version : versionRepository.findByState(LifecycleState.PROPOSED)) {
                if (!caller.mayRead(version.getClassification())) continue;
                latest.merge(version.getExperience().getPublicId(), version, (a, b) -> a.getVersion() >= b.getVersion() ? a : b);
            }
            latest.values().stream().map(version -> SimilarExperience.of(version, 1.0, Map.of())).forEach(visible::add);
        }
        visible.sort(java.util.Comparator.comparing(SimilarExperience::canonicalPublicId)
                .thenComparing(SimilarExperience::version));
        return List.copyOf(visible);
    }

    /**
     * The row id of one version, for callers that need to look up records filed
     * against the version rather than against the experience.
     *
     * <p>Governance decisions are recorded against a version because that is
     * what a decision about an experience is actually about: the aggregate has
     * no state to approve.
     */
    @Transactional(readOnly = true)
    public java.util.UUID versionIdOf(String reference, long version) {
        var experience = experienceRepository.findByCode(reference)
                .or(() -> experienceRepository.findByPublicId(reference))
                .orElseThrow(() -> new ExperienceNotFoundException(reference));
        return versionRepository.findByExperienceIdAndVersion(experience.getId(), version)
                .map(ExperienceVersion::getId)
                .orElseThrow(() -> new ExperienceNotFoundException(reference, version));
    }

    private ExperienceVersion confirmedVersionOf(String reference) {
        return visibleVersionOf(reference, false, null);
    }

    private ExperienceVersion visibleVersionOf(String reference, boolean includeProposed,
                                               CallerIdentity caller) {
        var experience = experienceRepository.findByCode(reference)
                .or(() -> experienceRepository.findByPublicId(reference))
                // Nothing answers to that identifier. This is the one site where
                // naming a near miss is safe, because there is no object here to
                // be opaque about — and the suggester is gated so that what it
                // names is only ever something this caller could have read.
                .orElseThrow(() -> ExperienceNotFoundException.forRecall(reference,
                        referenceSuggester.suggestionsFor(reference, caller), includeProposed));

        var confirmed = versionRepository.findByExperienceIdAndState(
                experience.getId(), com.isc.edrak.governance.LifecycleState.CONFIRMED);
        if (confirmed.isPresent()) {
            return confirmed.get();
        }

        if (includeProposed && caller != null && caller.mayReadProposals()) {
            var proposed = versionRepository
                    .findByExperienceIdOrderByVersionAsc(experience.getId()).stream()
                    .filter(candidate -> candidate.getState()
                            == com.isc.edrak.governance.LifecycleState.PROPOSED)
                    .reduce((earlier, later) -> later);
            if (proposed.isPresent()) {
                return proposed.get();
            }
        }

        // Deliberately identical to the message above. See the note on visible().
        //
        // No suggestion here, ever. This site is reached because the experience
        // *does* exist and the caller may not read it; a near-miss list would
        // be computed from a set that contains the answer, and the difference
        // between the two messages would be the oracle itself. The permitted
        // list of one — includeProposed — is the caller's own input and reads
        // the same whether or not anything is there.
        throw ExperienceNotFoundException.forRecall(
                reference, ExperienceReferenceSuggester.Suggestions.none(), includeProposed);
    }

    /**
     * One similar experience, with the breakdown that produced its score.
     *
     * <p>The factors are returned rather than kept private because section 11.1
     * requires ranking to be explainable: an agent told "this is the closest
     * precedent" should be able to see whether that is because it composes the
     * same capabilities or merely because it is worded alike.
     */
    public record SimilarExperience(
            String canonicalObjectId,
            String canonicalPublicId,
            String code,
            long version,
            String name,
            String intent,
            String desiredHumanOutcome,
            String desiredBusinessOutcome,
            List<String> personaCodes,
            List<String> capabilityRefs,
            List<String> principleCodes,
            List<String> patternCodes,
            List<String> domainCodes,
            Integer interactionBudget,
            String trigger,
            List<String> preconditions,
            List<String> knowledgeRefs,
            String state,
            boolean institutionalAuthority,
            int authorityLevel,
            String classification,
            String contentHash,
            boolean contentIntact,
            double score,
            Map<String, Double> factors,
            String origin,
            String originRef,
            Double confidence) {

        static SimilarExperience of(ExperienceVersion version, double score,
                                    Map<String, Double> factors) {
            return new SimilarExperience(
                    version.getExperience().getId().toString(),
                    version.getExperience().getPublicId(),
                    version.getExperience().getCode(),
                    version.getVersion(),
                    version.getName(),
                    version.getIntent(),
                    version.getDesiredHumanOutcome(),
                    version.getDesiredBusinessOutcome(),
                    version.getPersonaCodes(),
                    version.getCapabilityRefs(),
                    version.getPrincipleCodes(),
                    version.getPatternCodes(),
                    version.getDomainCodes(),
                    version.getInteractionBudget(),
                    // Accepted on write and, until the activation decision of
                    // 2026-09-12, dropped on read: the trigger, the
                    // preconditions and the knowledge an experience rests on
                    // are part of its business meaning — ADR-032 embeds the
                    // first two — and a reader was being handed a design
                    // with its grounds removed.
                    version.getTrigger(),
                    version.getPreconditions(),
                    version.getKnowledgeRefs(),
                    version.getState().name(),
                    version.getState() == com.isc.edrak.governance.LifecycleState.CONFIRMED,
                    version.getAuthorityLevel(),
                    version.getClassification().name(),
                    version.getContentHash(),
                    // Section 11, step 10: a record whose content no longer
                    // matches its hash is returned, and flagged. Hiding it
                    // would remove the evidence that something is wrong.
                    version.hasIntactContent(),
                    score,
                    factors,
                    // Null for a person's version. An external agent's
                    // suggestion carries its origin, its ENR- request and its
                    // fixed confidence wherever it is read, adopted or not.
                    version.getOrigin() == null ? null : version.getOrigin().name(),
                    version.getOriginRef(),
                    version.getConfidence() == null ? null : version.getConfidence().doubleValue());
        }
    }

    /**
     * One row per returned experience: what it was, where it came, what it
     * scored and on which factors. The factor breakdown travels with it
     * because the score alone cannot be argued with — the Gainz diagnosis
     * turned on a cosine of 0.56 sitting beside a lexical overlap of 0.02,
     * and a record holding only the blend would have hidden both.
     */
    private static List<Map<String, Object>> ranked(List<SimilarExperience> results) {
        var rows = new ArrayList<Map<String, Object>>(results.size());
        for (var i = 0; i < results.size(); i++) {
            var hit = results.get(i);
            rows.add(Map.of(
                    "rank", i + 1,
                    "publicId", hit.canonicalPublicId(),
                    "version", hit.version(),
                    "state", hit.state(),
                    "similarity", hit.score(),
                    "factors", hit.factors() == null ? Map.of() : hit.factors()));
        }
        return rows;
    }

    /**
     * A stable handle for the question, so two recalls of the same words can be
     * matched in the record without the audit log becoming a place to read
     * everything anyone ever asked. The question itself is kept beside it, as
     * it always has been; this is for grouping, not for secrecy.
     */
    private static String queryRef(String question) {
        if (question == null || question.isBlank()) {
            return "";
        }
        return "q:" + Integer.toHexString(question.strip().hashCode());
    }

    /** The hard gates that ran, named — the ones that decided what could be scored at all. */
    private static Map<String, Object> filtersApplied(List<LifecycleState> states, List<String> domains,
                                                      CallerIdentity caller) {
        return Map.of(
                "states", states.stream().map(Enum::name).toList(),
                "domains", domains,
                "clearance", caller.clearance() == null ? "" : caller.clearance().name(),
                "objectType", "EXPERIENCE");
    }
}
