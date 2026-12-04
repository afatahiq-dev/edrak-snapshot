package com.isc.edrak.enrichment;

/**
 * EdrakQi will not describe this experience outside the boundary: it is above
 * the enrichment ceiling. Answered 422, and kept as a REFUSED {@code ENR-} row,
 * which travels with the exception so the answer can name it.
 */
public class EnrichmentRefusedException extends RuntimeException {

    private final EnrichmentService.Result refusal;

    public EnrichmentRefusedException(EnrichmentService.Result refusal) {
        super(refusal.failure());
        this.refusal = refusal;
    }

    public EnrichmentService.Result getRefusal() {
        return refusal;
    }

    public String getEnrichmentRef() {
        return refusal.publicId();
    }
}
