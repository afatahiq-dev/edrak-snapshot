package com.isc.edrak.pattern;

/** No experience pattern with that public id or code. */
public class PatternNotFoundException extends RuntimeException {

    public PatternNotFoundException(String reference) {
        super("No experience pattern %s.".formatted(reference));
    }
}
