package com.isc.edrak.manufacturing;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * The manufacturing engine (ADR-093): what drives a confirmed experience to ready-to-build on its own, and how often.
 * Every switch here only proposes, drafts or asks — the engine confirms nothing, ever.
 *
 * @param enabled       whether the engine wakes on its own: on the record's changes and on its timer
 *                      ({@code EDRAK_MANUFACTURING_ENABLED}, default on). Off, a person can still run it for one
 *                      experience from the Manufacturing desk
 * @param interval      how often the sweep runs ({@code EDRAK_MANUFACTURING_SWEEP_INTERVAL}, default {@code PT1H})
 * @param cap           the most experiences one sweep walks ({@code EDRAK_MANUFACTURING_SWEEP_CAP}, default 25): the
 *                      rest wait for the next, the longest-waiting first
 * @param nudgeAfter    how long a task waits before it is raised again on "What needs you"
 *                      ({@code EDRAK_MANUFACTURING_NUDGE_AFTER}, default {@code P2D}); never a message outside EdrakQi
 * @param helixDrafts   whether Helix is asked to draft the facets nothing fills ({@code EDRAK_MANUFACTURING_HELIX_DRAFTS},
 *                      default on), within the automatic hourly allowance and the classification ceiling
 * @param helixPatience how long the engine waits for the enrichment actors to record its ask; the answer itself comes
 *                      later and is read on the next sweep
 * @param draftAssembly whether EdrakQi drafts the journey from the confirmed transaction pattern when none is proposed
 *                      ({@code EDRAK_MANUFACTURING_DRAFT_ASSEMBLY}, default on)
 */
@ConfigurationProperties(prefix = "edrak.manufacturing")
public record ManufacturingProperties(Boolean enabled, Duration interval, Integer cap, Duration nudgeAfter,
                                      Boolean helixDrafts, Duration helixPatience, Boolean draftAssembly) {

    public ManufacturingProperties {
        enabled = enabled == null || enabled;
        interval = interval == null || interval.isNegative() || interval.isZero() ? Duration.ofHours(1) : interval;
        cap = cap == null || cap < 1 ? 25 : cap;
        nudgeAfter = nudgeAfter == null || nudgeAfter.isNegative() || nudgeAfter.isZero() ? Duration.ofDays(2)
                : nudgeAfter;
        helixDrafts = helixDrafts == null || helixDrafts;
        helixPatience = helixPatience == null || helixPatience.isNegative() ? Duration.ofSeconds(5) : helixPatience;
        draftAssembly = draftAssembly == null || draftAssembly;
    }

    public boolean on() {
        return enabled;
    }
}
