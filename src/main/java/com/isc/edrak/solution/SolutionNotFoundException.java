package com.isc.edrak.solution;

/**
 * No solution by that reference, or none the caller is cleared to read.
 * Answered alike (404), so a refusal does not confirm that a classified one
 * exists.
 */
public class SolutionNotFoundException extends RuntimeException {

    public SolutionNotFoundException(String reference) {
        super("No solution for reference '%s'.".formatted(reference));
    }

    public SolutionNotFoundException(String reference, long version) {
        super("No version %d of '%s'.".formatted(version, reference));
    }
}
