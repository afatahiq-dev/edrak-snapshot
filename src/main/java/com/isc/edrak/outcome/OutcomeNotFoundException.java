package com.isc.edrak.outcome;

public class OutcomeNotFoundException extends RuntimeException {

    public OutcomeNotFoundException(String reference) {
        super("No outcome definition for reference '%s'.".formatted(reference));
    }

    public OutcomeNotFoundException(String reference, long version) {
        super("No version %d of outcome definition '%s'.".formatted(version, reference));
    }
}
