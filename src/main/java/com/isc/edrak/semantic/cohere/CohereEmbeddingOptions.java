package com.isc.edrak.semantic.cohere;

import org.springframework.ai.embedding.EmbeddingOptions;

/**
 * Cohere's convention, carried the way Spring AI carries provider options:
 * the input type is an API parameter, not text, and there is no vendor-neutral
 * field for it. This is the options class the adapter's {@code input-type:}
 * convention reaches through {@link CohereInputTypeSupport}.
 *
 * @param inputType {@code search_query}, {@code search_document}, or whatever
 *                  Cohere names its types; passed through verbatim
 */
public record CohereEmbeddingOptions(String inputType) implements EmbeddingOptions {

    @Override
    public String getModel() {
        return null;
    }

    @Override
    public Integer getDimensions() {
        return null;
    }
}
