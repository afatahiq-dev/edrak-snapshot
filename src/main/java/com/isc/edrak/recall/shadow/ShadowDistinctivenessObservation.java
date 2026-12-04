package com.isc.edrak.recall.shadow;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * One recorded comparison between the live answerability measure and the
 * shadow semantic-distinctiveness measure (Architecture ruling R-A4-02,
 * 2026-10-02). One row per candidate per observed recall.
 *
 * <p><strong>Evidence only.</strong> Nothing on this entity participates in
 * retrieval, ranking or any live decision. During the shadow period the
 * corpus-background statistic is recorded and nothing else; production
 * continues to decide by {@code semantic-contrast/1} alone.
 *
 * <p><strong>What the shadow statistic measures.</strong> Semantic
 * distinctiveness against a corpus background: how unusual this candidate's
 * similarity to the question is, compared with the distribution of pair
 * similarities across the corpus. The live measure is query-local — it
 * compares the candidate with the pool this one query returned — and so a
 * query that draws a tight cluster gives it a flat pool to stand out of. The
 * two statistics are kept in separate fields and are never blended; whether
 * they carry different information is the question the shadow period is asked
 * to answer.
 *
 * <p><strong>What it is not.</strong> It is not answerability and it is not
 * comprehension. Distinctiveness says a nearness is unusual for this corpus.
 * It does not say the candidate bears on the question, and no geometric
 * measure can: that needs reading, the faculty C1 introduces. The field
 * {@link #shadowAnswerability} is named for what it records and nothing
 * further — the answerability verdict the shadow measure <em>would have</em>
 * returned, kept so it can be set beside the verdict that actually was live.
 *
 * <p><strong>Two silences that are not the same statement.</strong>
 * {@code INSUFFICIENT_SAMPLE} in {@link #backgroundStatus} says there were too
 * few points or pairs to characterise the plane: a fact about the
 * <em>measurement</em>, and no distinctiveness claim is made either way.
 * {@code INSUFFICIENT_KNOWLEDGE} in {@link #currentAnswerability} or
 * {@link #shadowAnswerability} (from {@code RecallResponse.Answerability}) says
 * the question was fully asked and the enterprise does not hold the answer: a
 * fact about <em>ISC</em>, and a correct result rather than a gap. Collapsing
 * the first into the second would read an unmeasured plane as institutional
 * ignorance.
 *
 * <p>The statistics are boxed and nullable on purpose. A pool too small for a
 * standard deviation, or a corpus too small for a background, yields no number
 * at all, and a zero written where there was no measurement is a measurement
 * that never happened.
 */
@Entity
@Table(name = "shadow_distinctiveness_observation")
public class ShadowDistinctivenessObservation {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "observed_at", nullable = false, updatable = false)
    private Instant observedAt;

    /** The correlation ID EdrakQi propagates (section 19); see {@code CorrelationId}. */
    @Column(name = "correlation_id", length = 64, updatable = false)
    private String correlationId;

    /** The question as asked. A disagreement that cannot be re-read is not evidence. */
    @Column(name = "query", nullable = false, columnDefinition = "text", updatable = false)
    private String query;

    /** Which perception produced the vectors; a measurement under one profile says nothing about another. */
    @Column(name = "semantic_profile_id", nullable = false, length = 256, updatable = false)
    private String semanticProfileId;

    /** Whether the points this background was computed over belong to the same index at all. */
    @Column(name = "projection_compatibility_id", nullable = false, length = 256, updatable = false)
    private String projectionCompatibilityId;

    /** The candidate this row is about, as recall identified it. */
    @Column(name = "candidate_id", nullable = false, length = 64, updatable = false)
    private String candidateId;

    @Column(name = "candidate_rank", nullable = false, updatable = false)
    private int candidateRank;

    @Column(name = "candidate_similarity", updatable = false)
    private Double candidateSimilarity;

    // ------------------------------------------------- the live measure's inputs

    /** Candidates in the query-local pool {@code semantic-contrast/1} measured against. */
    @Column(name = "pool_size", nullable = false, updatable = false)
    private int poolSize;

    @Column(name = "pool_mean", updatable = false)
    private Double poolMean;

    @Column(name = "pool_std_dev", updatable = false)
    private Double poolStdDev;

    /** The live statistic: sigma above the rest of the query-local pool. */
    @Column(name = "query_contrast_sigma", updatable = false)
    private Double queryContrastSigma;

    // ----------------------------------------------- the shadow measure's inputs

    @Column(name = "background_corpus_size", nullable = false, updatable = false)
    private int backgroundCorpusSize;

    @Column(name = "background_pair_count", nullable = false, updatable = false)
    private int backgroundPairCount;

    @Column(name = "background_median", updatable = false)
    private Double backgroundMedian;

    @Column(name = "background_p95", updatable = false)
    private Double backgroundP95;

    /** Where this candidate's similarity falls in the corpus background distribution. */
    @Column(name = "background_percentile_of_candidate", updatable = false)
    private Double backgroundPercentileOfCandidate;

    /**
     * Whether the background could be characterised at all.
     * {@code INSUFFICIENT_SAMPLE} is a statement about the measurement, never
     * about what the enterprise knows.
     */
    @Column(name = "background_status", nullable = false, length = 32, updatable = false)
    private String backgroundStatus;

    // ------------------------------------------------------------------- the 2x2

    /** What production actually returned, by {@code RecallResponse.Answerability} name. */
    @Column(name = "current_answerability", nullable = false, length = 40, updatable = false)
    private String currentAnswerability;

    /**
     * What the corpus-background measure would have returned, by the same
     * vocabulary. Recorded, never acted on during the shadow period.
     */
    @Column(name = "shadow_answerability", nullable = false, length = 40, updatable = false)
    private String shadowAnswerability;

    /** The pair, denormalised: the disagreement population is why this table exists. */
    @Enumerated(EnumType.STRING)
    @Column(name = "agreement", nullable = false, length = 16, updatable = false)
    private ShadowAgreement agreement;

    /**
     * What a human later judged the truth of this case to be. Null at insert
     * for every row, and the only mutable field here: a disagreement says the
     * two measures differ, not which one was right, and nothing but human
     * evidence can close that.
     */
    @Column(name = "expected_answerability", length = 40)
    private String expectedAnswerability;

    protected ShadowDistinctivenessObservation() {
    }

    /**
     * Everything the shadow period preserves for one candidate of one recall.
     * {@code expectedAnswerability} is deliberately absent: it is backfilled
     * later through {@link #setExpectedAnswerability(String)} when human
     * evidence exists.
     *
     * @param query                          the question as asked
     * @param semanticProfileId              the perception that produced the vectors
     * @param projectionCompatibilityId      the index identity those vectors belong to
     * @param candidateId                    the candidate this row is about
     * @param candidateRank                  its rank in what recall returned
     * @param candidateSimilarity            its similarity to the question, or null if none was computed
     * @param poolSize                       candidates in the query-local pool
     * @param poolMean                       mean similarity of the rest of that pool, or null
     * @param poolStdDev                     population standard deviation of the rest of that pool, or null
     * @param queryContrastSigma             the live statistic: sigma above the rest of the pool, or null
     * @param backgroundCorpusSize           points the corpus background was drawn from
     * @param backgroundPairCount            pairs sampled from them
     * @param backgroundMedian               median background pair similarity, or null when unsampled
     * @param backgroundP95                  95th percentile of the same, or null when unsampled
     * @param backgroundPercentileOfCandidate where this candidate falls in that background, or null
     * @param backgroundStatus               whether the background was usable; {@code INSUFFICIENT_SAMPLE}
     *                                       is about the measurement, not about what ISC knows
     * @param currentAnswerability           what production actually returned
     * @param shadowAnswerability            what the corpus-background measure would have returned
     * @param agreement                      the cell of the 2x2 those two fall in
     * @param correlationId                  the propagated correlation ID, or null outside a correlated turn
     * @param observedAt                     when the recall happened
     */
    public ShadowDistinctivenessObservation(
            String query,
            String semanticProfileId,
            String projectionCompatibilityId,
            String candidateId,
            int candidateRank,
            Double candidateSimilarity,
            int poolSize,
            Double poolMean,
            Double poolStdDev,
            Double queryContrastSigma,
            int backgroundCorpusSize,
            int backgroundPairCount,
            Double backgroundMedian,
            Double backgroundP95,
            Double backgroundPercentileOfCandidate,
            String backgroundStatus,
            String currentAnswerability,
            String shadowAnswerability,
            ShadowAgreement agreement,
            String correlationId,
            Instant observedAt) {
        this.id = UUID.randomUUID();
        this.query = query;
        this.semanticProfileId = semanticProfileId;
        this.projectionCompatibilityId = projectionCompatibilityId;
        this.candidateId = candidateId;
        this.candidateRank = candidateRank;
        this.candidateSimilarity = candidateSimilarity;
        this.poolSize = poolSize;
        this.poolMean = poolMean;
        this.poolStdDev = poolStdDev;
        this.queryContrastSigma = queryContrastSigma;
        this.backgroundCorpusSize = backgroundCorpusSize;
        this.backgroundPairCount = backgroundPairCount;
        this.backgroundMedian = backgroundMedian;
        this.backgroundP95 = backgroundP95;
        this.backgroundPercentileOfCandidate = backgroundPercentileOfCandidate;
        this.backgroundStatus = backgroundStatus;
        this.currentAnswerability = currentAnswerability;
        this.shadowAnswerability = shadowAnswerability;
        this.agreement = agreement;
        this.correlationId = correlationId;
        this.observedAt = observedAt;
    }

    public UUID getId() {
        return id;
    }

    public Instant getObservedAt() {
        return observedAt;
    }

    public String getCorrelationId() {
        return correlationId;
    }

    public String getQuery() {
        return query;
    }

    public String getSemanticProfileId() {
        return semanticProfileId;
    }

    public String getProjectionCompatibilityId() {
        return projectionCompatibilityId;
    }

    public String getCandidateId() {
        return candidateId;
    }

    public int getCandidateRank() {
        return candidateRank;
    }

    public Double getCandidateSimilarity() {
        return candidateSimilarity;
    }

    public int getPoolSize() {
        return poolSize;
    }

    public Double getPoolMean() {
        return poolMean;
    }

    public Double getPoolStdDev() {
        return poolStdDev;
    }

    public Double getQueryContrastSigma() {
        return queryContrastSigma;
    }

    public int getBackgroundCorpusSize() {
        return backgroundCorpusSize;
    }

    public int getBackgroundPairCount() {
        return backgroundPairCount;
    }

    public Double getBackgroundMedian() {
        return backgroundMedian;
    }

    public Double getBackgroundP95() {
        return backgroundP95;
    }

    public Double getBackgroundPercentileOfCandidate() {
        return backgroundPercentileOfCandidate;
    }

    public String getBackgroundStatus() {
        return backgroundStatus;
    }

    public String getCurrentAnswerability() {
        return currentAnswerability;
    }

    public String getShadowAnswerability() {
        return shadowAnswerability;
    }

    public ShadowAgreement getAgreement() {
        return agreement;
    }

    public String getExpectedAnswerability() {
        return expectedAnswerability;
    }

    /**
     * Records the human judgement of this case. The only mutation this entity
     * permits: everything else is what was measured, and what was measured does
     * not change afterwards.
     */
    public void setExpectedAnswerability(String expectedAnswerability) {
        this.expectedAnswerability = expectedAnswerability;
    }
}
