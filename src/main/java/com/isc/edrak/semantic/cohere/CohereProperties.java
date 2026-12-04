package com.isc.edrak.semantic.cohere;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * The Cohere candidate, reached directly through Cohere's own API.
 *
 * <p>Setting {@code api-key} is what activates the client; without it this
 * configuration contributes nothing and the default context is unchanged. The
 * key comes from the environment ({@code EDRAK_SEMANTIC_COHERE_API_KEY}) and
 * is never a property in a file: it is a credential, and the candidate fact
 * sheet's build guard exists to keep it out of the evidence.
 *
 * @param apiKey   the bearer credential, environment only
 * @param endpoint Cohere's API base; the default is the public endpoint, and
 *                 the residency read is what says whether that is acceptable
 * @param model    the candidate — {@code embed-v4.0}
 * @param timeout  per-request bound
 */
@ConfigurationProperties(prefix = "edrak.semantic.cohere")
public record CohereProperties(String apiKey, String endpoint, String model, Duration timeout) {

    public CohereProperties {
        apiKey = apiKey == null || apiKey.isBlank() ? null : apiKey.strip();
        endpoint = endpoint == null || endpoint.isBlank() ? "https://api.cohere.com" : endpoint.strip();
        model = model == null || model.isBlank() ? "embed-v4.0" : model.strip();
        timeout = timeout == null ? Duration.ofSeconds(30) : timeout;
    }
}
