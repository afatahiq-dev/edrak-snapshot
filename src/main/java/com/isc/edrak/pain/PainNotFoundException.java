package com.isc.edrak.pain;

/**
 * No pain, version or pain edge by that reference, or none the caller is
 * cleared to read. The two are answered alike (404) so a refusal does not
 * confirm that a classified pain exists.
 */
public class PainNotFoundException extends RuntimeException {

    public PainNotFoundException(String reference) {
        super("No pain or pain relationship for reference '%s'.".formatted(reference));
    }

    public PainNotFoundException(String reference, long version) {
        super("No version %d of pain '%s'.".formatted(version, reference));
    }

    /** Said in full: something of a pain (a contest, say) that is not on the record. */
    public PainNotFoundException(String message, boolean said) {
        super(message);
    }
}
