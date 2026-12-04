package com.isc.edrak.constitution;

/** No Constitution principle with that public id or code. */
public class PrincipleNotFoundException extends RuntimeException {

    public PrincipleNotFoundException(String reference) {
        super("No Constitution principle %s.".formatted(reference));
    }
}
