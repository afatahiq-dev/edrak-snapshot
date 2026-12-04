package com.isc.edrak.capabilitycontext;

public class CompatibilityNotFoundException extends RuntimeException {

    public CompatibilityNotFoundException(String reference) {
        super("No capability compatibility declaration '%s'.".formatted(reference));
    }
}
