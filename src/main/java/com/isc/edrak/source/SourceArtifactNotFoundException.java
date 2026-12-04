package com.isc.edrak.source;

/** Raised when a referenced source artifact or fragment does not exist. */
public class SourceArtifactNotFoundException extends RuntimeException {

    public SourceArtifactNotFoundException(String reference) {
        super("Source artifact not found: " + reference);
    }
}
