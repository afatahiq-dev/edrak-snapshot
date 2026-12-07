package com.isc.edrak.semantic;

import io.qdrant.client.QdrantClient;
import io.qdrant.client.QdrantGrpcClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the semantic index (M3).
 *
 * <p>The embedding adapter is chosen by property rather than by whatever the
 * classpath happens to offer (CC-9, ADR-019). The two adapters are not
 * interchangeable — one is a lexical hash, the other a real multilingual model
 * — and a deployment that got the placeholder by accident would answer every
 * cross-language question badly without ever reporting an error. Naming the
 * choice is what makes the wrong one impossible to arrive at silently.
 */
@Configuration
public class SemanticConfiguration {

    private static final Logger log = LoggerFactory.getLogger(SemanticConfiguration.class);

    /**
     * A declared {@link EmbeddingModel} still displaces this, which is how a
     * deployment supplies an adapter Edrak does not know about (section 2).
     *
     * <p>Named {@code edrakEmbeddingModel} rather than {@code embeddingModel}:
     * a Spring AI starter contributing a bean under the obvious name would
     * collide with this one, and the deployment that hit it would be the one
     * that had done exactly what CC-9 asks.
     *
     * @param springAi the Spring AI embedding model, if a starter contributed
     *                 one. Taken as an {@code ObjectProvider} so its absence is
     *                 a message rather than an unsatisfied dependency
     */
    private com.isc.edrak.semantic.bilingual.BilingualProperties bilingualProperties;

    @Bean
    @ConditionalOnMissingBean(EmbeddingModel.class)
    EmbeddingModel edrakEmbeddingModel(
            EmbeddingProperties properties,
            ObjectProvider<org.springframework.ai.embedding.EmbeddingModel> springAi,
            java.util.List<InputTypeSupport> inputTypes,
            ObjectProvider<com.isc.edrak.semantic.bilingual.BilingualProperties> bilingual,
            ObjectProvider<QueryEmbeddingCacheProperties> queryCache,
            ObjectProvider<io.micrometer.core.instrument.MeterRegistry> meters,
            ObjectProvider<ProjectionCeiling> ceiling,
            org.springframework.core.env.Environment environment) {
        this.bilingualProperties = bilingual.getIfAvailable();
        return switch (properties.provider()) {
            case SPRING_AI -> {
                requireOutsideVendorIsManaged(environment.getProperty("edrak.semantic.vendor"), properties);
                yield new QueryCeiling(cachedQueries(springAiEmbeddingModel(properties, springAi, inputTypes),
                        queryCache.getIfAvailable(QueryEmbeddingCacheProperties::defaults), meters),
                        ceiling.getIfAvailable(() -> new ProjectionCeiling(null)));
            }
            case HASHING -> hashingEmbeddingModel();
        };
    }

    /** The vendors whose models run outside ISC: their text leaves the boundary whatever the deployment says. */
    static final java.util.Set<String> OUTSIDE_VENDORS = java.util.Set.of("openrouter", "cohere", "voyage");

    /**
     * Mining checklist C-10: the projection ceiling applies by the declared deployment, so declaring an outside vendor
     * SELF_HOSTED or EMBEDDED would lift it while the text still left ISC. Refused at startup.
     */
    static void requireOutsideVendorIsManaged(String vendor, EmbeddingProperties properties) {
        if (vendor != null && OUTSIDE_VENDORS.contains(vendor.strip().toLowerCase(java.util.Locale.ROOT))
                && properties.deployment() != EmbeddingProfile.DeploymentMode.MANAGED_SERVICE) {
            throw new IllegalStateException("edrak.semantic.vendor=" + vendor.strip() + " runs outside ISC, but "
                    + "edrak.semantic.embedding.deployment is " + properties.deployment() + ". It must be "
                    + "MANAGED_SERVICE, so the projection ceiling holds (mining checklist C-10).");
        }
    }

    /**
     * The real adapter, spared repeated questions ({@link QueryEmbeddingCache}).
     *
     * <p>Here, around the adapter itself, rather than as a post-processor over
     * whatever {@code EmbeddingModel} bean exists. Two reasons. Geometry capture
     * is a post-processor and must wrap the cache, not be wrapped by it — it
     * joins each search to the vector it spent, and a hit outside it would be a
     * search with no embedding. And a deployment's own declared adapter, or a
     * test's, is handed to callers exactly as declared: what is cached is the
     * provider path whose cost made this necessary.
     *
     * <p>The hashing placeholder is not wrapped. It is in-JVM arithmetic that
     * costs less than a cache lookup, and leaving it bare keeps every
     * HASHING-profile test exercising exactly the objects it did before.
     *
     * <p>The meter registry is resolved on first use, not here: this bean is
     * built early, and pulling the registry forward to meet it is a cost paid
     * by every context for a counter nobody has read yet.
     */
    private EmbeddingModel cachedQueries(EmbeddingModel adapter, QueryEmbeddingCacheProperties cache,
                                         ObjectProvider<io.micrometer.core.instrument.MeterRegistry> meters) {
        if (!cache.enabled()) {
            log.info("Query-embedding cache is OFF (edrak.semantic.embedding.query-cache.enabled): "
                    + "every recall pays the provider once per arm that asks.");
            return adapter;
        }
        return new QueryEmbeddingCache(adapter, cache, meters::getIfAvailable);
    }

    /**
     * @param inputTypes every provider's way of carrying an {@code input_type}
     *                   that is on the classpath. The one that applies to the
     *                   configured delegate is used; none applying leaves the
     *                   adapter to refuse a declared input type at startup
     *                   rather than embed symmetrically. A list rather than a
     *                   single bean, because a developer with several keys in
     *                   the environment must not get a startup failure for it
     */
    private EmbeddingModel springAiEmbeddingModel(
            EmbeddingProperties properties,
            ObjectProvider<org.springframework.ai.embedding.EmbeddingModel> springAi,
            java.util.List<InputTypeSupport> inputTypes) {
        var delegate = springAi.getIfAvailable();
        if (delegate == null) {
            // Fail closed at startup. Falling back to the hashing model would
            // give an environment that asked for a real model an index full of
            // lexical vectors, under a profile id that says so, which nobody
            // would read until cross-language recall was already wrong.
            throw new IllegalStateException(
                    "edrak.semantic.embedding.provider is SPRING_AI but no Spring AI "
                            + "EmbeddingModel bean exists. Add an embedding starter and its "
                            + "configuration, or set the provider to HASHING and accept that "
                            + "cross-language recall will not work. Edrak will not fall back "
                            + "on its own: vectors from two embedding profiles are not "
                            + "comparable.");
        }
        var applicable = inputTypes.stream().filter(support -> support.supports(delegate)).toList();
        if (applicable.size() > 1) {
            throw new IllegalStateException(
                    "More than one InputTypeSupport applies to " + delegate.getClass().getName()
                            + ": " + applicable + ". A provider's options must have exactly one owner.");
        }
        var composed = bilingual(delegate);
        return new SpringAiEmbeddingModel(composed, properties,
                applicable.isEmpty() ? null : applicable.get(0));
    }

    /**
     * Bilingual composition (an A1 candidate definition): when
     * {@code edrak.semantic.bilingual.enabled}, every text is embedded with its
     * translation and the vectors averaged, over whichever provider is
     * selected. Off, the delegate is returned untouched.
     */
    private org.springframework.ai.embedding.EmbeddingModel bilingual(org.springframework.ai.embedding.EmbeddingModel delegate) {
        var b = bilingualProperties;
        if (b == null || !b.enabled()) {
            return delegate;
        }
        if (b.translatorEndpoint() == null) {
            throw new IllegalStateException("edrak.semantic.bilingual.enabled=true but edrak.semantic.bilingual.translator-endpoint is not set.");
        }
        var factory = new org.springframework.http.client.SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(b.timeout());
        factory.setReadTimeout(b.timeout());
        var translator = new com.isc.edrak.semantic.bilingual.HttpTranslator(
                org.springframework.web.client.RestClient.builder().requestFactory(factory), b);
        log.info("Bilingual composition ON over {}: every text embedded with its translation (weight {}) — a distinct candidate identity.",
                delegate.getClass().getSimpleName(), b.weight());
        return new com.isc.edrak.semantic.bilingual.BilingualEmbeddingModel(delegate, translator, b.weight());
    }

    /**
     * The in-boundary translator as a bean of its own, for surfaces that need a
     * translation without the embedding — the console's Arabic rendering falls
     * back to it when the MCP renderer and the conversation's model both
     * decline.
     *
     * <p>Conditioned on the translator's <em>endpoint</em>, not on the
     * bilingual composition. Those are two different concerns that happened to
     * share one flag, and on 6 October 2026 the embedding composition was
     * parked — the managed provider matches across languages on its own — which
     * silently took the console's last-resort Arabic translator with it. The
     * translation service is still deployed and still has its token; whether
     * perception composes over it has nothing to do with whether a screen can
     * ask it for a sentence.
     *
     * <p>The properties arrive as a parameter rather than from the field this
     * class also keeps. The field is assigned as a side effect of the embedding
     * bean method, so a context that happened to build this bean first would
     * get the identity lambda below and a fallback that silently returned its
     * input — a no-op wearing the shape of a translator.
     */
    @org.springframework.context.annotation.Bean
    @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(prefix = "edrak.semantic.bilingual", name = "translator-endpoint")
    com.isc.edrak.semantic.bilingual.Translator inBoundaryTranslator(
            ObjectProvider<com.isc.edrak.semantic.bilingual.BilingualProperties> bilingual) {
        var b = bilingual.getIfAvailable();
        if (b == null || b.translatorEndpoint() == null) {
            return (texts, source, target) -> texts;
        }
        var factory = new org.springframework.http.client.SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(b.timeout());
        factory.setReadTimeout(b.timeout());
        return new com.isc.edrak.semantic.bilingual.HttpTranslator(org.springframework.web.client.RestClient.builder().requestFactory(factory), b);
    }

    private EmbeddingModel hashingEmbeddingModel() {
        log.warn("Embedding provider is HASHING: a deterministic lexical placeholder, not a "
                + "semantic model. It cannot match text across languages, so section 25's "
                + "Arabic-to-English recall does not work under it. Set "
                + "edrak.semantic.embedding.provider=SPRING_AI with an embedding starter "
                + "before this environment is used for anything but development.");
        return new HashingEmbeddingModel();
    }

    /**
     * One breaker for the semantic leg, shared by every caller.
     *
     * <p>A per-caller breaker would learn nothing: the point is that the
     * hundredth request benefits from what the first three discovered.
     */
    @Bean
    SemanticCircuitBreaker semanticCircuitBreaker(QdrantProperties properties,
                                                 java.time.Clock clock) {
        return new SemanticCircuitBreaker(properties.breakerFailureThreshold(),
                properties.breakerOpenDuration(), clock);
    }

    /**
     * The two index beans are selected by the same property with opposite
     * values, so exactly one always exists and neither depends on the order
     * beans happen to be defined in. {@code @ConditionalOnBean} would be the
     * obvious choice and is the wrong one: outside auto-configuration its
     * result depends on bean-definition ordering.
     */
    @Bean
    @ConditionalOnProperty(prefix = "edrak.semantic", name = "enabled", havingValue = "true",
            matchIfMissing = true)
    SemanticIndex qdrantSemanticIndex(QdrantClient client, QdrantProperties properties) {
        return new QdrantSemanticIndex(client, properties);
    }

    @Bean
    @ConditionalOnProperty(prefix = "edrak.semantic", name = "enabled", havingValue = "false")
    SemanticIndex disabledSemanticIndex() {
        return new DisabledSemanticIndex();
    }

    /**
     * Absent when the semantic index is switched off, which is how an
     * environment runs canonical memory alone — the state every deployment is
     * in before M3 is rolled out to it.
     */
    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(prefix = "edrak.semantic", name = "enabled", havingValue = "true",
            matchIfMissing = true)
    QdrantClient qdrantClient(QdrantProperties properties) {
        var builder = QdrantGrpcClient.newBuilder(
                properties.host(), properties.port(), properties.useTls());
        if (properties.apiKey() != null && !properties.apiKey().isBlank()) {
            builder = builder.withApiKey(properties.apiKey());
        }
        return new QdrantClient(builder.build());
    }
}
