package com.isc.edrak.domain;

/**
 * No domain by that code, or none the caller is cleared to read. Answered
 * alike (404), so a refusal does not confirm that a classified one exists.
 */
public class DomainNotFoundException extends RuntimeException {

    public DomainNotFoundException(String code) {
        super("No domain with code '%s'.".formatted(code));
    }
}
