package com.isc.edrak.decision;

/** No decision record with that public id. */
public class DecisionNotFoundException extends RuntimeException {

    public DecisionNotFoundException(String reference) {
        super("No decision record %s.".formatted(reference));
    }
}
