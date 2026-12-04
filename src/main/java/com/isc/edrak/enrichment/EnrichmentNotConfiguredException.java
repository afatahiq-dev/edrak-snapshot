package com.isc.edrak.enrichment;

/**
 * Enrichment cannot be asked from this instance: what is missing is named,
 * never a secret's value. An {@link IllegalStateException}, so the API answers
 * 409 — the request is fine, the instance is not ready for it.
 */
public class EnrichmentNotConfiguredException extends IllegalStateException {

    public EnrichmentNotConfiguredException(String reason) {
        super(reason);
    }
}
