package com.isc.edrak.semantic.cohere;

import com.isc.edrak.semantic.InputTypeSupport;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;

import java.util.List;

/**
 * Applies only to the Cohere client, so a second provider's model on the same
 * classpath cannot be handed Cohere's options by mistake.
 */
public final class CohereInputTypeSupport implements InputTypeSupport {

    @Override
    public boolean supports(EmbeddingModel delegate) {
        return delegate instanceof CohereEmbeddingModel;
    }

    @Override
    public EmbeddingRequest request(List<String> texts, String inputType) {
        return new EmbeddingRequest(texts, new CohereEmbeddingOptions(inputType));
    }
}
