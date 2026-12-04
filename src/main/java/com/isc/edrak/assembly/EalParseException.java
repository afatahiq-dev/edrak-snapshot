package com.isc.edrak.assembly;

/**
 * The text is not an EAL document at all (section 14).
 *
 * <p>Distinct from a validation failure: a document that cannot be parsed has
 * no findings to report, because there is nothing yet to check.
 */
public class EalParseException extends RuntimeException {

    public EalParseException(String message) {
        super(message);
    }

    public EalParseException(String message, Throwable cause) {
        super(message, cause);
    }
}
