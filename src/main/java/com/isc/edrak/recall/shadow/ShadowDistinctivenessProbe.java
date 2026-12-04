package com.isc.edrak.recall.shadow;

import com.isc.edrak.observability.CorrelationId;
import com.isc.edrak.recall.AnswerabilityMeasure;
import com.isc.edrak.recall.RecallIntent;
import com.isc.edrak.recall.ScoredCandidate;
import com.isc.edrak.semantic.BackgroundStatus;
import com.isc.edrak.semantic.EmbeddingProfile;
import com.isc.edrak.semantic.SemanticBackground;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Corpus-relative semantic distinctiveness, measured beside the live
 * answerability decision and never instead of it (Architecture ruling R-A4-02,
 * 2026-10-02).
 *
 * <pre>
 *                     one recall, one query
 *                             │
 *              ┌──────────────┴──────────────┐
 *              ▼                             ▼
 *    semantic-contrast/1               semantic distinctiveness
 *    (LIVE — decides)                  (SHADOW — decides nothing)
 *    best candidate's sigma            best candidate's cosine
 *    above the rest of this            against the background of
 *    query's own pool                  the whole KNOWLEDGE plane
 *              │                             │
 *              ▼                             ▼
 *      ANSWERED / INSUFFICIENT_        PASS / FAIL / INSUFFICIENT_SAMPLE
 *      KNOWLEDGE  ── returned ──►             │
 *              │                             │
 *              └──────────────┬──────────────┘
 *                             ▼
 *              one row in shadow_distinctiveness_observation
 * </pre>
 *
 * <h2>It changes nothing</h2>
 *
 * <p><strong>No value computed here reaches a caller.</strong> It is handed
 * what {@link AnswerabilityMeasure} already decided, measures the same best
 * candidate a second way, writes both statements down, and returns. The live
 * mechanism {@value AnswerabilityMeasure#SEMANTIC_VERSION} is untouched: same
 * floor, same statistic, same ANSWERED / INSUFFICIENT_KNOWLEDGE outcomes with
 * this on as with it off. The switch is off by default, and off means no bean
 * at all ({@link ShadowDistinctivenessConfiguration}).
 *
 * <h2>Why a second measure, and why this one</h2>
 *
 * <p>The two measures are not two attempts at the same quantity; they use
 * different evidence and can legitimately disagree.
 *
 * <ul>
 *   <li>The live measure is <em>within-pool</em>: it asks whether the best
 *       candidate stands out from the other candidates <em>this query</em>
 *       returned. Its blind spot is a uniformly near pool — if a question
 *       lands in a dense region of the plane, the best candidate can be
 *       genuinely close to everything and still fail to stand two sigma above
 *       its neighbours.</li>
 *   <li>This shadow measure is <em>corpus-relative</em>: it asks whether that
 *       candidate's cosine is unusual for this corpus at all, against the
 *       pairwise background of the whole KNOWLEDGE plane under this projection
 *       ({@link SemanticBackground}). Its blind spot is the mirror image — it
 *       says nothing about how the candidate compares with its rivals.</li>
 * </ul>
 *
 * <p>The evidence this exists to collect is the disagreement. On 1 October a
 * fixed cosine floor of 0.50 was found to sit <em>inside</em> the noise of the
 * live corpus — 63 of 66 mutually unrelated experience pairs scored at or above
 * it, median 0.585 — so a "match" at 0.564 was less similar than two documents
 * picked at random. A cosine has no absolute meaning: the bilingual
 * composition alone lifts every pairwise score by about 0.05 and narrows the
 * spread by a sixth. That is why the comparison here is against the corpus's
 * own measured background rather than against a number, and why the number of
 * PASS_FAIL and FAIL_PASS rows accumulated under this switch — not an opinion
 * about geometry, and not this class — is what the Architect Team will read
 * when it decides whether the two measures should ever be combined.
 *
 * <p>This statistic is <strong>semantic distinctiveness</strong>, and ruling
 * R-A3 is explicit that it must not be called answerability or relevance.
 * Standing out from a corpus's background says a candidate is unusually near;
 * it does not say the enterprise holds the answer. Distinguishing those needs
 * reading, which is C1's faculty and not this one's.
 *
 * <h2>INSUFFICIENT_SAMPLE is not INSUFFICIENT_KNOWLEDGE</h2>
 *
 * <p>When the plane is too small to have a defensible background, the shadow
 * column records the literal {@code INSUFFICIENT_SAMPLE}. That is a statement
 * about the <em>measurement</em> — this corpus cannot yet support the
 * judgement — and never a statement about the enterprise's knowledge. Writing
 * INSUFFICIENT_KNOWLEDGE there would silently convert "we cannot tell" into
 * "we do not know", which is exactly the conflation ruling R-A4 forbids.
 *
 * <p>Every failure is swallowed and logged at debug. A shadow experiment that
 * can break a recall is not a shadow experiment.
 *
 * <h2>Since 2026-10-12</h2>
 *
 * <p>The live decision is no longer {@code semantic-contrast/1}: at the
 * owner's direction the corpus-relative floor
 * {@value AnswerabilityMeasure#FLOOR_VERSION} decides, and contrast is
 * reported beside it (see {@link AnswerabilityMeasure}). The diagram and text
 * above are the record of R-A4-02 as ruled. What this probe writes is
 * unchanged in kind: the {@code current_answerability} column is whatever the
 * live measure decided, and the {@code query_contrast_sigma} column is still
 * the contrast statistic, read from {@link AnswerabilityMeasure.Evidence#contrast}.
 */
public class ShadowDistinctivenessProbe {

    private static final Logger log = LoggerFactory.getLogger(ShadowDistinctivenessProbe.class);

    /**
     * The plane the background is measured on.
     *
     * <p>Recall answers from governed knowledge, so the comparison has to be
     * against the knowledge plane's own background. A background borrowed from
     * another object type would be a different corpus with a different
     * distribution, which is the mistake a constant makes in a slower way.
     */
    private static final String PLANE = "KNOWLEDGE";

    /** What the live decision is called in the record, verbatim, both columns. */
    private static final String ANSWERED = "ANSWERED";
    private static final String INSUFFICIENT_KNOWLEDGE = "INSUFFICIENT_KNOWLEDGE";

    /**
     * The shadow's third answer, and the reason this is a String column rather
     * than a boolean: "the corpus cannot support the judgement" is a distinct
     * statement from "the enterprise does not know", and the two must never be
     * read as one.
     */
    private static final String INSUFFICIENT_SAMPLE = "INSUFFICIENT_SAMPLE";

    private final SemanticBackground background;
    private final ShadowDistinctivenessRepository repository;
    private final java.time.Clock clock;

    public ShadowDistinctivenessProbe(SemanticBackground background,
                                      ShadowDistinctivenessRepository repository,
                                      java.time.Clock clock) {
        this.background = background;
        this.repository = repository;
        this.clock = clock;
    }

    /**
     * Observes one answerability decision that has already been made.
     *
     * <p>In its own transaction, because the recall that calls it runs inside a
     * read-only one: a REQUIRES_NEW scope suspends that, so a failed insert
     * here cannot mark the caller's transaction for rollback and cannot turn a
     * shadow row into a failed recall.
     *
     * @param intent       the interpreted query, for the question as understood
     * @param profile      the embedding profile both measures were taken under;
     *                     neither statistic transfers across a change to it
     * @param semanticPool what the index returned for this query, object id to
     *                     similarity — the live measure's own evidence, used
     *                     here only to place the best candidate's rank
     * @param survivors    what passed every hard gate, in production's order
     * @param live         the decision production has already made and will act
     *                     on regardless of anything computed here
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void observe(RecallIntent intent, EmbeddingProfile profile, Map<UUID, Double> semanticPool,
                        List<ScoredCandidate> survivors, AnswerabilityMeasure.Evidence live) {
        try {
            if (live == null || profile == null) {
                return;
            }
            // No best candidate cosine, nothing to compare with a background of
            // cosines. This is the hashing placeholder (a lexical perception,
            // measured by term coverage), a pool too small for the semantic
            // measure, or nothing surviving the gates. In each case the shadow
            // statement would be about an absent quantity, and a row that says
            // nothing still counts in the agreement tallies.
            if (live.bestSimilarity() == null || live.bestObjectId() == null) {
                return;
            }

            var measurement = background.planeOf(PLANE);
            if (measurement == null) {
                return;
            }
            var measured = measurement.status() == BackgroundStatus.MEASURED;

            // False unless the plane was actually measured. The shadow verdict
            // is "this candidate's cosine exceeds the plane's 95th percentile";
            // with no defensible background there is no percentile to exceed,
            // and isDistinctive already refuses in that case. Ruling R-A4:
            // prefer silence to a guess.
            var shadowVerdict = measurement.isDistinctive(live.bestSimilarity());

            // Architecture's twenty fields in the order it named them, then the
            // two contextual ones the entity takes last. The row's id is the
            // entity's own business, and expectedAnswerability is not a
            // constructor argument at all — it is backfilled by a person.
            var rank = rankOf(semanticPool, live.bestObjectId());
            var observation = new ShadowDistinctivenessObservation(
                    intent == null ? null : intent.normalizedQuestion(),
                    profile.semanticProfileId(),
                    profile.projectionCompatibilityId(),
                    live.bestObjectId(),
                    // 1-based within the pool; 0 means the index never placed
                    // this candidate among its nearest, which the column must
                    // be able to say since it is not nullable.
                    rank == null ? 0 : rank,
                    live.bestSimilarity(),
                    live.poolSize(),
                    live.poolMean(),
                    live.poolStdDev(),
                    // The contrast statistic, kept beside the shadow one so a
                    // disagreement can be read without re-running anything.
                    // Since 2026-10-12 it is reported, not decisive; the column
                    // keeps its meaning (sigma), never the floor's cosine.
                    live.contrast() == null ? null : finite(live.contrast()),
                    measurement.points(),
                    measurement.pairs(),
                    measured ? finite(measurement.median()) : null,
                    measured ? finite(measurement.p95()) : null,
                    measured ? finite(measurement.percentileOf(live.bestSimilarity())) : null,
                    measurement.status().name(),
                    live.answerable() ? ANSWERED : INSUFFICIENT_KNOWLEDGE,
                    measured ? (shadowVerdict ? ANSWERED : INSUFFICIENT_KNOWLEDGE) : INSUFFICIENT_SAMPLE,
                    ShadowAgreement.of(live.answerable(), shadowVerdict),
                    CorrelationId.current(),
                    clock.instant());
            // Expected answerability is the judgement of a person reading the
            // question against the corpus. Nothing here may write it: a shadow
            // experiment that scores itself proves only that it agrees with
            // itself.
            repository.save(observation);
        } catch (RuntimeException failure) {
            // Shadow work never reaches a recall, including its failures.
            rollBackOnlyThisObservation();
            log.debug("Shadow distinctiveness observation skipped for {}: {}",
                    intent == null ? "?" : intent.normalizedQuestion(), failure.getMessage());
        }
    }

    /**
     * The best candidate's 1-based position in the semantic pool, ordered by
     * similarity descending, or null when the pool does not hold it.
     *
     * <p>Recorded because rank and distinctiveness come apart, and the pairs
     * where they do are the interesting rows: a rank-1 candidate that is
     * ordinary against the corpus background is the Gainz false positive, and a
     * rank-4 candidate that is extraordinary against it is evidence the
     * within-pool measure is looking at the wrong comparison.
     */
    private static Integer rankOf(Map<UUID, Double> semanticPool, String bestObjectId) {
        if (semanticPool == null || semanticPool.isEmpty()) {
            return null;
        }
        UUID best;
        try {
            best = UUID.fromString(bestObjectId);
        } catch (IllegalArgumentException notAUuid) {
            return null;
        }
        var ordered = semanticPool.entrySet().stream()
                .sorted(Map.Entry.<UUID, Double>comparingByValue(Comparator.reverseOrder()))
                .map(Map.Entry::getKey)
                .toList();
        var at = ordered.indexOf(best);
        return at < 0 ? null : at + 1;
    }

    /**
     * NaN and infinity mean "not measured", which is a different fact from a
     * value and is stored as null. Both occur for real: the live support is
     * infinite when the rest of the pool is perfectly flat below the best
     * candidate, and a percentile is NaN whenever the background was not
     * measured.
     */
    private static Double finite(double value) {
        return Double.isNaN(value) || Double.isInfinite(value) ? null : value;
    }

    /**
     * Marks only this observation's own transaction for rollback after a
     * swallowed failure.
     *
     * <p>Swallowing the exception is not by itself enough. If the insert failed,
     * the persistence context is already dirty, and committing this scope on
     * the way out would raise a second exception — one thrown by the
     * transaction interceptor, after the catch block, straight into the recall
     * this class must never be able to break. Setting rollback-only locally
     * makes the exit a silent rollback instead.
     */
    private static void rollBackOnlyThisObservation() {
        try {
            if (TransactionSynchronizationManager.isActualTransactionActive()) {
                TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            }
        } catch (RuntimeException ignored) {
            // No transaction to mark. Nothing to do, and nothing worth saying.
        }
    }
}
