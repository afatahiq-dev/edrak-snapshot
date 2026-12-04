package com.isc.edrak.enrichment;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Whether EdrakQi keeps one Helix thread per subject (ADR-053 amendment 4; owner, 20 October 2026: "stateful
 * rather than stateless"). Configuration, not governed text.
 *
 * @param stateful    whether asks and feedback about one experience or pain continue that subject's thread
 *                    ({@code EDRAK_HELIX_THREADS_STATEFUL}, default false: one thread per ask, as before)
 * @param maxMessages messages EdrakQi sends into one thread before it is retired and the next ask opens a fresh one
 *                    ({@code EDRAK_HELIX_THREADS_MAX_MESSAGES}, default 30)
 */
@ConfigurationProperties(prefix = "edrak.helix.threads")
public record HelixThreadProperties(Boolean stateful, Integer maxMessages) {

    public HelixThreadProperties {
        stateful = stateful != null && stateful;
        maxMessages = maxMessages == null ? 30 : Math.max(1, maxMessages);
    }

    /** The defaults: one thread per ask, 30 messages a thread when stateful. */
    public static HelixThreadProperties defaults() {
        return new HelixThreadProperties(null, null);
    }
}
