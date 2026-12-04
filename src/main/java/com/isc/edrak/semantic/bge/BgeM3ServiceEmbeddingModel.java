package com.isc.edrak.semantic.bge;

import tools.jackson.databind.JsonNode;
import com.isc.edrak.semantic.EmbeddingException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.embedding.EmbeddingResponseMetadata;
import org.springframework.ai.model.ModelDescription;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The BGE-M3 candidate, reached through the internal embedding service the A1
 * runbook specifies: dense retrieval only, no query instruction, the official
 * FlagEmbedding runtime, one pinned model artifact.
 *
 * <p>A Spring AI {@code EmbeddingModel} rather than a second Edrak port, so the
 * existing adapter ({@code SpringAiEmbeddingModel}) does what it does for every
 * provider — discovers the profile from a probe, pins dimension and
 * normalisation, applies the declared semantics — and this class only knows how
 * to talk to one service. Edrak never imports Python, and the two sides of the
 * port stay separate at the port even though this model treats them alike (§12).
 *
 * <h2>Fail closed, on identity first</h2>
 * <p>Before the first vector is accepted the service is asked what it is, and
 * the answer is held against the deployment's expectations: the model name, the
 * dimension, dense-only mode, no query instruction, and — when configured — the
 * pinned revision and the precision. A mismatch is an {@link EmbeddingException}
 * at the first use, which the adapter surfaces as a profile-discovery failure:
 * projection and semantic search stay unavailable, canonical memory is
 * untouched. Every response is then checked again for model, revision,
 * dimension and finiteness, because the identity the service claimed at startup
 * is not the identity of the container that answers the hundredth request if
 * something redeployed in between (§14, §17).
 */
public class BgeM3ServiceEmbeddingModel implements EmbeddingModel, ModelDescription {

    private static final Logger log = LoggerFactory.getLogger(BgeM3ServiceEmbeddingModel.class);

    static final String MODEL = "BAAI/bge-m3";
    static final int DIMENSIONS = 1024;

    private final RestClient client;
    private final BgeM3Properties properties;

    private volatile Identity identity;

    /** What the service said it is, once verified. */
    record Identity(String model, String revision, String precision, int dimensions,
                    String device) {
    }

    public BgeM3ServiceEmbeddingModel(RestClient.Builder builder, BgeM3Properties properties) {
        var b = builder.baseUrl(properties.endpoint());
        if (properties.token() != null) {
            // The token comes from the environment (the keychain locally), never from a file in the tree.
            b = b.defaultHeader("Authorization", "Bearer " + properties.token());
        }
        this.client = b.build();
        this.properties = properties;
    }

    /** The stand-in contract: {@code POST /embed {texts, batch_size}} → {@code {embeddings: [[…]], dim}}; no identity per response. */
    private EmbeddingResponse callStandIn(List<String> texts, Identity verified) {
        JsonNode body;
        try {
            body = client.post().uri("/embed")
                    .body(Map.of("texts", texts, "batch_size", Math.min(texts.size(), 32)))
                    .retrieve()
                    .body(JsonNode.class);
        } catch (RestClientException failure) {
            throw new EmbeddingException(
                    "The BGE-M3 stand-in at %s did not embed the request.".formatted(properties.endpoint()), failure);
        }
        if (body == null) {
            throw new EmbeddingException("The BGE-M3 stand-in returned an empty body.");
        }
        var data = body.path("embeddings");
        if (!data.isArray() || data.size() != texts.size()) {
            throw new EmbeddingException("The BGE-M3 stand-in returned %d vector(s) for %d text(s)."
                    .formatted(data.isArray() ? data.size() : 0, texts.size()));
        }
        var embeddings = new ArrayList<Embedding>(data.size());
        var index = 0;
        for (var values : data) {
            embeddings.add(new Embedding(vectorOf(values), index++));
        }
        var metadata = new EmbeddingResponseMetadata();
        metadata.setModel(verified.model());
        return new EmbeddingResponse(embeddings, metadata);
    }

    private static float[] vectorOf(JsonNode values) {
        if (!values.isArray() || values.size() != DIMENSIONS) {
            throw new EmbeddingException(
                    ("The BGE-M3 service returned a %d-dimensional vector; %d expected. The "
                            + "model behind the endpoint is not the pinned one.")
                            .formatted(values.isArray() ? values.size() : 0, DIMENSIONS));
        }
        var vector = new float[DIMENSIONS];
        for (var i = 0; i < DIMENSIONS; i++) {
            var value = values.get(i);
            if (!value.isNumber()) {
                throw new EmbeddingException("The BGE-M3 service returned a non-numeric component.");
            }
            var f = (float) value.asDouble();
            if (Float.isNaN(f) || Float.isInfinite(f)) {
                throw new EmbeddingException("The BGE-M3 service returned a non-finite vector.");
            }
            vector[i] = f;
        }
        return vector;
    }

    @Override
    public String getName() {
        return MODEL;
    }

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        var verified = identity();
        var texts = request.getInstructions();
        if (texts == null || texts.isEmpty()) {
            return new EmbeddingResponse(List.of());
        }
        if (properties.api() == BgeM3Properties.Api.STAND_IN) {
            return callStandIn(texts, verified);
        }

        JsonNode body;
        try {
            body = client.post().uri("/v1/embeddings")
                    .body(Map.of("input", texts))
                    .retrieve()
                    .body(JsonNode.class);
        } catch (RestClientException failure) {
            throw new EmbeddingException(
                    "The BGE-M3 service at %s did not embed the request.".formatted(properties.endpoint()),
                    failure);
        }
        if (body == null) {
            throw new EmbeddingException("The BGE-M3 service returned an empty body.");
        }

        // Identity on every response, not only at startup.
        requireEquals("model", body.path("model").asText(null), verified.model());
        requireEquals("modelRevision", body.path("modelRevision").asText(null), verified.revision());
        requireEquals("precision", body.path("precision").asText(null), verified.precision());

        var data = body.path("data");
        if (!data.isArray() || data.size() != texts.size()) {
            throw new EmbeddingException(
                    "The BGE-M3 service returned %d vector(s) for %d text(s)."
                            .formatted(data.isArray() ? data.size() : 0, texts.size()));
        }
        var embeddings = new ArrayList<Embedding>(data.size());
        for (var item : data) {
            var index = item.path("index").asInt(-1);
            var values = item.path("embedding");
            if (!values.isArray() || values.size() != DIMENSIONS) {
                throw new EmbeddingException(
                        ("The BGE-M3 service returned a %d-dimensional vector; %d expected. The "
                                + "model behind the endpoint is not the pinned one.")
                                .formatted(values.isArray() ? values.size() : 0, DIMENSIONS));
            }
            var vector = new float[DIMENSIONS];
            for (var i = 0; i < DIMENSIONS; i++) {
                var value = values.get(i);
                if (!value.isNumber()) {
                    throw new EmbeddingException("The BGE-M3 service returned a non-numeric component.");
                }
                var f = (float) value.asDouble();
                if (Float.isNaN(f) || Float.isInfinite(f)) {
                    throw new EmbeddingException("The BGE-M3 service returned a non-finite vector.");
                }
                vector[i] = f;
            }
            embeddings.add(new Embedding(vector, index));
        }
        var metadata = new EmbeddingResponseMetadata();
        metadata.setModel(verified.model());
        return new EmbeddingResponse(embeddings, metadata);
    }

    @Override
    public float[] embed(Document document) {
        return embed(document.getText());
    }

    /**
     * The service's account of itself, verified once and held. Package-private
     * so a test can read what was accepted.
     */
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
            throw new EmbeddingException(
                    "Could not reach the BGE-M3 service at %s to verify its identity."
                            .formatted(properties.endpoint()), failure);
        }
        if (metadata == null) {
            throw new EmbeddingException("The BGE-M3 service returned no metadata.");
        }
        if (properties.api() == BgeM3Properties.Api.STAND_IN) {
            return verifyStandIn(metadata);
        }
        requireEquals("model", metadata.path("model").asText(null), MODEL);
        requireEquals("dimensions", metadata.path("dimensions").asText(null), String.valueOf(DIMENSIONS));
        requireEquals("retrievalMode", metadata.path("retrievalMode").asText(null), "DENSE_ONLY");
        requireEquals("queryInstruction", metadata.path("queryInstruction").asText(null), "NONE");

        var revision = metadata.path("modelRevision").asText(null);
        if (revision == null || revision.isBlank()) {
            throw new EmbeddingException(
                    "The BGE-M3 service reports no model revision. A floating model is not an "
                            + "A1 candidate; pin it (runbook §4) and redeploy.");
        }
        if (properties.expectedRevision() != null) {
            requireEquals("modelRevision", revision, properties.expectedRevision());
        } else {
            log.warn("edrak.semantic.bge.expected-revision is not set; accepting revision {} as "
                    + "the service reports it. Set it before any candidate is scored.", revision);
        }
        var precision = metadata.path("precision").asText(null);
        if (properties.expectedPrecision() != null) {
            requireEquals("precision", precision, properties.expectedPrecision());
        }
        var device = metadata.path("compute").path("device").asText("unknown");
        log.info("BGE-M3 service verified: {} @ {} ({}, {} dimensions, {})",
                MODEL, revision, precision, DIMENSIONS, device);
        return new Identity(MODEL, revision, precision, DIMENSIONS, device);
    }

    /**
     * The stand-in reports a model directory, a precision and a device, and
     * says {@code verified: false}. It reports no revision, so the identity is
     * recorded as {@code UNVERIFIED} and any expected revision refuses it:
     * the server can serve a benchmark, not a scored candidate.
     */
    private Identity verifyStandIn(JsonNode metadata) {
        var modelDir = metadata.path("model_dir").asText("");
        if (!modelDir.toLowerCase().contains("bge-m3")) {
            throw new EmbeddingException("The BGE-M3 stand-in reports model_dir=%s, not a BGE-M3 model.".formatted(modelDir));
        }
        var revision = metadata.path("model_revision").asText(null);
        if (revision == null || revision.isBlank()) {
            if (properties.expectedRevision() != null) {
                throw new EmbeddingException(
                        "The BGE-M3 stand-in reports no model revision but the deployment expects "
                                + properties.expectedRevision() + ". Refusing: an unverifiable model cannot be a scored candidate.");
            }
            revision = "UNVERIFIED";
        } else if (properties.expectedRevision() != null) {
            requireEquals("modelRevision", revision, properties.expectedRevision());
        }
        var precision = metadata.path("precision").asText("unknown").toUpperCase();
        if (properties.expectedPrecision() != null) {
            requireEquals("precision", precision, properties.expectedPrecision().toUpperCase());
        }
        var device = metadata.path("device").asText("unknown");
        log.warn("BGE-M3 STAND-IN accepted: {} ({}, {} dimensions, {}), revision {}, verified={} — a benchmark endpoint, not a scored candidate.",
                modelDir, precision, DIMENSIONS, device, revision, metadata.path("verified").asBoolean(false));
        return new Identity(MODEL, revision, precision, DIMENSIONS, device);
    }

    private static void requireEquals(String field, String actual, String expected) {
        if (expected == null) {
            return;
        }
        if (!expected.equals(actual)) {
            throw new EmbeddingException(
                    ("The BGE-M3 service reports %s=%s but the deployment expects %s. Refusing: a "
                            + "vector from an unexpected model, revision or precision would be "
                            + "indexed under a profile that misdescribes it (A1 runbook §14).")
                            .formatted(field, actual, expected));
        }
    }
}
