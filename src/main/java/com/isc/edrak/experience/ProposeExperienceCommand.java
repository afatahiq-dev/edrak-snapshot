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
        String ownerFunction,
        List<String> painRefs) {

    /**
     * Without the pains it is manufactured to remove: an experience proposed this way is refused unless the
     * experience already has a live pain on the record ({@link PainFirst}, the owner's rule of 11 December 2026).
     */
    public ProposeExperienceCommand(String code, String name, String intent, String trigger, List<String> preconditions,
                                    List<String> personaCodes, String desiredHumanOutcome,
                                    String desiredBusinessOutcome, List<String> principleCodes,
                                    Integer interactionBudget, List<String> capabilityRefs, List<String> patternCodes,
                                    List<String> knowledgeRefs, List<String> domainCodes,
                                    Classification classification, LocalDate effectiveFrom, LocalDate effectiveTo,
                                    String ownerFunction) {
        this(code, name, intent, trigger, preconditions, personaCodes, desiredHumanOutcome, desiredBusinessOutcome,
                principleCodes, interactionBudget, capabilityRefs, patternCodes, knowledgeRefs, domainCodes,
                classification, effectiveFrom, effectiveTo, ownerFunction, List.of());
    }

    /** The same proposal, naming the registered pains ({@code PAIN-}) it is manufactured to remove. */
    public ProposeExperienceCommand withPainRefs(List<String> pains) {
        return new ProposeExperienceCommand(code, name, intent, trigger, preconditions, personaCodes,
                desiredHumanOutcome, desiredBusinessOutcome, principleCodes, interactionBudget, capabilityRefs,
                patternCodes, knowledgeRefs, domainCodes, classification, effectiveFrom, effectiveTo, ownerFunction,
                pains);
    }

    public ProposeExperienceCommand {
        painRefs = painRefs == null ? List.of() : painRefs.stream()
                .filter(java.util.Objects::nonNull).map(String::strip).filter(r -> !r.isEmpty()).distinct().toList();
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

    /**
     * The record's own form, with the pains only when there are some: a tool call's replay compares this text, and a
     * retry of a proposal made before pains were named must still be recognised as the same call.
     */
    @Override
    public String toString() {
        return "ProposeExperienceCommand[code=" + code + ", name=" + name + ", intent=" + intent + ", trigger=" + trigger
                + ", preconditions=" + preconditions + ", personaCodes=" + personaCodes + ", desiredHumanOutcome="
                + desiredHumanOutcome + ", desiredBusinessOutcome=" + desiredBusinessOutcome + ", principleCodes="
                + principleCodes + ", interactionBudget=" + interactionBudget + ", capabilityRefs=" + capabilityRefs
                + ", patternCodes=" + patternCodes + ", knowledgeRefs=" + knowledgeRefs + ", domainCodes=" + domainCodes
                + ", classification=" + classification + ", effectiveFrom=" + effectiveFrom + ", effectiveTo="
                + effectiveTo + ", ownerFunction=" + ownerFunction
                + (painRefs.isEmpty() ? "" : ", painRefs=" + painRefs) + "]";
    }
}
