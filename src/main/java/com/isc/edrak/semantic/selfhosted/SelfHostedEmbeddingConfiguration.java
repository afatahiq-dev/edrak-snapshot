package com.isc.edrak.semantic.selfhosted;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * Puts a self-hosted embedding service behind Spring AI's {@code EmbeddingModel}
 * when, and only when, {@code edrak.semantic.vendor=self-hosted} selects it.
 * The model name expected is a property, so one adapter serves every
 * candidate {@code embedding-service/} can pin.
 */
@Configuration
@ConditionalOnProperty(prefix = "edrak.semantic", name = "vendor", havingValue = "self-hosted")
public class SelfHostedEmbeddingConfiguration {

    @Bean
    @ConditionalOnMissingBean(EmbeddingModel.class)
    EmbeddingModel selfHostedEmbeddingModel(SelfHostedEmbeddingProperties properties) {
        if (properties.endpoint() == null) {
            throw new IllegalStateException("edrak.semantic.vendor=self-hosted but edrak.semantic.selfhosted.endpoint is not set (EDRAK_SEMANTIC_SELFHOSTED_ENDPOINT).");
        }
        if (properties.expectedModel() == null) {
            throw new IllegalStateException("edrak.semantic.vendor=self-hosted but edrak.semantic.selfhosted.expected-model is not set: the adapter must know which model it is refusing to be wrong about.");
        }
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(properties.timeout());
        factory.setReadTimeout(properties.timeout());
        return new SelfHostedEmbeddingModel(RestClient.builder().requestFactory(factory), properties);
    }
}
