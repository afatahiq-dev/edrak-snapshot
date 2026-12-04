package com.isc.edrak.resonance;

import com.isc.edrak.experience.ExperienceRecallService.SimilarExperience;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.semantic.EmbeddingModel;
import com.isc.edrak.semantic.SemanticIndex;
import com.isc.edrak.semantic.SemanticSearchFilter;
import com.isc.edrak.session.AgentSession;
import com.isc.edrak.session.SessionTurn;
import com.isc.edrak.session.TurnRole;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The WNN-inspired geometric scorer, in shadow (Architect Team, 2026-10-01).
 *
 * <pre>
 *                        Query
 *                          │
 *             ┌────────────┴────────────┐
 *             ▼                         ▼
 *      CURRENT EdrakQi             WNN-inspired
 *      semantic retrieval          geometric scorer
 *             │                         │
 *             ▼                         ▼
 *       cosine / ranking          field resonance
 *             │                         │
 *             └────────────┬────────────┘
 *                          ▼
 *                     COMPARE ONLY
 * </pre>
 *
 * <p><strong>It decides nothing.</strong> It is handed what production already
 * decided, measures the same candidates a second way, writes both down, and
 * returns. No value it computes reaches a caller, an intervention or a ranking,
 * and it is off by default. It stays that way until the evidence says the
 * geometry is better, which is a judgement for the Architect Team on the
 * record it accumulates — not for this class and not for the engineer who
 * wrote it.
 *
 * <p>Every failure is swallowed and counted. A shadow experiment that can break
 * a conversation is not a shadow experiment.
 *
 * <h2>What it measures, and why those</h2>
 *
 * <p>Production compares one turn to one experience. This compares
 * <em>displacement</em>: where the conversation has travelled from its stated
 * purpose, against where the experience sits relative to that same purpose.
 * The first measurement against the Gainz incident, on 1 October, showed the
 * double dissociation the WNN work predicted. On the turn
 * "give me the shape of the experience" — a question about method, not about a
 * business problem — cosine put EXP-00000010 top; its trajectory resonance was
 * second from bottom. The experience the conversation was actually about,
 * EXP-00000012, was bottom-third on cosine and top on trajectory. And across
 * that meta-turn cosine moved EXP-00000012 by 0.218 while its trajectory
 * resonance did not move at all, because a trajectory is a property of the
 * conversation rather than of its latest sentence.
 */
public class ResonanceProbe {

    private static final Logger log = LoggerFactory.getLogger(ResonanceProbe.class);

    /** Bump when the measurements change meaning, so two runs are never compared across a change. */
    static final String FIELD_VERSION = "geometric-field/v1";

    /** How many nearest neighbours define "this candidate's own region". */
    private static final int NEIGHBOURS = 3;

    private final EmbeddingModel embeddingModel;
    private final SemanticIndex index;
    private final JdbcTemplate jdbc;
    private final ResonanceProperties properties;
    private final Clock clock;

    public ResonanceProbe(EmbeddingModel embeddingModel, SemanticIndex index, JdbcTemplate jdbc,
                          ResonanceProperties properties, Clock clock) {
        this.embeddingModel = embeddingModel;
        this.index = index;
        this.jdbc = jdbc;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * Observes one retrieval. Called after production has already decided.
     *
     * @param session    the conversation, for its purpose
     * @param turns      its human turns, kept separate and never summarised
     * @param trigger    the turn that caused the retrieval
     * @param candidates what production returned, in its order. Since the experience recall floor
     *                   (ExperienceRecallFloor, 2026-10-12) that is only the candidates that cleared it:
     *                   under a real model a candidate whose cosine sat within the corpus background is
     *                   withheld before this probe sees it, so a row here never measures a refused one
     * @param raised     the public id production actually raised, or null if none
     */
    public void observe(AgentSession session, List<SessionTurn> turns, SessionTurn trigger,
                        List<SimilarExperience> candidates, String raised) {
        try {
            if (candidates == null || candidates.isEmpty() || session.getPurpose() == null
                    || session.getPurpose().isBlank()) {
                return;
            }
            var purpose = embeddingModel.embedQuery(session.getPurpose());
            var history = humanTurns(turns);
            var stimulus = embeddingModel.embedQuery(trigger.text());
            var plane = planeByPublicId();
            var now = clock.instant();
            var observed = 0;
            for (var i = 0; i < candidates.size() && observed < properties.topN(); i++) {
                var candidate = candidates.get(i);
                var vector = plane.get(candidate.canonicalPublicId());
                if (vector == null) {
                    // The index no longer holds it; nothing to measure against.
                    continue;
                }
                var field = GeometricField.measure(purpose, history, stimulus, vector,
                        density(plane, candidate.canonicalPublicId()));
                write(session, trigger, candidate, i + 1, field, now,
                        candidate.canonicalPublicId().equals(raised));
                observed++;
            }
        } catch (RuntimeException failure) {
            // Shadow work never reaches the conversation, including its failures.
            log.debug("Resonance observation skipped for {}: {}",
                    trigger == null ? "?" : trigger.turnRef(), failure.getMessage());
        }
    }

    /**
     * The conversation's human turns, each embedded on its own.
     *
     * <p>Not averaged into one vector first. The WNN composition result was that
     * collapsing at the sensory layer destroys structure the later stages need,
     * and a single summary embedding of the conversation would be that
     * bottleneck again. {@link GeometricField} computes the collapsed variant
     * as well, so the experiment can say what collapsing costs here instead of
     * assuming it costs something.
     */
    private List<float[]> humanTurns(List<SessionTurn> turns) {
        if (turns == null || turns.isEmpty()) {
            return List.of();
        }
        var human = turns.stream()
                .filter(t -> t.role() == TurnRole.HUMAN && t.text() != null && !t.text().isBlank())
                .toList();
        var from = Math.max(0, human.size() - properties.maxTurns());
        var vectors = new ArrayList<float[]>();
        for (var turn : human.subList(from, human.size())) {
            vectors.add(embeddingModel.embedQuery(turn.text()));
        }
        return vectors;
    }

    /**
     * How crowded this candidate's own region of the plane is: its mean
     * similarity to its nearest neighbours, computed without the query.
     *
     * <p>The one quantity measured so far that is genuinely independent of the
     * angle — r = −0.027 against {@code cos(Q,E)} on the Gainz turn. It says
     * how much a match is worth rather than how close it is: an object sitting
     * in a dense region is near everything, so being near it carries little
     * information. The Gainz false positive was in the second-densest region
     * of the whole plane.
     */
    private static double density(java.util.Map<String, float[]> plane, String publicId) {
        var self = plane.get(publicId);
        if (self == null || plane.size() < NEIGHBOURS + 1) {
            return Double.NaN;
        }
        var similarities = new ArrayList<Double>(plane.size() - 1);
        for (var entry : plane.entrySet()) {
            if (!entry.getKey().equals(publicId)) {
                similarities.add(GeometricField.cosine(self, entry.getValue()));
            }
        }
        similarities.sort(java.util.Comparator.reverseOrder());
        var total = 0.0;
        for (var i = 0; i < NEIGHBOURS; i++) {
            total += similarities.get(i);
        }
        return total / NEIGHBOURS;
    }

    /** The experience plane as stored, keyed by public id. */
    private java.util.Map<String, float[]> planeByPublicId() {
        var filter = new SemanticSearchFilter(
                List.of(LifecycleState.CONFIRMED, LifecycleState.PROPOSED),
                com.isc.edrak.common.Classification.RESTRICTED, List.of(),
                LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC))
                .forExperiences();
        var map = new java.util.HashMap<String, float[]>();
        for (var point : index.samplePoints(filter, 1000)) {
            if (point.canonicalPublicId() != null) {
                map.put(point.canonicalPublicId(), point.vector());
            }
        }
        return map;
    }

    private void write(AgentSession session, SessionTurn trigger, SimilarExperience candidate, int rank,
                       GeometricField.Field field, java.time.Instant now, boolean raised) {
        var semantic = candidate.factors() == null ? null : candidate.factors().get("semanticSimilarity");
        jdbc.update("""
                        insert into resonance_observation (
                            id, observed_at, session_public_id, turn_ref, candidate_public_id, candidate_version,
                            candidate_rank, production_cosine, production_blended, production_raised,
                            purpose_direction, trajectory_direction, trajectory_median, trajectory_collapsed,
                            stimulus_displacement, experience_radius, session_radius, radius_ratio,
                            neighbourhood_density, turns_considered, projection_identity, field_version)
                        values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                        """,
                UUID.randomUUID(), java.sql.Timestamp.from(now), session.getPublicId(), trigger.turnRef(),
                candidate.canonicalPublicId(), candidate.version(), rank,
                semantic, candidate.score(), raised,
                nullable(field.purposeDirection()), nullable(field.trajectoryDirection()),
                nullable(field.trajectoryMedian()), nullable(field.trajectoryCollapsed()),
                nullable(field.stimulusDisplacement()), nullable(field.experienceRadius()),
                nullable(field.sessionRadius()), nullable(field.radiusRatio()),
                nullable(field.neighbourhoodDensity()), field.turnsConsidered(), embeddingModel.profile().projectionCompatibilityId(), FIELD_VERSION);
    }

    /** NaN means "could not be measured", which is a different fact from zero and is stored as null. */
    private static Double nullable(double value) {
        return Double.isNaN(value) || Double.isInfinite(value) ? null : value;
    }
}
