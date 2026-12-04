package com.isc.edrak.wire;

import java.time.Instant;
import java.util.UUID;

/**
 * One exchange, already made safe to keep.
 *
 * <p>Redacted and capped on the request thread before it is handed on, for two
 * reasons: a payload must never leave the request carrying a credential even
 * briefly, and capping early means the recorder's queue holds bounded rows
 * rather than whatever a fifty-object recall returned. The queue is the thing
 * that must not grow.
 */
public record WireRow(UUID id, Instant occurredAt, String channel, String direction, String toolName,
                      String callerSubject, String actorType, String agentId, String sessionPublicId,
                      String mcpSessionId, String correlationId, String endpointName,
                      String outcome, String errorText, long durationMs,
                      String requestBody, String responseBody,
                      long requestBytes, long responseBytes, boolean truncated, Integer statusCode) {

    /** What the row's names and ids cost besides its bodies, as a round figure. */
    private static final long FIXED = 512;

    /**
     * Roughly what the row holds while it waits, in characters. The queue is
     * bounded by this as well as by count: with a mebibyte kept per side, ten
     * thousand rows could be twenty gibibytes, and a bound in rows alone would
     * no longer be a bound.
     */
    long weight() {
        return FIXED + length(requestBody) + length(responseBody) + length(errorText);
    }

    private static long length(String text) {
        return text == null ? 0 : text.length();
    }
}
