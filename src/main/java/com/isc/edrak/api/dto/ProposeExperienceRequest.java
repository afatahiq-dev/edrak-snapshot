package com.isc.edrak.api.dto;

import com.isc.edrak.common.Classification;
import com.isc.edrak.experience.ProposeExperienceCommand;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PositiveOrZero;

import java.time.LocalDate;
import java.util.List;

/**
 * A proposed experience (specification section 12).
 *
 * <p>The four blank-checked fields are section 12's required ones. An
 * "experience" without a human outcome and a business outcome is a process
 * description, and the difference is what this repository exists to hold.
 */
public record ProposeExperienceRequest(
        @NotBlank String code,
        @NotBlank String name,
        @NotBlank String intent,
        String trigger,
        List<String> preconditions,
        List<String> personaCodes,
        @NotBlank String desiredHumanOutcome,
        @NotBlank String desiredBusinessOutcome,
        List<String> principleCodes,
        @PositiveOrZero Integer interactionBudget,
        List<String> capabilityRefs,
        List<String> patternCodes,
        List<String> knowledgeRefs,
        List<String> domainCodes,
        Classification classification,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        String ownerFunction,
        // The registered pains (PAIN-) it is manufactured to remove: required for a new experience (11 December 2026).
        List<String> painRefs) {

    public ProposeExperienceCommand toCommand() {
        return new ProposeExperienceCommand(code, name, intent, trigger, preconditions,
                personaCodes, desiredHumanOutcome, desiredBusinessOutcome, principleCodes,
                interactionBudget, capabilityRefs, patternCodes, knowledgeRefs, domainCodes,
                classification, effectiveFrom, effectiveTo, ownerFunction, painRefs);
    }
}
