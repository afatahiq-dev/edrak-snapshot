package com.isc.edrak.pattern;

import com.isc.edrak.common.Classification;

import java.time.LocalDate;
import java.util.List;

/** A proposed reusable pattern, or a revision of one (section 12). */
public record ProposePatternCommand(
        String code,
        String name,
        String summary,
        String applicability,
        List<String> capabilityRefs,
        List<String> principleCodes,
        List<String> domainCodes,
        Classification classification,
        String ownerFunction,
        LocalDate effectiveFrom) {

    public ProposePatternCommand {
        capabilityRefs = capabilityRefs == null ? List.of() : List.copyOf(capabilityRefs);
        principleCodes = principleCodes == null ? List.of() : List.copyOf(principleCodes);
        domainCodes = domainCodes == null ? List.of() : List.copyOf(domainCodes);
        classification = classification == null ? Classification.INTERNAL : classification;
    }
}
