package com.isc.edrak.source;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.services.s3.S3Client;

/** Wires the S3 client from {@link StorageProperties}. */
@Configuration
public class StorageConfiguration {

    @Bean
    S3Client s3Client(StorageProperties properties) {
        return S3SourceObjectStore.buildClient(properties);
    }
}
