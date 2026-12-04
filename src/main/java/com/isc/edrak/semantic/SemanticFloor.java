package com.isc.edrak.semantic;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The corpus-relative cosine a retrieved object must exceed before its
 * meaning counts as standing clear of this corpus: the <strong>lower</strong>
 * of its own plane's median pairwise cosine (when that plane is
 * {@link BackgroundStatus#MEASURED}) and the whole index's stratified median
 * ({@link SemanticBackground#wholeIndex()}), or no floor at all when neither
 * could be measured.
 *
 * <p>Extracted on 12 October from {@code ExperienceRecallFloor}, which decided
 * the rule and documents the measurements behind it; knowledge answerability
 * ({@code AnswerabilityMeasure}) now reads the same rule for the knowledge
 * plane, so the two cannot drift. Why the lower of two medians, why stratified,
 * and why the median rather than the 95th percentile are argued there and not
 * repeated here. In one line: a measured plane may only make a reader more
 * willing to answer than the corpus as a whole says is ordinary, never less,
 * and the stratified statistic does not move when one plane merely grows.
 *
 * <p>{@link Source#UNMEASURED} carries {@code NaN} on purpose. No constant is
 * substituted: what the reader does without a measured background is the
 * reader's decision, and each one documents its own.
 *
 * @param source     where the floor came from
 * @param value      the cosine to exceed; {@code NaN} when {@link Source#UNMEASURED}
 * @param plane      the object type whose plane was consulted
 * @param planeMeasurement that plane's measurement; {@code null} if it could not be read
 * @param wholeIndex the whole index's stratified measurement; {@code null} if it could not be read
 */
public record SemanticFloor(Source source, double value, String plane,
                            SemanticBackground.Measurement planeMeasurement,
                            SemanticBackground.Measurement wholeIndex) {

    private static final Logger log = LoggerFactory.getLogger(SemanticFloor.class);

    /** The statistic read from the background, named in every record of a floor. */
    public static final String STATISTIC = "median";

    /** Where a floor came from. */
    public enum Source {
        /** The consulted plane's own median, being the lower of the two measured. */
        PLANE,
        /** The whole index's stratified median, being the lower of the two or the only one measured. */
        WHOLE_INDEX,
        /** Neither could be measured: there is no floor, and no constant stands in for one. */
        UNMEASURED
    }

    /**
     * The lower of the two medians that were measured. On a tie the whole
     * index is named, as {@code ExperienceRecallFloor} always has.
     */
    public static SemanticFloor lowerMedian(String plane, SemanticBackground.Measurement planeMeasurement,
                                            SemanticBackground.Measurement wholeIndex) {
        var planeUsable = usable(planeMeasurement);
        var indexUsable = usable(wholeIndex);
        if (planeUsable && (!indexUsable || planeMeasurement.median() < wholeIndex.median())) {
            return new SemanticFloor(Source.PLANE, planeMeasurement.median(), plane, planeMeasurement, wholeIndex);
        }
        if (indexUsable) {
            return new SemanticFloor(Source.WHOLE_INDEX, wholeIndex.median(), plane, planeMeasurement, wholeIndex);
        }
        return new SemanticFloor(Source.UNMEASURED, Double.NaN, plane, planeMeasurement, wholeIndex);
    }

    /**
     * Reads both measurements from the background and takes the lower. A
     * measurement that throws is treated as unreadable ({@code null}), never as
     * a reason to fail the caller's recall.
     */
    public static SemanticFloor read(SemanticBackground background, String plane) {
        SemanticBackground.Measurement planeMeasurement;
        try {
            planeMeasurement = background.planeOf(plane);
        } catch (RuntimeException failure) {
            log.warn("Could not read the {} plane's background: {}", plane, failure.getMessage());
            planeMeasurement = null;
        }
        SemanticBackground.Measurement wholeIndex;
        try {
            wholeIndex = background.wholeIndex();
        } catch (RuntimeException failure) {
            log.warn("Could not read the whole index's background: {}", failure.getMessage());
            wholeIndex = null;
        }
        return lowerMedian(plane, planeMeasurement, wholeIndex);
    }

    private static boolean usable(SemanticBackground.Measurement measurement) {
        return measurement != null && measurement.status() == BackgroundStatus.MEASURED
                && !Double.isNaN(measurement.median());
    }

    /** Whether there is a floor to compare with. */
    public boolean measured() {
        return source != Source.UNMEASURED;
    }

    /** Whether a cosine stands clear of the floor. False when there is no floor. */
    public boolean clears(double cosine) {
        return measured() && cosine > value;
    }

    /** The measurement the floor was read from; for UNMEASURED, the last one tried. */
    public SemanticBackground.Measurement basis() {
        return source == Source.PLANE ? planeMeasurement
                : wholeIndex != null ? wholeIndex : planeMeasurement;
    }

    /** The status of a measurement for a record: {@code UNAVAILABLE} if it could not be read. */
    private static String statusOf(SemanticBackground.Measurement measurement) {
        return measurement == null ? BackgroundStatus.UNAVAILABLE.name() : measurement.status().name();
    }

    /**
     * The record of this floor for an audit detail, and only for that.
     *
     * <p>The background is sampled over every point of the index, whatever its
     * classification or lifecycle — restricted knowledge and working memory
     * included. So everything here except the floor's value describes memory a
     * caller may not be entitled to know exists (section 17): the source (it
     * flips from {@code WHOLE_INDEX} to {@code PLANE} as a plane grows), the
     * statuses ({@code INSUFFICIENT_SAMPLE} says a plane is small), and the
     * point and pair counts. None of it may be returned to a caller, in a field
     * or in a sentence; a caller may be told at most the floor's value.
     */
    public Map<String, Object> describe() {
        var detail = new LinkedHashMap<String, Object>();
        detail.put("source", source.name());
        detail.put("plane", plane);
        if (measured()) {
            detail.put("floor", value);
            detail.put("statistic", STATISTIC);
        }
        detail.put("planeStatus", statusOf(planeMeasurement));
        if (planeMeasurement != null && planeMeasurement.status() == BackgroundStatus.MEASURED) {
            detail.put("planeMedian", planeMeasurement.median());
        }
        detail.put("wholeIndexStatus", statusOf(wholeIndex));
        if (wholeIndex != null && wholeIndex.status() == BackgroundStatus.MEASURED) {
            detail.put("wholeIndexMedian", wholeIndex.median());
        }
        var basis = basis();
        if (basis != null) {
            detail.put("basisPoints", basis.points());
            detail.put("basisPairs", basis.pairs());
            detail.put("basisMinimumCorpus", basis.minimumCorpus());
            if (basis.profileId() != null) {
                detail.put("basisProfileId", basis.profileId());
            }
        }
        return detail;
    }
}
