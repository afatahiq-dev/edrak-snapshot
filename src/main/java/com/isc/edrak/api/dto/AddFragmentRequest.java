package com.isc.edrak.api.dto;

import com.isc.edrak.source.LocatorType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * @param locator where the span is in the artifact, on one line: a locator is
 *                quoted to the model beside the excerpt, so it holds no line
 *                breaks or other control characters, and stays short.
 */
public record AddFragmentRequest(
        @NotNull LocatorType locatorType,
        @NotBlank
        @Size(min = 1, max = 200, message = "locator must be 1 to 200 characters")
        @Pattern(regexp = "^[^\\p{Cc}\\p{Zl}\\p{Zp}]*$", message = "locator must be one line, without control characters")
        String locator,
        String excerpt,
        String extractionMethod,
        String extractionVersion) {
}
