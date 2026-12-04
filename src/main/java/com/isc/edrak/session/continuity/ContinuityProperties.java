package com.isc.edrak.session.continuity;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Continuity across channels at the opening (ADR-091).
 *
 * @param enabled    the sync of a linked person's conversation carries what they left open elsewhere
 *                   ({@code EDRAK_CONTINUITY_ENABLED}, default true). Off, nothing is read or said
 * @param most       how many initiations one answer carries, newest first ({@code EDRAK_CONTINUITY_MOST}, default 5)
 * @param quoteChars how much of the person's own first words a conversation with nothing filed is recalled by
 *                   (default 120)
 * @param refresh    the least time between two reads for one conversation: a sync is a hot path (default 30 seconds)
 */
@ConfigurationProperties(prefix = "edrak.continuity")
public record ContinuityProperties(Boolean enabled, Integer most, Integer quoteChars, Duration refresh) {

    public static final int DEFAULT_MOST = 5;

    public ContinuityProperties {
        enabled = enabled == null || enabled;
        most = most == null || most < 1 ? DEFAULT_MOST : Math.min(most, 20);
        quoteChars = quoteChars == null || quoteChars < 20 ? 120 : quoteChars;
        refresh = refresh == null || refresh.isNegative() ? Duration.ofSeconds(30) : refresh;
    }

    /** The defaults: on, five, 120 characters, 30 seconds. */
    public static ContinuityProperties defaults() {
        return new ContinuityProperties(null, null, null, null);
    }
}
