package com.isc.edrak.outcome;

import java.util.List;

/**
 * A proposal that a word name an outcome for the whole enterprise.
 *
 * <p>The description is mandatory and the validation is here rather than in a
 * bean-validation annotation because the rule is about the register, not about
 * a request body: a nameless or undescribed outcome would be a canonical
 * identity nobody can argue with, which is worse than no identity at all.
 */
public record RegisterOutcomeStateCommand(String code, String name, String description,
                                          List<String> domainCodes) {

    public RegisterOutcomeStateCommand {
        require(code, "An outcome needs the word it is written as.");
        require(name, "An outcome needs a name a person can read.");
        require(description, "An outcome needs to say what has to be true for it to hold.");
        if (OutcomeWord.normalise(code).isEmpty()) {
            throw new IllegalArgumentException(
                    "'%s' has no letters or digits in it, so nothing could ever match it."
                            .formatted(code));
        }
        domainCodes = domainCodes == null ? List.of() : List.copyOf(domainCodes);
    }

    private static void require(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(message);
        }
    }
}
