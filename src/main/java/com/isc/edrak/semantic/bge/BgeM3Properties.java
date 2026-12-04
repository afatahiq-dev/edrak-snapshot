package com.isc.edrak.semantic.bge;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Where the BGE-M3 service is, and what it must say about itself before a
 * vector from it is accepted.
 *
 * <p>Setting {@code endpoint} is what puts the candidate on the classpath's
 * path: no endpoint, no bean, and {@code edrak.semantic.embedding.provider}
 * falls through to whatever else is configured. Everything else here is an
 * assertion, not a preference — the service reports its identity on
 * {@code /metadata}, and a service that reports something other than what the
 * deployment expects is refused at startup (A1 runbook §14).
 *
 * @param endpoint         base URL of the internal service, private network
 *                         only (§20)
 * @param expectedRevision the pinned Hugging Face revision the service must
 *                         report, from {@code model-identity.json} (§4). Null
 *                         accepts whatever it reports, which is a development
 *                         convenience and never an A1 configuration
 * @param expectedPrecision {@code FP16} or {@code FP32}; frozen for the
 *                         candidate once scoring begins (§11). Null accepts
 *                         either
 * @param timeout          per-request bound; a hung service costs this much
 *                         and no more, and the breaker in recall bounds how
 *                         often
 * @param api              the endpoint's contract, {@link Api}
 * @param token            bearer token for the stand-in, from the environment
 *                         only (the keychain locally); null sends none
 */
@ConfigurationProperties(prefix = "edrak.semantic.bge")
public record BgeM3Properties(
        String endpoint,
        String expectedRevision,
        String expectedPrecision,
        Duration timeout,
        Api api,
        String token) {

    /**
     * Which HTTP contract the endpoint speaks. {@code EDRAK} is the repository's
     * own service ({@code /v1/embeddings}, identity in every response).
     * {@code STAND_IN} is the benchmark stand-in server ({@code /embed} with a
     * bearer token, {@code /metadata} without a model revision) — usable for a
     * benchmark, never for a scored A1 run unless it reports a revision.
     */
    public enum Api { EDRAK, STAND_IN }

    public BgeM3Properties {
        endpoint = endpoint == null || endpoint.isBlank() ? null : endpoint.strip();
        api = api == null ? Api.EDRAK : api;
        token = blankToNull(token);
        expectedRevision = blankToNull(expectedRevision);
        expectedPrecision = blankToNull(expectedPrecision);
        timeout = timeout == null ? Duration.ofSeconds(30) : timeout;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }
}
