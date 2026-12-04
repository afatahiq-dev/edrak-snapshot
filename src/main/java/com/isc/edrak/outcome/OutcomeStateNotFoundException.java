package com.isc.edrak.outcome;

/** Raised when no outcome in the register is written that way. */
public class OutcomeStateNotFoundException extends RuntimeException {

    public OutcomeStateNotFoundException(String reference) {
        super("Outcome not found: " + reference);
    }
}
