package com.isc.edrak.opportunity;

/** No opportunity has this ref (404). */
public class OpportunityNotFoundException extends RuntimeException {

    public OpportunityNotFoundException(String publicId) {
        super("No opportunity " + publicId + ".");
    }
}
