package com.isc.edrak.source;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Object storage settings.
 *
 * @param bucket        bucket holding source originals
 * @param endpoint      override for an S3-compatible service; empty means AWS
 * @param region        AWS region, or any value the compatible service accepts
 * @param accessKey     credentials; supplied by the platform, never committed
 * @param secretKey     credentials; supplied by the platform, never committed
 * @param pathStyle     path-style addressing, required by most S3-compatible services
 * @param keyPrefix     prefix under which artifacts are stored
 */
@ConfigurationProperties(prefix = "edrak.storage")
public record StorageProperties(
        String bucket,
        String endpoint,
        String region,
        String accessKey,
        String secretKey,
        boolean pathStyle,
        String keyPrefix) {

    public StorageProperties {
        bucket = bucket == null || bucket.isBlank() ? "edrak-sources" : bucket;
        region = region == null || region.isBlank() ? "us-east-1" : region;
        keyPrefix = keyPrefix == null ? "" : keyPrefix;
    }

    public boolean hasEndpointOverride() {
        return endpoint != null && !endpoint.isBlank();
    }

    public boolean hasStaticCredentials() {
        return accessKey != null && !accessKey.isBlank()
                && secretKey != null && !secretKey.isBlank();
    }
}
