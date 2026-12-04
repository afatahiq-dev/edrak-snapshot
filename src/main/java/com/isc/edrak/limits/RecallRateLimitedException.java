package com.isc.edrak.limits;

/**
 * The caller recalled faster than their credential allows. Carries what a
 * 429 needs; the MCP tool surfaces the same message as a tool error.
 */
public class RecallRateLimitedException extends RuntimeException {

    private final long retryAfterSeconds;

    public RecallRateLimitedException(String subject, double permitsPerSecond, int burst, long retryAfterSeconds) {
        super(("Recall rate limit exceeded for %s: %s recalls per second, burst %d. "
                + "Retry after %d second(s).").formatted(subject, formatted(permitsPerSecond), burst,
                retryAfterSeconds));
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }

    private static String formatted(double rate) {
        return rate == Math.rint(rate) ? String.valueOf((long) rate) : String.valueOf(rate);
    }
}
