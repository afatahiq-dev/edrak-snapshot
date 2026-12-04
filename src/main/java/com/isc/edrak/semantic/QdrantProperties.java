package com.isc.edrak.semantic;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Semantic index settings.
 *
 * @param enabled        whether projection and semantic search are active
 * @param host           Qdrant host
 * @param port           Qdrant gRPC port
 * @param useTls         TLS to the service
 * @param apiKey         service credential, supplied by the platform
 * @param collectionName section 9.1 names the initial collection edrak_memory_v1
 * @param timeout        per-operation timeout; a slow index degrades recall, never truth
 * @param searchLimit    default candidate count (section 28: default-top-k)
 * @param breakerFailureThreshold consecutive failures before the semantic leg is
 *                       skipped outright. Low, because the failure this guards
 *                       is total: a store that is down or frozen fails every
 *                       call, and waiting for a fourth confirmation costs
 *                       another timeout
 * @param breakerOpenDuration how long to skip before letting one probe through
 */
@ConfigurationProperties(prefix = "edrak.semantic")
public record QdrantProperties(
        boolean enabled,
        String host,
        int port,
        boolean useTls,
        String apiKey,
        String collectionName,
        Duration timeout,
        int searchLimit,
        int breakerFailureThreshold,
        Duration breakerOpenDuration) {

    public QdrantProperties {
        host = host == null || host.isBlank() ? "localhost" : host;
        port = port <= 0 ? 6334 : port;
        collectionName = collectionName == null || collectionName.isBlank()
                ? "edrak_memory_v1" : collectionName;
        timeout = timeout == null ? Duration.ofSeconds(10) : timeout;
        searchLimit = searchLimit <= 0 ? 20 : searchLimit;
        breakerFailureThreshold = breakerFailureThreshold <= 0 ? 3 : breakerFailureThreshold;
        breakerOpenDuration = breakerOpenDuration == null
                ? Duration.ofSeconds(30) : breakerOpenDuration;
    }
}
