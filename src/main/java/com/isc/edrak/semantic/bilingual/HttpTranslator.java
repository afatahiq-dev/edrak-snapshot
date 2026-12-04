package com.isc.edrak.semantic.bilingual;

import com.isc.edrak.semantic.EmbeddingException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** {@code translation-service/}: {@code POST /translate {texts, source, target}} with a bearer. */
public class HttpTranslator implements Translator {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(HttpTranslator.class);

    /** What the service said its two models are, verified once and held. */
    public record Identity(String enArModel, String enArRevision, String arEnModel, String arEnRevision, String device) {
    }

    private final RestClient client;
    private final String endpoint;
    private final BilingualProperties properties;
    private volatile Identity identity;

    public HttpTranslator(RestClient.Builder builder, BilingualProperties properties) {
        var b = builder.baseUrl(properties.translatorEndpoint());
        if (properties.translatorToken() != null) {
            b = b.defaultHeader("Authorization", "Bearer " + properties.translatorToken());
        }
        this.client = b.build();
        this.endpoint = properties.translatorEndpoint();
        this.properties = properties;
    }

    /**
     * ADR-043: the translation models are part of the semantic provider's
     * identity. Verified once against {@code /metadata} before the first
     * translation, refusing a revision other than the one the deployment
     * expects — a translation from a model the record does not name would
     * move vectors in ways no evidence package could reproduce.
     */
    public Identity identity() {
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
            throw new EmbeddingException("Could not reach the translation service at %s to verify its identity.".formatted(endpoint), failure);
        }
        if (metadata == null) {
            throw new EmbeddingException("The translation service returned no metadata.");
        }
        var enAr = metadata.path("pairs").path("en-ar");
        var arEn = metadata.path("pairs").path("ar-en");
        var enArRev = requireRevision("en-ar", enAr.path("modelRevision").asText(null), properties.expectedEnArRevision());
        var arEnRev = requireRevision("ar-en", arEn.path("modelRevision").asText(null), properties.expectedArEnRevision());
        var device = metadata.path("compute").path("device").asText("unknown");
        log.info("Translation service verified: en-ar {} @ {}, ar-en {} @ {} ({})",
                enAr.path("model").asText("?"), enArRev, arEn.path("model").asText("?"), arEnRev, device);
        return new Identity(enAr.path("model").asText(null), enArRev, arEn.path("model").asText(null), arEnRev, device);
    }

    private static String requireRevision(String pair, String actual, String expected) {
        if (actual == null || actual.isBlank() || "UNPINNED".equals(actual)) {
            if (expected != null) {
                throw new EmbeddingException("The translation service reports no pinned revision for " + pair
                        + " but the deployment expects " + expected + ". Refusing: an unpinned translation model is not part of a reproducible identity (ADR-043).");
            }
            log.warn("The translation service's {} model is unpinned; accepted for development only. Pin it (scripts/pin_models.py) before any scored run.", pair);
            return "UNPINNED";
        }
        if (expected != null && !expected.equals(actual)) {
            throw new EmbeddingException("The translation service reports " + pair + " revision " + actual + " but the deployment expects "
                    + expected + ". Refusing: the translation model is part of the semantic provider's identity (ADR-043).");
        }
        return actual;
    }

    @Override
    public List<String> translate(List<String> texts, String source, String target) {
        if (texts.isEmpty()) {
            return List.of();
        }
        identity();
        JsonNode body;
        try {
            body = client.post().uri("/translate")
                    .body(Map.of("texts", texts, "source", source, "target", target))
                    .retrieve().body(JsonNode.class);
        } catch (RestClientException failure) {
            throw new EmbeddingException("The translation service at %s did not answer.".formatted(endpoint), failure);
        }
        var out = body == null ? null : body.path("translations");
        if (out == null || !out.isArray() || out.size() != texts.size()) {
            throw new EmbeddingException("The translation service returned %d translation(s) for %d text(s)."
                    .formatted(out == null || !out.isArray() ? 0 : out.size(), texts.size()));
        }
        var result = new ArrayList<String>(out.size());
        out.forEach(n -> result.add(n.asText("")));
        return result;
    }
}
