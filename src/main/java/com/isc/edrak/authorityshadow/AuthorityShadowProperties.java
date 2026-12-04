package com.isc.edrak.authorityshadow;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The Phase 2 shadow (ADR-095 §5): who the authority map, version 2, would name, computed next to who decided.
 *
 * @param enabled      the shadow answers at all ({@code EDRAK_AUTHORITY_SHADOW_ENABLED}, default true). On, it still
 *                     reads only a CONFIRMED map carrying version 2's knowledge perspectives, so until the owner
 *                     confirms that map it answers empty; off, it answers empty always. Either way nothing about who
 *                     decides changes: nothing that allows or refuses a decision reads it
 * @param readProposed read the newest PROPOSED map with knowledge perspectives when none is confirmed
 *                     ({@code EDRAK_AUTHORITY_SHADOW_READ_PROPOSED}, default false). For EdrakDev, to see the shadow
 *                     work before the owner confirms; never on production, where a proposed map names no one
 */
@ConfigurationProperties(prefix = "edrak.authority-shadow")
public record AuthorityShadowProperties(Boolean enabled, Boolean readProposed) {

    public AuthorityShadowProperties {
        enabled = enabled == null || enabled;
        readProposed = readProposed != null && readProposed;
    }
}
