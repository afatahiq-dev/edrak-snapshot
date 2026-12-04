package com.isc.edrak.semantic.voyage;

import com.isc.edrak.semantic.InputTypeSupport;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/** The Voyage candidate, active only when a key is configured. */
@Configuration
@ConditionalOnProperty(prefix = "edrak.semantic", name = "vendor", havingValue = "voyage")
public class VoyageConfiguration {

    @Bean
    @ConditionalOnMissingBean(EmbeddingModel.class)
    EmbeddingModel voyageEmbeddingModel(VoyageProperties properties) {
        if (properties.apiKey() == null) {
            // Selected by edrak.semantic.vendor and given no credential: say so
            // at startup rather than at the first 401.
            throw new IllegalStateException(
                    "edrak.semantic.vendor=voyage but edrak.semantic.voyage.api-key is not set "
                            + "(EDRAK_SEMANTIC_VOYAGE_API_KEY). The key lives in the keychain: "
                            + "source scripts/dev-secrets.sh.");
        }
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(properties.timeout());
        factory.setReadTimeout(properties.timeout());
        return new VoyageEmbeddingModel(RestClient.builder().requestFactory(factory), properties);
    }

    @Bean
    InputTypeSupport voyageInputTypeSupport() {
        return new VoyageInputTypeSupport();
    }
}
