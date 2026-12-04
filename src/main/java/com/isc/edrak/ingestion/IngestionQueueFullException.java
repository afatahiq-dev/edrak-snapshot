package com.isc.edrak.ingestion;

import java.time.Duration;

/**
 * The queued pipeline cannot take another job right now. Thrown before the
 * upload is recorded, so nothing is left behind; the caller is told when to
 * try again rather than made to wait on the request thread.
 */
public class IngestionQueueFullException extends RuntimeException {

    private final Duration retryAfter;

    public IngestionQueueFullException(Duration retryAfter) {
        super("The ingestion queue is full; try again in %d seconds.".formatted(retryAfter.toSeconds()));
        this.retryAfter = retryAfter;
    }

    public Duration retryAfter() {
        return retryAfter;
    }
}
