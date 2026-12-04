package com.isc.edrak.semantic.selfhosted;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Where the self-hosted embedding service is ({@code embedding-service/}),
 * and what it must say about itself before a vector from it is accepted.
 * Every expectation is an assertion checked against {@code /metadata} at
 * start-up and against every response after: the model name, the pinned
 * revision, the precision and the dimensions the index was built for.
 *
 * @param endpoint          base URL, private network or an authenticated proxy
 * @param token             bearer the service requires; from the environment only
 * @param expectedModel     the Hugging Face name the service must report, e.g. {@code Qwen/Qwen3-Embedding-0.6B}
 * @param expectedRevision  the pinned commit; null accepts what is reported (development only, never a scored run)
 * @param expectedPrecision {@code FP16} or {@code FP32}; null accepts either
 * @param dimensions        the vector length the index holds (default 1024)
 * @param timeout           per-request bound
 */
@ConfigurationProperties(prefix = "edrak.semantic.selfhosted")
public record SelfHostedEmbeddingProperties(
        String endpoint,
        String token,
        String expectedModel,
        String expectedRevision,
        String expectedPrecision,
        Integer dimensions,
        Duration timeout) {

    public SelfHostedEmbeddingProperties {
        endpoint = blankToNull(endpoint);
        token = blankToNull(token);
        expectedModel = blankToNull(expectedModel);
        expectedRevision = blankToNull(expectedRevision);
        expectedPrecision = expectedPrecision == null || expectedPrecision.isBlank() ? null : expectedPrecision.strip().toUpperCase();
        dimensions = dimensions == null || dimensions <= 0 ? 1024 : dimensions;
        timeout = timeout == null ? Duration.ofSeconds(60) : timeout;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
