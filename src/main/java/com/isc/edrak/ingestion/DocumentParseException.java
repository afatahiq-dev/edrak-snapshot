package com.isc.edrak.ingestion;

/** Raised when an original cannot be read. The job fails; the artifact survives. */
public class DocumentParseException extends RuntimeException {

    public DocumentParseException(String message, Throwable cause) {
        super(message, cause);
    }
}
