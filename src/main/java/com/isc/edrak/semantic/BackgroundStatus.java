package com.isc.edrak.semantic;

/**
 * Whether a plane's semantic background could be measured at all, and if not,
 * why not.
 *
 * <p>This replaces the boolean {@code defensible} that {@link
 * SemanticBackground.Measurement} carried until 2 October. A boolean collapsed
 * two different silences into one: <em>there is no plane to measure</em> and
 * <em>there is a plane but it is too small to have a background</em>. Ruling
 * R-A4 requires silence in both cases, but the two are not the same operational
 * fact — the first is an index or deployment problem to fix, the second resolves
 * itself as the corpus grows — and a shadow measurement that cannot tell them
 * apart cannot be read. Extending the statistic to a second plane (ruling
 * R-A4-02, 2026-10-02) made the distinction load-bearing: the knowledge plane
 * and the experience plane fail for different reasons and at different times.
 */
public enum BackgroundStatus {

    /**
     * The plane held enough points, the pairwise distribution was computed, and
     * the median and the 95th percentile mean something. Only in this state may
     * a caller judge distinctiveness.
     */
    MEASURED,

    /**
     * The plane exists but holds fewer points than {@code minimumCorpus}, so its
     * pairwise distribution is the sampling noise of a handful of documents.
     * Ruling R-A4: prefer silence. The staging experience plane held twelve
     * points on 1 October, so this is a live state and not a hypothetical one.
     */
    INSUFFICIENT_SAMPLE,

    /**
     * The index threw, or the collection is absent (semantic retrieval disabled,
     * a collection not yet created, a projection mid-migration). Nothing is
     * known about the background — which is not the same as knowing the corpus
     * is small.
     */
    UNAVAILABLE
}
