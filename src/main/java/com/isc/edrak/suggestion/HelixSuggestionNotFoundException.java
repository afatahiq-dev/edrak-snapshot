package com.isc.edrak.suggestion;

/**
 * No Helix suggestion by that reference, or none the caller may read. The two
 * are answered alike (404) so a refusal does not confirm that a classified
 * suggestion exists.
 */
public class HelixSuggestionNotFoundException extends RuntimeException {

    public HelixSuggestionNotFoundException(String reference) {
        super("No Helix suggestion for reference '%s'.".formatted(reference));
    }
}
