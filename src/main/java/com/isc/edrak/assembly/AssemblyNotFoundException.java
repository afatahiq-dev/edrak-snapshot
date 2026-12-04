package com.isc.edrak.assembly;

/** No assembly for that reference. */
public class AssemblyNotFoundException extends RuntimeException {

    public AssemblyNotFoundException(String reference) {
        super("No assembly %s.".formatted(reference));
    }

    public AssemblyNotFoundException(String reference, long version) {
        super("Assembly %s has no version %d.".formatted(reference, version));
    }
}
