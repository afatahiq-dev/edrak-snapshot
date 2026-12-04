package com.isc.edrak.knowledge;

/** Raised when a knowledge entry or an exact version does not exist. */
public class KnowledgeNotFoundException extends RuntimeException {

    public KnowledgeNotFoundException(String reference) {
        super("Knowledge not found: " + reference);
    }

    public KnowledgeNotFoundException(String publicId, long version) {
        super("Knowledge %s has no version %d.".formatted(publicId, version));
    }
}
