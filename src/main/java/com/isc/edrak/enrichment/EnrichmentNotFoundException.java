package com.isc.edrak.enrichment;

/** No enrichment request by this id that the reader may see: 404, the same answer for both. */
public class EnrichmentNotFoundException extends RuntimeException {

    public EnrichmentNotFoundException(String publicId) {
        super("No enrichment request " + publicId + ".");
    }
}
