package com.isc.edrak.opportunity;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * EdrakQi carries a confirmed pain forward (ADR-076): the sweep that applies the candidate rule again on its own,
 * and the path from a confirmed pain with demand but no experience to a composed candidate.
 *
 * @param enabled  whether the timer runs ({@code EDRAK_OPPORTUNITY_SWEEP_ENABLED}, default on: it only proposes —
 *                 a candidate, a draft, a negotiation — and never confirms anything)
 * @param interval how often the sweep runs ({@code EDRAK_OPPORTUNITY_SWEEP_INTERVAL}, default {@code PT1H})
 * @param cap      the most pains carried forward by one evaluation ({@code EDRAK_OPPORTUNITY_SWEEP_CAP}, default 10):
 *                 the rest wait for the next, oldest confirmation first
 * @param settle   how long a confirmed pain stays without an experience before EdrakQi composes a new one for it
 *                 ({@code EDRAK_OPPORTUNITY_PAIN_SETTLE}, default {@code PT1H}): the time the people who confirm and
 *                 the agents who relate have to name an experience it is already felt in
 */
@ConfigurationProperties(prefix = "edrak.opportunity.sweep")
public record OpportunitySweepProperties(Boolean enabled, Duration interval, Integer cap, Duration settle) {

    public OpportunitySweepProperties {
        enabled = enabled == null || enabled;
        interval = interval == null || interval.isNegative() || interval.isZero() ? Duration.ofHours(1) : interval;
        cap = cap == null || cap < 1 ? 10 : cap;
        settle = settle == null || settle.isNegative() ? Duration.ofHours(1) : settle;
    }
}
