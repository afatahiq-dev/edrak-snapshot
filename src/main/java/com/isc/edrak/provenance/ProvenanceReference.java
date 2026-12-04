package com.isc.edrak.provenance;

import java.util.UUID;

/**
 * One step of the answer to "why does Edrak believe this?" (section 7):
 * the claim, the artifact it came from, and the exact span inside it.
 */
public record ProvenanceReference(
        UUID fragmentId,
        UUID artifactId,
        String artifactPublicId,
        String artifactSha256,
        String objectUri,
        String locatorType,
        String locator,
        String excerpt,
        String extractionMethod,
        String extractionVersion) {
}
