package com.isc.edrak.pain.semantic;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * ADR-046 amendment 4: the pain index and its shadow.
 *
 * @param enabled    shadow on: live pains are embedded into their own collection, and after each intake the index's
 *                   verdict is recorded beside the verdict intake gave. Intake itself never changes here.
 * @param collection the Qdrant collection, never the memory collection recall reads
 * @param match      a cosine at or above which the index would say MATCHED (0.75, calibrated on production's pains,
 *                   docs/audit/pain-semantic-index-trial-2026-12-04.md)
 * @param resembles  a cosine at or above which, below {@code match}, it would name the pain as a resemblance
 * @param most       at most this many pains embedded in one sweep
 */
@ConfigurationProperties(prefix = "edrak.pain.semantic-intake")
public record PainSemanticProperties(boolean enabled, String collection, double match, double resembles, int most) {

    public static final String DEFAULT_COLLECTION = "edrak_pain_v1";

    public PainSemanticProperties {
        collection = collection == null || collection.isBlank() ? DEFAULT_COLLECTION : collection.strip();
        match = match <= 0 ? 0.75 : match;
        resembles = resembles <= 0 ? 0.65 : resembles;
        most = most <= 0 ? 500 : most;
        if (resembles > match) {
            throw new IllegalArgumentException("edrak.pain.semantic-intake.resembles (" + resembles
                    + ") must not be above match (" + match + ").");
        }
        if ("edrak_memory_v1".equals(collection)) {
            throw new IllegalArgumentException("The pain index never shares the memory collection recall reads "
                    + "(ruling M(c)).");
        }
    }

    /** What the index would say at this cosine. */
    public String wouldBe(Double cosine) {
        if (cosine == null) {
            return "NOT_ON_LIST";
        }
        return cosine >= match ? "MATCHED" : cosine >= resembles ? "RESEMBLES" : "NOT_ON_LIST";
    }
}
