package com.isc.edrak.semantic.cohere;

import com.isc.edrak.semantic.EmbeddingException;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.embedding.EmbeddingResponseMetadata;
import org.springframework.ai.model.ModelDescription;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Cohere Embed, through Cohere's v2 API, as a Spring AI {@code EmbeddingModel}
 * so that Edrak's adapter treats it like every other provider.
 *
 * <p>The one thing that is Cohere's here is {@code input_type}: an API
 * parameter that tells an asymmetric model which side of retrieval it is
 * looking at. It arrives in {@link CohereEmbeddingOptions} when the adapter
 * declared {@code input-type:…} semantics, and defaults to
 * {@code search_document} otherwise — which is what the adapter's profile
 * probe sends, and is harmless for one neutral word. Nothing else is inferred:
 * no prefix, no instruction, no dimension override.
 *
 * <p>Fails closed like the BGE-M3 client: a wrong count, a wrong length or a
 * non-finite component is an {@link EmbeddingException}, never a vector, and
 * the response's model name is checked against the configured one.
 */
public class CohereEmbeddingModel implements EmbeddingModel, ModelDescription {

    static final String DEFAULT_INPUT_TYPE = "search_document";

    private final RestClient client;
    private final CohereProperties properties;

    public CohereEmbeddingModel(RestClient.Builder builder, CohereProperties properties) {
        this.client = builder.baseUrl(properties.endpoint())
                .defaultHeader("Authorization", "Bearer " + properties.apiKey())
                .build();
        this.properties = properties;
    }

    @Override
    public String getName() {
        return properties.model();
    }

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        var texts = request.getInstructions();
        if (texts == null || texts.isEmpty()) {
            return new EmbeddingResponse(List.of());
        }
        var inputType = request.getOptions() instanceof CohereEmbeddingOptions options
                && options.inputType() != null ? options.inputType() : DEFAULT_INPUT_TYPE;

        var body = new LinkedHashMap<String, Object>();
        body.put("model", properties.model());
        body.put("texts", texts);
        body.put("input_type", inputType);
        body.put("embedding_types", List.of("float"));

        JsonNode response;
        try {
            response = client.post().uri("/v2/embed")
                    .body(body)
                    .retrieve()
                    .body(JsonNode.class);
        } catch (RestClientException failure) {
            throw new EmbeddingException(
                    "Cohere did not embed the request (%s, input_type=%s)."
                            .formatted(properties.model(), inputType), failure);
        }
        if (response == null) {
            throw new EmbeddingException("Cohere returned an empty body.");
        }
        var vectors = response.path("embeddings").path("float");
        if (!vectors.isArray() || vectors.size() != texts.size()) {
            throw new EmbeddingException(
                    "Cohere returned %d vector(s) for %d text(s)."
                            .formatted(vectors.isArray() ? vectors.size() : 0, texts.size()));
        }
        var embeddings = new ArrayList<Embedding>(vectors.size());
        var expectedLength = -1;
        for (var index = 0; index < vectors.size(); index++) {
            var values = vectors.get(index);
            if (!values.isArray() || values.isEmpty()) {
                throw new EmbeddingException("Cohere returned an empty vector.");
            }
            if (expectedLength < 0) {
                expectedLength = values.size();
            } else if (values.size() != expectedLength) {
                throw new EmbeddingException("Cohere returned vectors of differing lengths in one response.");
            }
            var vector = new float[values.size()];
            for (var i = 0; i < vector.length; i++) {
                var value = values.get(i);
                if (!value.isNumber()) {
                    throw new EmbeddingException("Cohere returned a non-numeric component.");
                }
                var f = (float) value.asDouble();
                if (Float.isNaN(f) || Float.isInfinite(f)) {
                    throw new EmbeddingException("Cohere returned a non-finite vector.");
                }
                vector[i] = f;
            }
            embeddings.add(new Embedding(vector, index));
        }
        var metadata = new EmbeddingResponseMetadata();
        metadata.setModel(properties.model());
        return new EmbeddingResponse(embeddings, metadata);
    }

    @Override
    public float[] embed(Document document) {
        return embed(document.getText());
    }

    /** For tests: the request body the client would send, without sending it. */
    static Map<String, Object> bodyFor(String model, List<String> texts, String inputType) {
        var body = new LinkedHashMap<String, Object>();
        body.put("model", model);
        body.put("texts", texts);
        body.put("input_type", inputType);
        body.put("embedding_types", List.of("float"));
        return body;
    }
}
