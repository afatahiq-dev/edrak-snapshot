package com.isc.edrak.provenance;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Provenance housekeeping (ADR-036 amendment 2).
 *
 * @param judgeAfter how long a quote may wait for its conversation to be sealed before {@link CitationJudge} judges
 *                   it unresolved anyway ({@code EDRAK_PROVENANCE_JUDGE_AFTER}, default P7D). A quote whose every
 *                   conversation is already over (sealed, discarded, a test run, or closed with nothing to seal) is
 *                   judged at once; this only bounds the wait for a seal that may never come. A judgement is not
 *                   final, so a short value costs nothing but a reason that a later seal clears
 */
@ConfigurationProperties(prefix = "edrak.provenance")
public record ProvenanceProperties(Duration judgeAfter) {

    public static final Duration DEFAULT_JUDGE_AFTER = Duration.ofDays(7);

    public ProvenanceProperties {
        judgeAfter = judgeAfter == null || judgeAfter.isNegative() || judgeAfter.isZero()
                ? DEFAULT_JUDGE_AFTER : judgeAfter;
    }

    /** The wait as a reason code says it: {@code P7D}, not {@code PT168H}. */
    public String judgeAfterCode() {
        var seconds = judgeAfter.getSeconds();
        return seconds % 86_400 == 0 && judgeAfter.getNano() == 0 ? "P" + (seconds / 86_400) + "D"
                : judgeAfter.toString();
    }
}
