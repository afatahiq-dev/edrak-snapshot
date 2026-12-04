package com.isc.edrak.semantic;

/**
 * Raised when the semantic index cannot be reached or updated.
 *
 * <p>Always a degraded-recall condition, never a data-integrity one: canonical
 * truth is in PostgreSQL and is unaffected by anything the index does
 * (ADR-001, section 19).
 */
public class SemanticIndexException extends RuntimeException {

    public SemanticIndexException(String message, Throwable cause) {
        super(message, cause);
    }
}
