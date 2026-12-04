package com.isc.edrak.outcome;

import com.isc.edrak.common.Classification;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * A proposed definition of a metric (CC-3).
 *
 * @param unit        required. Two runtimes reporting one metric in seconds and
 *                    milliseconds produce numbers whose mean is not a quantity.
 * @param targetValue what the enterprise commits to, or null when it measures
 *                    without yet committing. Absence of a target is a real
 *                    state, and is not a target of zero.
 */
public record ProposeOutcomeCommand(
        String code,
        String name,
        String description,
        String unit,
        OutcomeDirection direction,
        BigDecimal targetValue,
        List<String> domainCodes,
        Classification classification,
        String ownerFunction,
        LocalDate effectiveFrom,
        List<String> personaCodes,
        List<String> successCriteria,
        String context) {

    /**
     * A metric with no one named (as before V167). Audit C-6 (goal §6.1): a human outcome names the personas it is
     * for, its success criteria and its context; each is optional, and a version that names none hashes as before.
     */
    public ProposeOutcomeCommand(String code, String name, String description, String unit, OutcomeDirection direction,
                                 BigDecimal targetValue, List<String> domainCodes, Classification classification,
                                 String ownerFunction, LocalDate effectiveFrom) {
        this(code, name, description, unit, direction, targetValue, domainCodes, classification, ownerFunction,
                effectiveFrom, null, null, null);
    }

    public ProposeOutcomeCommand {
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("An outcome definition needs a code.");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("An outcome definition needs a name.");
        }
        if (description == null || description.isBlank()) {
            throw new IllegalArgumentException(
                    "An outcome definition needs a description. A metric whose meaning lives in "
                            + "somebody's head is a number two teams will compute differently.");
        }
        if (unit == null || unit.isBlank()) {
            throw new IllegalArgumentException(
                    "An outcome definition needs a unit: '%s' has none, and values reported "
                            + "against it could not be compared.".formatted(code));
        }
        if (direction == null) {
            throw new IllegalArgumentException(
                    "An outcome definition needs a direction. Without one a value can be "
                            + "reported and never judged.");
        }
        if (direction == OutcomeDirection.INFORMATIONAL && targetValue != null) {
            throw new IllegalArgumentException(
                    ("'%s' is informational, so it cannot carry a target. A target on a metric "
                            + "nobody is trying to move manufactures pass and fail where neither "
                            + "applies.").formatted(code));
        }
        code = code.trim().toLowerCase(java.util.Locale.ROOT);
        unit = unit.trim();
        domainCodes = domainCodes == null ? List.of() : List.copyOf(domainCodes);
        classification = classification == null ? Classification.INTERNAL : classification;
        personaCodes = personaCodes == null ? List.of() : personaCodes.stream().filter(p -> p != null && !p.isBlank())
                .map(String::strip).distinct().toList();
        successCriteria = successCriteria == null ? List.of() : successCriteria.stream()
                .filter(c -> c != null && !c.isBlank()).map(String::strip).toList();
        context = context == null || context.isBlank() ? null : context.strip();
    }
}
