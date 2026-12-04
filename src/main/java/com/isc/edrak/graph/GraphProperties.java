package com.isc.edrak.graph;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Cognitive graph settings.
 *
 * @param enabled       whether the graph is projected and traversed
 * @param expansionLimit how many neighbours one recall expansion may contribute
 */
@ConfigurationProperties(prefix = "edrak.graph")
public record GraphProperties(boolean enabled, int expansionLimit) {

    public GraphProperties {
        expansionLimit = expansionLimit <= 0 ? 25 : expansionLimit;
    }
}
