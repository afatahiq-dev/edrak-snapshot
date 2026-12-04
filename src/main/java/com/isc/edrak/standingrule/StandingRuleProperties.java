package com.isc.edrak.standingrule;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Standing rules (owner, 18 October 2026).
 *
 * @param enabled       rules are evaluated at all ({@code EDRAK_STANDING_RULES_ENABLED}, default false)
 * @param dryRun        verdicts are recorded and nothing is confirmed ({@code EDRAK_STANDING_RULES_DRY_RUN},
 *                      default true; the owner asked for two weeks of dry run first)
 * @param sweepInterval how often proposed knowledge is re-evaluated, e.g. after its sessions are sealed
 * @param sweepCap      at most this many per sweep
 */
@ConfigurationProperties(prefix = "edrak.standing-rules")
public record StandingRuleProperties(Boolean enabled, Boolean dryRun, Duration sweepInterval, Integer sweepCap) {

    public StandingRuleProperties {
        enabled = enabled != null && enabled;
        dryRun = dryRun == null || dryRun;
        sweepInterval = sweepInterval == null ? Duration.ofHours(1) : sweepInterval;
        sweepCap = sweepCap == null || sweepCap < 1 ? 50 : sweepCap;
    }
}
