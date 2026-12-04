package com.isc.edrak.component;

/**
 * No component, version or composition by that reference, or none the caller
 * is cleared to read. Answered alike (404), so a refusal does not confirm that
 * a classified component exists.
 */
public class ComponentNotFoundException extends RuntimeException {

    public ComponentNotFoundException(String reference) {
        super("No component for reference '%s'.".formatted(reference));
    }

    public ComponentNotFoundException(String reference, long version) {
        super("No version %d of component '%s'.".formatted(version, reference));
    }
}
