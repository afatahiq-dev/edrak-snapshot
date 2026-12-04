package com.isc.edrak.access;

public class AgentKeyNotFoundException extends RuntimeException {
    public AgentKeyNotFoundException(String publicId) {
        super("No agent key " + publicId + ".");
    }
}
