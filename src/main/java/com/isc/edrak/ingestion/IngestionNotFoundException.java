package com.isc.edrak.ingestion;

/** Raised when an ingestion job or proposal does not exist. */
public class IngestionNotFoundException extends RuntimeException {

    public IngestionNotFoundException(String reference) {
        super("Not found: " + reference);
    }
}
