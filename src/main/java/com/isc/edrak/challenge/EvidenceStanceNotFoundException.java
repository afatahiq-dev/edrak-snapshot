package com.isc.edrak.challenge;

/** No evidence stance by that reference, or none the reader is cleared for: alike. */
public class EvidenceStanceNotFoundException extends RuntimeException {

    public EvidenceStanceNotFoundException(String ref) {
        super("No evidence stance " + ref + ".");
    }
}
