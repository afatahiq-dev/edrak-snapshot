package com.isc.edrak.certification;

/** No certification by that ref, or none the caller may read. */
public class CertificationNotFoundException extends RuntimeException {

    public CertificationNotFoundException(String ref) {
        super("No certification " + ref + ".");
    }
}
