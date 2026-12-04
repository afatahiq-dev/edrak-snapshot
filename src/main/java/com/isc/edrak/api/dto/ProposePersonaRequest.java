package com.isc.edrak.api.dto;

import com.isc.edrak.common.Classification;
import com.isc.edrak.persona.ActorType;
import com.isc.edrak.persona.ProposePersonaCommand;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.time.LocalDate;
import java.util.List;

/**
 * A proposed definition of an audience (CC-2, section 12).
 *
 * <p>{@code constraints} is the field worth filling in. Goals describe the
 * opportunity; constraints describe what a design has to work around, and a
 * design that never saw them will breach them by default.
 */
public record ProposePersonaRequest(
        @NotBlank String code,
        @NotBlank String name,
        @NotNull ActorType actorType,
        @NotBlank String description,
        List<String> goals,
        List<String> constraints,
        List<String> preferredLanguages,
        List<String> domainCodes,
        Classification classification,
        String ownerFunction,
        LocalDate effectiveFrom) {

    public ProposePersonaCommand toCommand() {
        return new ProposePersonaCommand(code, name, actorType, description, goals, constraints,
                preferredLanguages, domainCodes, classification, ownerFunction, effectiveFrom);
    }
}
