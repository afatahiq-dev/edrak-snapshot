package com.isc.edrak.api.dto;

import com.isc.edrak.common.Classification;
import com.isc.edrak.pattern.ProposePatternCommand;
import jakarta.validation.constraints.NotBlank;

import java.time.LocalDate;
import java.util.List;

/** A proposed reusable pattern (section 12). */
public record ProposePatternRequest(
        @NotBlank String code,
        @NotBlank String name,
        @NotBlank String summary,
        String applicability,
        List<String> capabilityRefs,
        List<String> principleCodes,
        List<String> domainCodes,
        Classification classification,
        String ownerFunction,
        LocalDate effectiveFrom) {

    public ProposePatternCommand toCommand() {
        return new ProposePatternCommand(code, name, summary, applicability, capabilityRefs,
                principleCodes, domainCodes, classification, ownerFunction, effectiveFrom);
    }
}
