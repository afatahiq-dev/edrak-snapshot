package com.isc.edrak.ingestion.candidate;

import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.isc.edrak.ingestion.CognitiveExtractor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.ObjectMapper;

import java.net.http.HttpClient;
import java.time.Duration;

/**
 * Declares the one C1 candidate a deployment asked for, by name.
 *
 * <p>{@code edrak.ingestion.extractor.candidate} selects it; absent, no bean
 * here exists and {@link com.isc.edrak.ingestion.ExtractionConfiguration}
 * registers the deterministic placeholder as it always has. That
 * auto-configuration runs after this scanned one, which is what lets its
 * {@code @ConditionalOnMissingBean} see the candidate and stand aside.
 *
 * <p>Every candidate that needs a credential refuses to start without one.
 * The alternative — a bean that exists and fails on the first document — is
 * a run that looks configured until it is not, and a C1 run is not the
 * place to find that out.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ExtractorProperties.class)
public class CandidateExtractorConfiguration {

    static final String PREFIX = "edrak.ingestion.extractor";

    @Bean
    @ConditionalOnProperty(prefix = PREFIX, name = "candidate", havingValue = "anthropic")
    CognitiveExtractor anthropicCandidateExtractor(ExtractorProperties properties) {
        var settings = properties.anthropic();
        require(settings.apiKey(), "anthropic", "ANTHROPIC_API_KEY");
        var builder = AnthropicOkHttpClient.builder()
                .apiKey(settings.apiKey())
                .timeout(settings.timeout())
                // Transport retries resend the same request; nothing rewrites the ask.
                .maxRetries(2);
        if (settings.baseUrl() != null) {
            builder.baseUrl(settings.baseUrl());
        }
        return new LlmCognitiveExtractor(
                new AnthropicCompletionProvider(builder.build(), settings), properties.batching());
    }

    @Bean
    @ConditionalOnProperty(prefix = PREFIX, name = "candidate", havingValue = "openai")
    CognitiveExtractor openAiCandidateExtractor(ExtractorProperties properties) {
        var settings = properties.openai();
        require(settings.apiKey(), "openai", "SPRING_AI_OPENAI_API_KEY");
        return new LlmCognitiveExtractor(
                new OpenAiCompletionProvider(httpClient(), new ObjectMapper(), settings), properties.batching());
    }

    @Bean
    @ConditionalOnProperty(prefix = PREFIX, name = "candidate", havingValue = "ollama")
    CognitiveExtractor ollamaCandidateExtractor(ExtractorProperties properties) {
        return new LlmCognitiveExtractor(
                new OllamaCompletionProvider(httpClient(), new ObjectMapper(), properties.ollama()),
                properties.batching());
    }

    @Bean
    @ConditionalOnProperty(prefix = PREFIX, name = "candidate", havingValue = "remote")
    CognitiveExtractor remoteCandidateExtractor(ExtractorProperties properties,
                                                org.springframework.beans.factory.ObjectProvider<com.isc.edrak.wire.WireTap> wire) {
        var settings = properties.remote();
        if (settings.url() == null) {
            throw new IllegalStateException(PREFIX + ".candidate=remote but " + PREFIX
                    + ".remote.url is not set; a remote candidate needs an endpoint.");
        }
        require(settings.token(), "remote", "EDRAK_LABEEB_TOKEN");
        // An agent, not a model provider: its conversation is on the wire (ADR-073).
        return new RemoteCognitiveExtractor(httpClient(), new ObjectMapper(), settings, wire.getIfAvailable());
    }

    private static HttpClient httpClient() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).build();
    }

    private static void require(String credential, String candidate, String variable) {
        if (credential == null) {
            throw new IllegalStateException(PREFIX + ".candidate=" + candidate + " but " + variable
                    + " is not in the environment; the candidate refuses to start without its credential.");
        }
    }
}
