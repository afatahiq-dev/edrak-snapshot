package com.isc.edrak.api.dto;

import com.isc.edrak.common.Classification;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import java.time.LocalDate;

/**
 * A source document registered as provenance ({@code POST /api/v1/sources}): its content hash, where the bytes are,
 * who owns it and at what classification, and how its text was extracted. Knowledge cites its fragments.
 */
public record RegisterSourceRequest(
        @NotBlank @Pattern(regexp = "^[a-fA-F0-9]{64}$", message = "sha256 must be 64 hex characters")
        String sha256,
        @NotBlank String objectUri,
        @NotBlank String mimeType,
        String sourceDepartment,
        String businessOwner,
        @NotNull Classification classification,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        String extractionMethod,
        String extractionVersion) {
}
