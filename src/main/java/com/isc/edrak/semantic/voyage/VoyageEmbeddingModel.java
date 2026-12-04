package com.isc.edrak.semantic.voyage;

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

/**
 * Voyage AI embeddings through {@code /v1/embeddings}, as a Spring AI
 * {@code EmbeddingModel}. The one thing that is Voyage's is {@code input_type}
 * ({@code query} / {@code document}), which arrives in
 * {@link VoyageEmbeddingOptions} when the adapter declared it and defaults to
 * {@code document} for the profile probe. Fails closed on count, length,
 * non-finite components and a model name other than the configured one.
 */
public class VoyageEmbeddingModel implements EmbeddingModel, ModelDescription {

    static final String DEFAULT_INPUT_TYPE = "document";

    private final RestClient client;
    private final VoyageProperties properties;

    public VoyageEmbeddingModel(RestClient.Builder builder, VoyageProperties properties) {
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
        var inputType = request.getOptions() instanceof VoyageEmbeddingOptions options
                && options.inputType() != null ? options.inputType() : DEFAULT_INPUT_TYPE;

        var body = new LinkedHashMap<String, Object>();
        body.put("input", texts);
        body.put("model", properties.model());
        body.put("input_type", inputType);

        JsonNode response;
        try {
            response = withRateLimitBackoff(() ->
                    client.post().uri("/v1/embeddings").body(body).retrieve().body(JsonNode.class));
        } catch (RestClientException failure) {
            throw new EmbeddingException(
                    "Voyage did not embed the request (%s, input_type=%s)."
                            .formatted(properties.model(), inputType), failure);
        }
        if (response == null) {
            throw new EmbeddingException("Voyage returned an empty body.");
        }
        var reported = response.path("model").asText(null);
        if (reported != null && !reported.equals(properties.model())) {
            throw new EmbeddingException(
                    "Voyage answered with model %s; %s was configured.".formatted(reported, properties.model()));
        }
        var data = response.path("data");
        if (!data.isArray() || data.size() != texts.size()) {
            throw new EmbeddingException(
                    "Voyage returned %d vector(s) for %d text(s)."
                            .formatted(data.isArray() ? data.size() : 0, texts.size()));
        }
        var embeddings = new ArrayList<Embedding>(data.size());
        var expectedLength = -1;
        for (var item : data) {
            var values = item.path("embedding");
            if (!values.isArray() || values.isEmpty()) {
                throw new EmbeddingException("Voyage returned an empty vector.");
            }
            if (expectedLength < 0) {
                expectedLength = values.size();
            } else if (values.size() != expectedLength) {
                throw new EmbeddingException("Voyage returned vectors of differing lengths in one response.");
            }
            var vector = new float[values.size()];
            for (var i = 0; i < vector.length; i++) {
                var value = values.get(i);
                if (!value.isNumber()) {
                    throw new EmbeddingException("Voyage returned a non-numeric component.");
                }
                var f = (float) value.asDouble();
                if (Float.isNaN(f) || Float.isInfinite(f)) {
                    throw new EmbeddingException("Voyage returned a non-finite vector.");
                }
                vector[i] = f;
            }
            embeddings.add(new Embedding(vector, item.path("index").asInt(embeddings.size())));
        }
        var metadata = new EmbeddingResponseMetadata();
        metadata.setModel(properties.model());
        return new EmbeddingResponse(embeddings, metadata);
    }

    @Override
    public float[] embed(Document document) {
        return embed(document.getText());
    }

    /** How many 429s one request may wait out before it is a failure. */
    static final int RATE_LIMIT_RETRIES = 8;

    /** Voyage's reduced tier is 3 requests per minute; without a Retry-After header this is the wait. */
    static final long RATE_LIMIT_DEFAULT_WAIT_MS = 21_000L;

    /**
     * Waits out a rate limit rather than failing the projection or the recall
     * that hit it. Operational, and provider-specific only in that Voyage's
     * reduced tier is where it was first met: a 429 is a statement about the
     * account's limits, not about the text, and turning it into a
     * provider-failure verdict would score the candidate on billing. Honours
     * {@code Retry-After} when present. Anything other than 429 is not
     * retried here.
     */
    private JsonNode withRateLimitBackoff(java.util.function.Supplier<JsonNode> call) {
        var attempt = 0;
        while (true) {
            try {
                return call.get();
            } catch (org.springframework.web.client.HttpClientErrorException.TooManyRequests limited) {
                attempt++;
                if (attempt > RATE_LIMIT_RETRIES) {
                    throw limited;
                }
                var retryAfter = limited.getResponseHeaders() == null ? null
                        : limited.getResponseHeaders().getFirst("Retry-After");
                long waitMs = RATE_LIMIT_DEFAULT_WAIT_MS;
                if (retryAfter != null) {
                    try {
                        waitMs = Math.max(1_000L, Long.parseLong(retryAfter.strip()) * 1_000L);
                    } catch (NumberFormatException ignored) {
                        // A date-form Retry-After; the default wait is close enough.
                    }
                }
                try {
                    Thread.sleep(waitMs);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw limited;
                }
            }
        }
    }
}
