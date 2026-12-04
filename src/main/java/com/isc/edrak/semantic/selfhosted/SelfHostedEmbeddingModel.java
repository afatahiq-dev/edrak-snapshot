package com.isc.edrak.semantic.selfhosted;

import com.isc.edrak.semantic.EmbeddingException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.embedding.EmbeddingResponseMetadata;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * A self-hosted dense embedding model behind {@code embedding-service/}
 * (Qwen3-Embedding first), reached as Spring AI's {@link EmbeddingModel}.
 *
 * <p>The contract is the one the BGE-M3 candidate established: the service
 * says what it is on {@code /metadata} — model, pinned revision, precision,
 * dimensions, device — and repeats the identity in every response; this
 * adapter verifies once at first use and again on every call, and refuses a
 * vector from anything other than what the deployment expects. Query
 * semantics (Qwen3's instruction prefix) are applied by the caller under the
 * declared {@code prefix:} convention and recorded in the profile; the
 * service embeds what it is given.
 */
public class SelfHostedEmbeddingModel implements EmbeddingModel {

    private static final Logger log = LoggerFactory.getLogger(SelfHostedEmbeddingModel.class);

    record Identity(String model, String revision, String precision, int dimensions, String device) {
    }

    private final RestClient client;
    private final SelfHostedEmbeddingProperties properties;
    private volatile Identity identity;

    public SelfHostedEmbeddingModel(RestClient.Builder builder, SelfHostedEmbeddingProperties properties) {
        var b = builder.baseUrl(properties.endpoint());
        if (properties.token() != null) {
            b = b.defaultHeader("Authorization", "Bearer " + properties.token());
        }
        this.client = b.build();
        this.properties = properties;
    }

    public String getName() {
        return properties.expectedModel() == null ? "self-hosted" : properties.expectedModel();
    }

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        var verified = identity();
        var texts = request.getInstructions();
        if (texts == null || texts.isEmpty()) {
            return new EmbeddingResponse(List.of());
        }
        JsonNode body;
        try {
            body = client.post().uri("/v1/embeddings").body(Map.of("input", texts)).retrieve().body(JsonNode.class);
        } catch (RestClientException failure) {
            throw new EmbeddingException("The embedding service at %s did not embed the request.".formatted(properties.endpoint()), failure);
        }
        if (body == null) {
            throw new EmbeddingException("The embedding service returned an empty body.");
        }
        requireEquals("model", body.path("model").asText(null), verified.model());
        requireEquals("modelRevision", body.path("modelRevision").asText(null), verified.revision());
        requireEquals("precision", body.path("precision").asText(null), verified.precision());

        var data = body.path("data");
        if (!data.isArray() || data.size() != texts.size()) {
            throw new EmbeddingException("The embedding service returned %d vector(s) for %d text(s)."
                    .formatted(data.isArray() ? data.size() : 0, texts.size()));
        }
        var dims = properties.dimensions();
        var embeddings = new ArrayList<Embedding>(data.size());
        for (var item : data) {
            var values = item.path("embedding");
            if (!values.isArray() || values.size() != dims) {
                throw new EmbeddingException(("The embedding service returned a %d-dimensional vector; %d expected. "
                        + "The service is not serving the profile this index was built for.")
                        .formatted(values.isArray() ? values.size() : 0, dims));
            }
            var vector = new float[dims];
            for (var i = 0; i < dims; i++) {
                var value = values.get(i);
                if (!value.isNumber()) {
                    throw new EmbeddingException("The embedding service returned a non-numeric component.");
                }
                var f = (float) value.asDouble();
                if (Float.isNaN(f) || Float.isInfinite(f)) {
                    throw new EmbeddingException("The embedding service returned a non-finite vector.");
                }
                vector[i] = f;
            }
            embeddings.add(new Embedding(vector, item.path("index").asInt(-1)));
        }
        var metadata = new EmbeddingResponseMetadata();
        metadata.setModel(verified.model());
        return new EmbeddingResponse(embeddings, metadata);
    }

    @Override
    public float[] embed(Document document) {
        return embed(document.getText());
    }

    /** What the service said it is, verified once and held. Package-private so a test can read what was accepted. */
    Identity identity() {
        var resolved = identity;
        if (resolved == null) {
            synchronized (this) {
                resolved = identity;
                if (resolved == null) {
                    resolved = verifyIdentity();
                    identity = resolved;
                }
            }
        }
        return resolved;
    }

    private Identity verifyIdentity() {
        JsonNode metadata;
        try {
            metadata = client.get().uri("/metadata").retrieve().body(JsonNode.class);
        } catch (RestClientException failure) {
            throw new EmbeddingException("Could not reach the embedding service at %s to verify its identity."
                    .formatted(properties.endpoint()), failure);
        }
        if (metadata == null) {
            throw new EmbeddingException("The embedding service returned no metadata.");
        }
        var model = metadata.path("model").asText(null);
        if (model == null || model.isBlank()) {
            throw new EmbeddingException("The embedding service reports no model name.");
        }
        requireEquals("model", model, properties.expectedModel());
        requireEquals("dimensions", metadata.path("dimensions").asText(null), String.valueOf(properties.dimensions()));
        requireEquals("retrievalMode", metadata.path("retrievalMode").asText(null), "DENSE_ONLY");
        requireEquals("queryInstruction", metadata.path("queryInstruction").asText(null), "CLIENT_APPLIED");

        var revision = metadata.path("modelRevision").asText(null);
        if (revision == null || revision.isBlank()) {
            throw new EmbeddingException("The embedding service reports no model revision. A floating model is not a candidate; pin it (scripts/pin_model.py) and redeploy.");
        }
        if (properties.expectedRevision() != null) {
            requireEquals("modelRevision", revision, properties.expectedRevision());
        } else {
            log.warn("edrak.semantic.selfhosted.expected-revision is not set; accepting revision {} as the service reports it. Set it before any candidate is scored.", revision);
        }
        var precision = metadata.path("precision").asText(null);
        if (properties.expectedPrecision() != null) {
            requireEquals("precision", precision, properties.expectedPrecision());
        }
        var device = metadata.path("compute").path("device").asText("unknown");
        log.info("Embedding service verified: {} @ {} ({}, {} dimensions, {}); recommended query prefix per the model card: {}",
                model, revision, precision, properties.dimensions(), device,
                metadata.path("recommendedQueryPrefix").asText("none").replace("\n", "\\n"));
        return new Identity(model, revision, precision, properties.dimensions(), device);
    }

    private static void requireEquals(String field, String actual, String expected) {
        if (expected == null) {
            return;
        }
        if (!expected.equals(actual)) {
            throw new EmbeddingException(("The embedding service reports %s=%s but the deployment expects %s. Refusing: a "
                    + "vector from an unexpected model, revision, precision or size would be indexed under a profile that misdescribes it.")
                    .formatted(field, actual, expected));
        }
    }
}
