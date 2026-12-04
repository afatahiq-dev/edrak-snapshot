package com.isc.edrak.api.dto;

import com.isc.edrak.common.Classification;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import java.time.LocalDate;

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
