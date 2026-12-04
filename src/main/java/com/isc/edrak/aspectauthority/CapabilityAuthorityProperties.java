package com.isc.edrak.aspectauthority;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Capabilities approve their own aspects; EdrakQi confirms the Constitution and the vision (ADR-068).
 *
 * @param enabled       the whole of ADR-068 ({@code EDRAK_CAPABILITY_AUTHORITY_ENABLED}, default false). Off, every
 *                      act stays a person's, exactly as before
 * @param dryRun        EdrakQi evaluates its constitutional gate and records what it would qualify or hand over, and
 *                      does neither ({@code EDRAK_CAPABILITY_AUTHORITY_DRY_RUN}, default true)
 * @param requireAdvice the model's advice must be obtained before EdrakQi passes the gate; advice that cannot be had
 *                      holds the gate rather than passing it ({@code EDRAK_CAPABILITY_AUTHORITY_REQUIRE_ADVICE},
 *                      default true). Advice may only block; it never passes what the rules refuse
 */
@ConfigurationProperties(prefix = "edrak.capability-authority")
public record CapabilityAuthorityProperties(Boolean enabled, Boolean dryRun, Boolean requireAdvice) {

    public CapabilityAuthorityProperties {
        enabled = enabled != null && enabled;
        dryRun = dryRun == null || dryRun;
        requireAdvice = requireAdvice == null || requireAdvice;
    }

    public boolean on() {
        return enabled;
    }
}
