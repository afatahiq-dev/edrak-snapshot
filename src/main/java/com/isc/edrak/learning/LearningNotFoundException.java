package com.isc.edrak.learning;

/** No learning with that reference. */
public class LearningNotFoundException extends RuntimeException {

    public LearningNotFoundException(String reference) {
        super("No learning %s.".formatted(reference));
    }

    public LearningNotFoundException(String reference, long version) {
        super("Learning %s has no version %d.".formatted(reference, version));
    }
}
