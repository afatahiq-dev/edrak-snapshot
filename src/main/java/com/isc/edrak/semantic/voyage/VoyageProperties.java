package com.isc.edrak.semantic.voyage;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * The Voyage candidate, through Voyage's own API — the only route it has;
 * Spring AI 2.0.1 carries no Voyage module. Active only when a key is
 * configured, from the environment ({@code EDRAK_SEMANTIC_VOYAGE_API_KEY}),
 * never from a file.
 */
@ConfigurationProperties(prefix = "edrak.semantic.voyage")
public record VoyageProperties(String apiKey, String endpoint, String model, Duration timeout) {

    public VoyageProperties {
        apiKey = apiKey == null || apiKey.isBlank() ? null : apiKey.strip();
        endpoint = endpoint == null || endpoint.isBlank() ? "https://api.voyageai.com" : endpoint.strip();
        model = model == null || model.isBlank() ? "voyage-4-large" : model.strip();
        timeout = timeout == null ? Duration.ofSeconds(30) : timeout;
    }
}
