package com.isc.edrak.ingestion;

/**
 * Raised when an upload is refused on type or size grounds (section 17:
 * "Validate type/security" is the first stage of the pipeline).
 */
public class UnsupportedSourceTypeException extends RuntimeException {

    public UnsupportedSourceTypeException(String message) {
        super(message);
    }
}
