package com.isc.edrak.semantic;

/**
 * A question that was not sent to the embedding provider because it is above the ceiling ({@link QueryCeiling}).
 *
 * <p>An {@link EmbeddingException}, so every caller that already falls back to lexical search when the provider cannot
 * embed does the same here. It is not an outage: a caller with a circuit breaker does not count it as a failure.
 */
public class EmbeddingWithheldException extends EmbeddingException {

    public EmbeddingWithheldException(String message) {
        super(message);
    }
}
