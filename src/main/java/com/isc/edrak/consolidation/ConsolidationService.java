package com.isc.edrak.consolidation;

import com.isc.edrak.episode.Episode;
import com.isc.edrak.episode.EpisodeRepository;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.graph.RelationshipService;
import com.isc.edrak.graph.RelationshipType;
import com.isc.edrak.knowledge.KnowledgeLifecycleService;
import com.isc.edrak.knowledge.KnowledgeType;
import com.isc.edrak.knowledge.KnowledgeVersion;
import com.isc.edrak.knowledge.ProposeKnowledgeCommand;
import com.isc.edrak.learning.LearningService;
import com.isc.edrak.learning.LearningVersion;
import com.isc.edrak.learning.LearningVersionRepository;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Consolidation (ADR-040): the deliberate pass from what happened, to what
 * was learned, to what the enterprise knows.
 *
 * <p>A person consolidates in sleep; an institution consolidates in review.
 * Neither happens by itself here. This service reads the record and says
 * what is ready — a confirmed learning that rests on enough runs, has held
 * long enough and is not contested — what is noise (the same lesson filed
 * four times), what was never learned from (runs with no learning), and
 * what has waited too long for a decision. Every criterion is shown with its
 * number. Promotion writes a <em>proposal</em> for knowledge, citing the
 * learning that supports it; a validator makes it true. Nothing is promoted,
 * merged or archived without a person.
 */
@Service
public class ConsolidationService {

    static final int MIN_EPISODES = 2;
    static final int MIN_DAYS_HELD = 30;
    static final int STALE_PROPOSAL_DAYS = 60;

    private final LearningVersionRepository learningVersions;
    private final LearningService learnings;
    private final EpisodeRepository episodes;
    private final KnowledgeLifecycleService knowledge;
    private final RelationshipService relationships;
    private final Clock clock;

    public ConsolidationService(LearningVersionRepository learningVersions, LearningService learnings,
                                EpisodeRepository episodes, KnowledgeLifecycleService knowledge,
                                RelationshipService relationships, Clock clock) {
        this.learningVersions = learningVersions;
        this.learnings = learnings;
        this.episodes = episodes;
        this.knowledge = knowledge;
        this.relationships = relationships;
        this.clock = clock;
    }

    /** One criterion, with its measured value, so a reviewer can see why. */
    public record Criterion(String name, boolean met, String measured) {
    }

    public record Candidate(String publicId, long version, String state, String statement,
                            List<String> domains, int episodes, int environments, long daysHeld,
                            boolean ready, List<Criterion> criteria) {
    }

    public record DuplicateGroup(String statement, List<String> publicIds) {
    }

    public record UnlearnedRun(String publicId, String status, String environment, String experiencePublicId) {
    }

    public record Stale(String publicId, String kind, long daysWaiting, String title) {
    }

    public record Report(List<Candidate> learnings, List<DuplicateGroup> duplicates,
                         List<UnlearnedRun> runsWithoutLearning, List<Stale> stale,
                         String criteria) {
    }

    @Transactional(readOnly = true)
    public Report review() {
        return review(v -> true, e -> true);
    }

    /**
     * The review as this caller may see it.
     *
     * <p>Every line of the report names a learning or a run: its id, and for a
     * learning its statement. A caller cleared for INTERNAL was shown the
     * statements of RESTRICTED learnings here until 10 October 2026, because
     * the review read the whole shelf for whoever asked. Now a learning or a
     * run the caller may not read takes no part, not even in a duplicate
     * group or as the evidence that makes a run "learned from": a run shown
     * as unlearned to this caller is unlearned by everything this caller can
     * see, and hiding it instead would say that something unseen rests on it.
     */
    @Transactional(readOnly = true)
    public Report review(CallerIdentity caller) {
        return review(v -> caller.mayRead(v.getClassification()), e -> caller.mayRead(e.getClassification()));
    }

    private Report review(java.util.function.Predicate<LearningVersion> learningVisible,
                          java.util.function.Predicate<Episode> episodeVisible) {
        var now = clock.instant();
        var candidates = new ArrayList<Candidate>();
        var byStatement = new LinkedHashMap<String, List<String>>();
        var learnedFrom = new java.util.HashSet<java.util.UUID>();

        for (var state : List.of(LifecycleState.CONFIRMED, LifecycleState.PROPOSED)) {
            for (var v : learningVersions.findByState(state)) {
                if (!learningVisible.test(v)) {
                    continue;
                }
                var key = normalise(v.getStatement());
                byStatement.computeIfAbsent(key, k -> new ArrayList<>()).add(v.getLearning().getPublicId());
                v.getEvidence().forEach(e -> learnedFrom.add(e.getId()));
                candidates.add(assess(v, now));
            }
        }
        candidates.sort((a, b) -> Boolean.compare(b.ready(), a.ready()));

        var duplicates = byStatement.entrySet().stream()
                .filter(e -> e.getValue().size() > 1)
                .map(e -> new DuplicateGroup(e.getKey(), List.copyOf(e.getValue())))
                .toList();

        var unlearned = new ArrayList<UnlearnedRun>();
        for (var episode : episodes.findAll()) {
            if (episodeVisible.test(episode) && !learnedFrom.contains(episode.getId())) {
                unlearned.add(new UnlearnedRun(episode.getPublicId(), episode.getStatus().name(),
                        episode.getEnvironment(), String.valueOf(episode.getExperienceId())));
            }
        }

        var stale = new ArrayList<Stale>();
        for (var v : learningVersions.findByState(LifecycleState.PROPOSED)) {
            if (!learningVisible.test(v)) {
                continue;
            }
            var waiting = ChronoUnit.DAYS.between(v.getCreatedAt(), now);
            if (waiting >= STALE_PROPOSAL_DAYS) {
                stale.add(new Stale(v.getLearning().getPublicId(), "LEARNING", waiting, v.getStatement()));
            }
        }

        return new Report(List.copyOf(candidates), duplicates, List.copyOf(unlearned), List.copyOf(stale),
                "A learning is ready to become knowledge when it is CONFIRMED, rests on at least " + MIN_EPISODES
                        + " episodes, has held at least " + MIN_DAYS_HELD + " days, and is party to no open contradiction. "
                        + "A proposal is stale after " + STALE_PROPOSAL_DAYS + " days without a decision.");
    }

    private Candidate assess(LearningVersion v, java.time.Instant now) {
        var episodeIds = v.getEvidence();
        var environments = episodeIds.stream().map(Episode::getEnvironment).distinct().count();
        var held = v.getValidatedAt() == null ? 0 : ChronoUnit.DAYS.between(v.getValidatedAt(), now);
        var contradictions = relationships.openContradictionsOf(v.getLearning().getId()).size();
        var criteria = List.of(
                new Criterion("confirmed", v.getState() == LifecycleState.CONFIRMED, v.getState().name()),
                new Criterion("episodes ≥ " + MIN_EPISODES, episodeIds.size() >= MIN_EPISODES,
                        episodeIds.size() + " episode(s) in " + environments + " environment(s)"),
                new Criterion("held ≥ " + MIN_DAYS_HELD + " days", held >= MIN_DAYS_HELD, held + " day(s)"),
                new Criterion("no open contradiction", contradictions == 0, contradictions + " open"));
        var ready = criteria.stream().allMatch(Criterion::met);
        return new Candidate(v.getLearning().getPublicId(), v.getVersion(), v.getState().name(), v.getStatement(),
                v.getDomainCodes(), episodeIds.size(), (int) environments, held, ready, criteria);
    }

    /**
     * Promotes a learning to knowledge: a PROPOSED knowledge version carrying
     * the learning's statement as the claim and its observation and
     * recommendation as the content, in the learning's domains, plus a
     * proposed SUPPORTS relationship from the learning so the rule traces to
     * the runs. The validator decides both. Refused unless the learning is
     * ready, because consolidation is a judgement the record must back.
     */
    @Transactional
    public KnowledgeVersion promote(String learningPublicId, CallerIdentity caller) {
        var learning = learnings.require(learningPublicId);
        var current = learningVersions.findByLearningIdAndState(learning.getId(), LifecycleState.CONFIRMED)
                .orElseThrow(() -> new IllegalStateException(learningPublicId + " has no confirmed version; only a confirmed learning consolidates."));
        var candidate = assess(current, clock.instant());
        if (!candidate.ready()) {
            throw new IllegalStateException(learningPublicId + " is not ready: "
                    + candidate.criteria().stream().filter(c -> !c.met()).map(c -> c.name() + " (" + c.measured() + ")").toList());
        }
        var content = current.getStatement()
                + (current.getObservation() == null ? "" : "\n\nObserved: " + current.getObservation())
                + (current.getRecommendation() == null ? "" : "\n\nRecommended: " + current.getRecommendation())
                + "\n\nConsolidated from " + learningPublicId + " v" + current.getVersion() + ", learned from "
                + current.getEvidence().size() + " episode(s): "
                + String.join(", ", current.getEvidence().stream().map(Episode::getPublicId).toList()) + ".";
        var proposed = knowledge.propose(new ProposeKnowledgeCommand(
                KnowledgeType.SEMANTIC, current.getStatement(), content, null,
                current.getDomainCodes(), List.of(), current.getClassification(),
                LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC), null,
                BigDecimal.valueOf(0.7), current.getOwnerFunction(), List.of()), caller);
        relationships.propose(RelationshipType.SUPPORTS, learningPublicId, proposed.getEntry().getPublicId(),
                current.getDomainCodes(), BigDecimal.valueOf(0.9),
                "Consolidated: " + learningPublicId + " rests on " + current.getEvidence().size()
                        + " episode(s) and held " + candidate.daysHeld() + " day(s) uncontested; the knowledge states its lesson as a rule.",
                List.of(), List.of(), caller);
        return proposed;
    }

    static String normalise(String text) {
        return Normalizer.normalize(String.valueOf(text), Normalizer.Form.NFKD)
                .replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
    }
}
