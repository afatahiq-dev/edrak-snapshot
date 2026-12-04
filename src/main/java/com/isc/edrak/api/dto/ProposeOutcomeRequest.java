package com.isc.edrak.api.dto;

import com.isc.edrak.common.Classification;
import com.isc.edrak.outcome.OutcomeDirection;
import com.isc.edrak.outcome.ProposeOutcomeCommand;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * A proposed definition of a metric (CC-3).
 *
 * <p>{@code targetValue} is what the enterprise commits to. It is optional
 * because measuring something before committing to a level is a real and honest
 * state — but it is not the same as a target of zero, which is why it is null
 * rather than defaulted.
 */
public record ProposeOutcomeRequest(
        @NotBlank String code,
        @NotBlank String name,
        @NotBlank String description,
        @NotBlank String unit,
        @NotNull OutcomeDirection direction,
        BigDecimal targetValue,
        List<String> domainCodes,
        Classification classification,
        String ownerFunction,
        LocalDate effectiveFrom,
        // V167 (audit C-6), optional: the personas it is for, its success criteria in words, its context.
        List<String> personaCodes,
        List<String> successCriteria,
        String context) {

    public ProposeOutcomeCommand toCommand() {
        return new ProposeOutcomeCommand(code, name, description, unit, direction, targetValue,
                domainCodes, classification, ownerFunction, effectiveFrom, personaCodes, successCriteria, context);
    }
}
