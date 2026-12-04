package com.isc.edrak.session;

public class SessionNotFoundException extends RuntimeException {
    public SessionNotFoundException(String publicId) {
        super("No agent session " + publicId + " is known.");
    }
}
