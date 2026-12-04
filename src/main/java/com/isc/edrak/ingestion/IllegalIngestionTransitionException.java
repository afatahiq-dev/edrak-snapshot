package com.isc.edrak.ingestion;

/** Raised when a pipeline stage is reached out of order (section 8.2). */
public class IllegalIngestionTransitionException extends RuntimeException {

    public IllegalIngestionTransitionException(String publicId, IngestionState from,
                                               IngestionState to) {
        super("Ingestion %s cannot move from %s to %s.".formatted(publicId, from, to));
    }
}
