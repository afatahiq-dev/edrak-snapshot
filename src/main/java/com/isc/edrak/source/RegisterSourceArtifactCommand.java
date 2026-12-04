package com.isc.edrak.source;

import com.isc.edrak.common.Classification;

import java.time.LocalDate;

/**
 * Registration of source metadata.
 *
 * <p>The upload fields are populated by the ingestion pipeline (M2) and left
 * null when only metadata is registered, which is still a legitimate way to
 * record an artifact held elsewhere.
 */
public record RegisterSourceArtifactCommand(
        String sha256,
        String objectUri,
        String mimeType,
        String sourceDepartment,
        String businessOwner,
        Classification classification,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        String extractionMethod,
        String extractionVersion,
        String originalFilename,
        Long sizeBytes,
        String storageVersionId) {

    /** Metadata-only registration, with no stored upload behind it. */
    public static RegisterSourceArtifactCommand metadataOnly(
            String sha256, String objectUri, String mimeType, String sourceDepartment,
            String businessOwner, Classification classification, LocalDate effectiveFrom,
            LocalDate effectiveTo, String extractionMethod, String extractionVersion) {
        return new RegisterSourceArtifactCommand(sha256, objectUri, mimeType, sourceDepartment,
                businessOwner, classification, effectiveFrom, effectiveTo, extractionMethod,
                extractionVersion, null, null, null);
    }
}
