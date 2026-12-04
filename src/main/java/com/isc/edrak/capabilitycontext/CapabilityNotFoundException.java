package com.isc.edrak.capabilitycontext;

/** Raised when a referenced capability is not cached in Edrak. */
public class CapabilityNotFoundException extends RuntimeException {

    public CapabilityNotFoundException(String reference) {
        super("Capability not found: " + reference);
    }
}
