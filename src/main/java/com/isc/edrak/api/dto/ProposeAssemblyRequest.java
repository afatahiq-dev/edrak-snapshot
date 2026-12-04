package com.isc.edrak.api.dto;

import com.isc.edrak.common.Classification;
import jakarta.validation.constraints.NotBlank;

import java.time.LocalDate;

/**
 * An EAL document being proposed or validated (section 14).
 *
 * <p>The document is a string, not a structure. Section 6.1 makes the EAL text
 * canonical, so what is stored and hashed has to be exactly what the author
 * wrote — round-tripping it through a DTO would make the confirmed record
 * Edrak's rendering of their intent rather than their statement of it.
 */
public record ProposeAssemblyRequest(
        @NotBlank String ealDocument,
        Classification classification,
        String ownerFunction,
        LocalDate effectiveFrom) {
}
