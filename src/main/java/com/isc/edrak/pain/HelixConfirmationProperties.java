package com.isc.edrak.pain;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Helix's weighing confirms a pain an agent brought (the owner's ruling of 9 November 2026, ADR-103 amendment 1;
 * {@link HelixConfirmsPains}).
 *
 * @param enabled whether a weighing that judges a pain Labeeb or Nawaar brought real and core confirms it and stands
 *                as its core ruling ({@code EDRAK_PAIN_HELIX_CONFIRMS}, default true). False restores ADR-103 as
 *                first deployed: only a person of ISC, independent of the pain, confirms it and rules it core
 * @param catchUp whether pains weighed real and core before the ruling — still PROPOSED — are confirmed too, a batch
 *                each hour ({@code EDRAK_PAIN_HELIX_CONFIRMS_CATCH_UP}, default false: on production it confirms
 *                hundreds of pains at once, which is the owner's to turn on)
 * @param catchUpPerHour how many such pains one hourly round confirms at most
 *                ({@code EDRAK_PAIN_HELIX_CONFIRMS_CATCH_UP_PER_HOUR}, default 100)
 */
@ConfigurationProperties(prefix = "edrak.pain.helix-confirms")
public record HelixConfirmationProperties(Boolean enabled, Boolean catchUp, Integer catchUpPerHour) {

    public static final int DEFAULT_CATCH_UP_PER_HOUR = 100;

    public HelixConfirmationProperties {
        enabled = enabled == null || enabled;
        catchUp = Boolean.TRUE.equals(catchUp);
        catchUpPerHour = catchUpPerHour == null || catchUpPerHour < 0 ? DEFAULT_CATCH_UP_PER_HOUR : catchUpPerHour;
    }
}
