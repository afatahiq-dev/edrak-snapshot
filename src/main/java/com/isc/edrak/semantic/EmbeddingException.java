package com.isc.edrak.semantic;

/**
 * Raised when the configured embedding provider cannot produce a vector.
 *
 * <p>Distinct from {@link SemanticIndexException}, which says the index is
 * unreachable. This says the text was never turned into a vector at all, so
 * there is nothing to write and nothing to search with.
 *
 * <p>It is always thrown and never swallowed. A provider outage must not fall
 * back to another model: vectors from two profiles are not comparable, so a
 * fallback would write points that look valid, sit alongside the real ones and
 * quietly answer every future query with noise. Failing leaves the projection
 * record in {@code FAILED}, which the outbox retries and section 25 alerts on —
 * a degraded projection that something notices, rather than a poisoned index
 * that nothing does.
 */
public class EmbeddingException extends RuntimeException {

    public EmbeddingException(String message) {
        super(message);
    }

    public EmbeddingException(String message, Throwable cause) {
        super(message, cause);
    }
}
