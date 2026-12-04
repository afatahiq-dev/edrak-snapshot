package com.isc.edrak.api.dto;

import com.isc.edrak.capabilitycontext.CompatibilityKind;
import com.isc.edrak.capabilitycontext.DeclareCompatibilityCommand;
import com.isc.edrak.common.Classification;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.util.List;

/**
 * A declaration about composing two capabilities (CC-8).
 *
 * <p>The order of the two is not significant. Compatibility is symmetric, and
 * the pair is normalised on the way in so that a second declaration written the
 * other way round is recognised as being about the same fact.
 */
public record DeclareCompatibilityRequest(
        @NotBlank String firstCapability,
        @NotBlank String secondCapability,
        @NotNull CompatibilityKind kind,
        @NotBlank String reason,
        List<String> conditions,
        List<String> evidenceRefs,
        List<String> domainCodes,
        Classification classification,
        String ownerFunction) {

    public DeclareCompatibilityCommand toCommand() {
        return new DeclareCompatibilityCommand(firstCapability, secondCapability, kind, reason,
                conditions, evidenceRefs, domainCodes, classification, ownerFunction);
    }
}
