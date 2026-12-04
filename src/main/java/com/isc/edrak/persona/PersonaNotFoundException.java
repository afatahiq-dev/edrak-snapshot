package com.isc.edrak.persona;

public class PersonaNotFoundException extends RuntimeException {

    public PersonaNotFoundException(String reference) {
        super("No persona for reference '%s'.".formatted(reference));
    }

    public PersonaNotFoundException(String reference, long version) {
        super("No version %d of persona '%s'.".formatted(version, reference));
    }
}
