package com.isc.edrak.session.landscape;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The service landscape move in a Nawaar conversation (owner, 22 October 2026; ADR-078).
 *
 * @param enabled EdrakQi drives a business agent's conversation through the domain's service landscape: the
 *                {@code LANDSCAPE} move names one gap at a time — a service nothing links to another, a pattern
 *                that does not say who pays whom or how it settles, a pain tied to no service, too few services.
 *                On unless set false ({@code EDRAK_NEXT_MOVE_LANDSCAPE_ENABLED})
 */
@ConfigurationProperties(prefix = "edrak.next-move.landscape")
public record LandscapeProperties(Boolean enabled) {

    public LandscapeProperties {
        enabled = enabled == null || enabled;
    }
}
