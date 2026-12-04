package com.isc.edrak.governance;

/** No authority assignment with that public id. */
public class AuthorityNotFoundException extends RuntimeException {

    public AuthorityNotFoundException(String reference) {
        super("No authority assignment %s.".formatted(reference));
    }
}
