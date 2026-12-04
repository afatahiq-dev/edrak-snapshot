package com.isc.edrak.semantic.voyage;

import org.springframework.ai.embedding.EmbeddingOptions;

/**
 * Voyage's convention: {@code input_type} of {@code query} or
 * {@code document}, an API parameter carried as this provider's options.
 */
public record VoyageEmbeddingOptions(String inputType) implements EmbeddingOptions {

    @Override
    public String getModel() {
        return null;
    }

    @Override
    public Integer getDimensions() {
        return null;
    }
}
