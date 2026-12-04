package com.isc.edrak.outcome;

import java.math.BigDecimal;

/**
 * Which way is better for a metric (section 6.1's outcome measurement).
 *
 * <p>A number cannot be judged without this. "abandonment: 0.4" is good or bad
 * depending entirely on the direction, and a system that stored the value
 * without it would be able to report metrics and unable to say whether any of
 * them were being met.
 *
 * <p>Held on the definition rather than on each measurement (CC-3). When it
 * travelled with the value, one episode could declare a metric
 * LOWER_IS_BETTER and the next HIGHER_IS_BETTER, and a learning drawn across
 * them would be arithmetic on contradictory judgements.
 */
public enum OutcomeDirection {

    HIGHER_IS_BETTER,
    LOWER_IS_BETTER,

    /**
     * Recorded, not judged. Some measurements are context — how many merchants
     * were in the cohort — and inventing a target for them would manufacture
     * pass and fail where neither applies.
     */
    INFORMATIONAL;

    /**
     * Whether a value meets a target, or empty when the question does not
     * apply — no target stated, or an informational metric.
     */
    public java.util.Optional<Boolean> meetsTarget(BigDecimal value, BigDecimal target) {
        if (target == null || this == INFORMATIONAL) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(this == HIGHER_IS_BETTER
                ? value.compareTo(target) >= 0
                : value.compareTo(target) <= 0);
    }
}
