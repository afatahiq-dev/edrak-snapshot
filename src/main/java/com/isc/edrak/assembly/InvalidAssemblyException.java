package com.isc.edrak.assembly;

import java.util.List;

/**
 * An assembly that does not satisfy section 14.1 cannot be confirmed.
 *
 * <p>Carries the errors rather than a summary: the caller is being told to fix
 * the document, and "invalid" without the list is not something anyone can act
 * on.
 */
public class InvalidAssemblyException extends RuntimeException {

    private final transient List<EalFinding> errors;

    public InvalidAssemblyException(String reference, List<EalFinding> errors) {
        super("Assembly %s does not satisfy section 14.1 and cannot be confirmed: %s"
                .formatted(reference, errors.stream()
                        .map(EalFinding::message)
                        .reduce((a, b) -> a + " " + b)
                        .orElse("no detail")));
        this.errors = List.copyOf(errors);
    }

    public List<EalFinding> errors() {
        return errors;
    }
}
