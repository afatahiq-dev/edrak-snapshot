package com.isc.edrak.semantic.cohere;

import com.isc.edrak.semantic.InputTypeSupport;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * The Cohere candidate, active only when {@code edrak.semantic.vendor=cohere}
 * selects it — the key alone does not select, so several keys in one
 * environment cannot pick a provider by accident. Contributes the
 * model and the input-type support beside it, which is what lets the adapter
 * honour {@code input-type:search_query} / {@code input-type:search_document}
 * for this provider and refuse it for any other.
 */
@Configuration
@ConditionalOnProperty(prefix = "edrak.semantic", name = "vendor", havingValue = "cohere")
public class CohereConfiguration {

    @Bean
    @ConditionalOnMissingBean(EmbeddingModel.class)
    EmbeddingModel cohereEmbeddingModel(CohereProperties properties) {
        if (properties.apiKey() == null) {
            // Selected by edrak.semantic.vendor and given no credential: say so
            // at startup rather than at the first 401.
            throw new IllegalStateException(
                    "edrak.semantic.vendor=cohere but edrak.semantic.cohere.api-key is not set "
                            + "(EDRAK_SEMANTIC_COHERE_API_KEY). The key lives in the keychain: "
                            + "source scripts/dev-secrets.sh.");
        }
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(properties.timeout());
        factory.setReadTimeout(properties.timeout());
        return new CohereEmbeddingModel(RestClient.builder().requestFactory(factory), properties);
    }

    @Bean
    InputTypeSupport cohereInputTypeSupport() {
        return new CohereInputTypeSupport();
    }
}
