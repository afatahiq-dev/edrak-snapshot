package com.isc.edrak.source;

import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.net.URI;
import java.net.URISyntaxException;

import com.isc.edrak.common.ContentHash;

/**
 * S3-compatible implementation of {@link SourceObjectStore}.
 *
 * <p>Works against AWS S3 and against any S3-compatible service the enterprise
 * approves; local development uses MinIO through an endpoint override. Objects
 * are addressed as {@code s3://bucket/key} so the stored URI stays meaningful
 * if the endpoint behind it changes.
 */
@Component
public class S3SourceObjectStore implements SourceObjectStore {

    private static final String SCHEME = "s3://";

    private final S3Client client;
    private final StorageProperties properties;

    public S3SourceObjectStore(S3Client client, StorageProperties properties) {
        this.client = client;
        this.properties = properties;
    }

    @Override
    public StoredObject put(String key, byte[] content, String contentType) {
        var fullKey = properties.keyPrefix().isBlank() ? key : properties.keyPrefix() + "/" + key;
        try {
            var response = client.putObject(
                    PutObjectRequest.builder()
                            .bucket(properties.bucket())
                            .key(fullKey)
                            .contentType(contentType)
                            .contentLength((long) content.length)
                            .build(),
                    RequestBody.fromBytes(content));
            return new StoredObject(
                    SCHEME + properties.bucket() + "/" + fullKey,
                    response.versionId(),
                    content.length,
                    // Recomputed from the bytes actually handed to the store, so
                    // the recorded hash can never drift from the stored object.
                    ContentHash.sha256Hex(content));
        } catch (NoSuchBucketException exception) {
            throw new SourceStorageException(
                    "Bucket %s does not exist.".formatted(properties.bucket()), exception);
        } catch (S3Exception exception) {
            throw new SourceStorageException("Could not store source object " + fullKey, exception);
        }
    }

    @Override
    public byte[] get(String objectUri) {
        var location = parse(objectUri);
        try {
            return client.getObjectAsBytes(GetObjectRequest.builder()
                    .bucket(location.bucket())
                    .key(location.key())
                    .build()).asByteArray();
        } catch (S3Exception exception) {
            throw new SourceStorageException("Could not read source object " + objectUri, exception);
        }
    }

    private ObjectLocation parse(String objectUri) {
        if (objectUri == null || !objectUri.startsWith(SCHEME)) {
            throw new SourceStorageException("Not an object store URI: " + objectUri, null);
        }
        var remainder = objectUri.substring(SCHEME.length());
        var separator = remainder.indexOf('/');
        if (separator < 1 || separator == remainder.length() - 1) {
            throw new SourceStorageException("Object store URI has no key: " + objectUri, null);
        }
        return new ObjectLocation(remainder.substring(0, separator), remainder.substring(separator + 1));
    }

    private record ObjectLocation(String bucket, String key) {
    }

    /**
     * Builds the client. Static credentials exist for local and test use;
     * deployed environments leave them unset and the default provider chain
     * picks up the platform's machine identity.
     */
    static S3Client buildClient(StorageProperties properties) {
        var builder = S3Client.builder()
                .region(Region.of(properties.region()))
                .serviceConfiguration(S3Configuration.builder()
                        .pathStyleAccessEnabled(properties.pathStyle())
                        .build());
        if (properties.hasEndpointOverride()) {
            try {
                builder = builder.endpointOverride(new URI(properties.endpoint()));
            } catch (URISyntaxException exception) {
                throw new IllegalStateException(
                        "edrak.storage.endpoint is not a valid URI: " + properties.endpoint(), exception);
            }
        }
        builder = properties.hasStaticCredentials()
                ? builder.credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(properties.accessKey(), properties.secretKey())))
                : builder.credentialsProvider(DefaultCredentialsProvider.create());
        return builder.build();
    }
}
