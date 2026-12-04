package com.isc.edrak.semantic.bge;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/**
 * Puts the BGE-M3 candidate behind Spring AI's {@code EmbeddingModel} when, and
 * only when, {@code edrak.semantic.vendor=bge-m3} selects it.
 *
 * <p>No Maven profile is needed for this candidate: the client is plain Spring
 * and the runtime lives in its own service. So the switch is a property, which
 * keeps the default classpath and the default context exactly as they were —
 * without the vendor switch this configuration contributes nothing, and {@code edrak.semantic.embedding.provider=SPRING_AI} finds no
 * bean and fails closed as it always has.
 */
@Configuration
@ConditionalOnProperty(prefix = "edrak.semantic", name = "vendor", havingValue = "bge-m3")
public class BgeM3Configuration {

    @Bean
    @ConditionalOnMissingBean(EmbeddingModel.class)
    EmbeddingModel bgeM3EmbeddingModel(BgeM3Properties properties) {
        if (properties.endpoint() == null) {
            throw new IllegalStateException(
                    "edrak.semantic.vendor=bge-m3 but edrak.semantic.bge.endpoint is not set "
                            + "(EDRAK_SEMANTIC_BGE_ENDPOINT).");
        }
        // The JDK client is enough for one internal service, and it takes the
        // timeouts directly: a hung container costs one bound per call, and the
        // breaker in recall bounds how many calls pay it. Built here rather
        // than injected: Boot 4 ships the RestClient.Builder bean in a module
        // this service does not otherwise need.
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(properties.timeout());
        factory.setReadTimeout(properties.timeout());
        return new BgeM3ServiceEmbeddingModel(RestClient.builder().requestFactory(factory), properties);
    }
}
