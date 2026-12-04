package com.isc.edrak.semantic.openrouter;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import com.isc.edrak.semantic.EmbeddingProperties;

/**
 * Offers the managed embedding delegate when, and only when,
 * {@code edrak.semantic.vendor=openrouter} names it.
 *
 * <p>Shaped exactly like {@code BgeM3Configuration} and selected the same way,
 * so the vendors remain mutually exclusive by value and no classpath accident
 * can reach this one. That matters more here than for the sovereign
 * candidates: this is the path on which governed text leaves the boundary.
 *
 * <p>Fails closed at startup and says which of the two things is missing. A
 * path that starts without a key fails at the first embed of a re-index
 * instead, which is the expensive moment to find out.
 */
@Configuration
@ConditionalOnProperty(prefix = "edrak.semantic", name = "vendor", havingValue = "openrouter")
public class OpenRouterConfiguration {

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(OpenRouterConfiguration.class);

    /**
     * @param embedding the house's embedding properties, read here for one
     *                  reason: the model this adapter asks for must be the
     *                  model the profile identity records. Taking it from
     *                  {@code edrak.semantic.embedding.model} rather than
     *                  holding a second constant means the two cannot drift,
     *                  and a drift between them is the one error that moves
     *                  every stored vector while the identity denies it
     *                  (ADR-030).
     */
    @Bean
    @ConditionalOnMissingBean(EmbeddingModel.class)
    EmbeddingModel openRouterEmbeddingModel(OpenRouterProperties properties, EmbeddingProperties embedding) {
        if (properties.apiKey() == null) {
            throw new IllegalStateException(
                    "edrak.semantic.vendor=openrouter but no key is set. "
                            + "OPENROUTER_EMBEDDING_API_KEY is required, and this path sends text "
                            + "outside the boundary — the sovereign service (vendor=bge-m3) "
                            + "remains available and is what ruling R5 keeps as the target for "
                            + "restricted data.");
        }
        if (embedding.model() == null || embedding.model().isBlank()) {
            throw new IllegalStateException(
                    "edrak.semantic.vendor=openrouter requires edrak.semantic.embedding.model to "
                            + "name the model, because the model asked for and the model recorded "
                            + "in the profile identity must be the same string. Set it to the "
                            + "provider's id, e.g. openai/text-embedding-3-large.");
        }
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(properties.timeout());
        factory.setReadTimeout(properties.timeout());
        log.info("Managed embeddings selected: {} at {}, {} dimensions, {} per batch, {} attempts. "
                        + "Text leaves the boundary on this path (ruling R5); the sovereign path "
                        + "is vendor=bge-m3.",
                embedding.model(), properties.endpoint(), properties.dimensions(),
                properties.batch(), properties.attempts());
        return new OpenRouterEmbeddingModel(
                RestClient.builder().requestFactory(factory), properties, embedding.model());
    }
}
