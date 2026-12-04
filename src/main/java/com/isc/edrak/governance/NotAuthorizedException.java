package com.isc.edrak.governance;

/** Raised when a caller lacks the authority a governed action requires. */
public class NotAuthorizedException extends RuntimeException {

    public NotAuthorizedException(String message) {
        super(message);
    }
}
