package com.isc.edrak.objective;

public class ObjectiveNotFoundException extends RuntimeException {

    public ObjectiveNotFoundException(String reference) {
        super("No Interaction Objective %s.".formatted(reference));
    }

    public ObjectiveNotFoundException(String reference, int version) {
        super("No Interaction Objective %s version %d.".formatted(reference, version));
    }
}
