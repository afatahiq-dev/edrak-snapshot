package com.isc.edrak.semantic.voyage;

import com.isc.edrak.semantic.InputTypeSupport;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;

import java.util.List;

/** Applies to the Voyage client and to nothing else. */
public final class VoyageInputTypeSupport implements InputTypeSupport {

    @Override
    public boolean supports(EmbeddingModel delegate) {
        return delegate instanceof VoyageEmbeddingModel;
    }

    @Override
    public EmbeddingRequest request(List<String> texts, String inputType) {
        return new EmbeddingRequest(texts, new VoyageEmbeddingOptions(inputType));
    }
}
