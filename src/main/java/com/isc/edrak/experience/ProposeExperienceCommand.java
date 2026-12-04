package com.isc.edrak.experience;

import com.isc.edrak.common.Classification;

import java.time.LocalDate;
import java.util.List;

/**
 * What a caller must supply to propose an experience (specification section 12).
 *
 * <p>The four required fields are the ones without which the record is not an
 * experience: what it is called, what it is for, what the person gets, and what
 * the business gets. Section 12 marks the human and business outcomes as
 * required for a reason — an "experience" recorded without them is a process
 * description, and the difference is the whole point of this repository.
 *
 * <p>The lists default to empty rather than being mandatory. An experience
 * proposed before anyone has decided which capabilities compose it is a normal
 * intermediate state; one proposed without an intent is not.
 */
public record ProposeExperienceCommand(
        String code,
        String name,
        String intent,
        String trigger,
        List<String> preconditions,
        List<String> personaCodes,
        String desiredHumanOutcome,
        String desiredBusinessOutcome,
        List<String> principleCodes,
        Integer interactionBudget,
        List<String> capabilityRefs,
        List<String> patternCodes,
        List<String> knowledgeRefs,
        List<String> domainCodes,
        Classification classification,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        String ownerFunction) {

    public ProposeExperienceCommand {
        preconditions = preconditions == null ? List.of() : List.copyOf(preconditions);
        personaCodes = personaCodes == null ? List.of() : List.copyOf(personaCodes);
        principleCodes = principleCodes == null ? List.of() : List.copyOf(principleCodes);
        capabilityRefs = capabilityRefs == null ? List.of() : List.copyOf(capabilityRefs);
        patternCodes = patternCodes == null ? List.of() : List.copyOf(patternCodes);
        knowledgeRefs = knowledgeRefs == null ? List.of() : List.copyOf(knowledgeRefs);
        domainCodes = domainCodes == null ? List.of() : List.copyOf(domainCodes);
        classification = classification == null ? Classification.INTERNAL : classification;
        if (interactionBudget != null && interactionBudget < 0) {
            throw new IllegalArgumentException(
                    "An interaction budget cannot be negative; omit it if it is not yet known.");
        }
    }
}
