package com.isc.edrak.outcome;

import java.util.List;

/**
 * An episode reports a metric the enterprise has not defined (CC-3).
 *
 * <p>Refused rather than accepted, which is the opposite of how the episode
 * itself is treated. An episode is an observation and is recorded as stated; a
 * metric code is not an observation but a reference to a standing definition,
 * and a reference to nothing is a typo. Accepting it would put a number in the
 * evidence base that no aggregate will ever include and nothing will ever
 * report as missing.
 */
public class UndefinedOutcomeException extends RuntimeException {

    private final List<String> codes;

    public UndefinedOutcomeException(List<String> codes) {
        super(("No confirmed outcome definition answers to %s. A metric code is a reference to "
                + "a standing definition — what it means, what it is measured in, which way is "
                + "better and what the enterprise commits to — so a code that names nothing is "
                + "a value nobody will ever aggregate. Define the outcome, or correct the code.")
                .formatted(String.join(", ", codes)));
        this.codes = List.copyOf(codes);
    }

    public List<String> getCodes() {
        return codes;
    }
}
