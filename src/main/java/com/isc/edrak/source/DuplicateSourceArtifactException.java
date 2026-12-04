package com.isc.edrak.source;

/** Raised when an artifact with the same SHA-256 is already registered (section 7). */
public class DuplicateSourceArtifactException extends RuntimeException {

    private final String existingPublicId;

    public DuplicateSourceArtifactException(String sha256, String existingPublicId) {
        super("Source artifact with sha256 %s is already registered as %s."
                .formatted(sha256, existingPublicId));
        this.existingPublicId = existingPublicId;
    }

    public String getExistingPublicId() {
        return existingPublicId;
    }
}
