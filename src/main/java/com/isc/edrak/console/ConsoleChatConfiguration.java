package com.isc.edrak.console;

import com.anthropic.client.AnthropicClient;
import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * The Anthropic client behind the console chat.
 *
 * <p>Built only when the chat is enabled; the key is checked by the service
 * at the moment a chat is opened, so a missing key is a clear refusal on
 * that request rather than a context that fails to start.
 */
@Configuration
@ConditionalOnProperty(prefix = "edrak.console.chat", name = "enabled", havingValue = "true")
public class ConsoleChatConfiguration {

    /**
     * The conversation's model, chosen by {@code edrak.console.chat.provider}:
     * a configuration, so the LLM can be switched — Claude, ChatGPT's models,
     * an in-region OpenAI-compatible server — without touching a conversation.
     */
    @Bean
    com.isc.edrak.console.model.SwitchableConversationModel conversationModel(ConsoleChatProperties properties,
                                                                              org.springframework.beans.factory.ObjectProvider<AnthropicClient> anthropic,
                                                                              org.springframework.jdbc.core.JdbcTemplate jdbc, java.time.Clock clock,
                                                                              com.isc.edrak.console.model.UnifiedEndpointStore unified) {
        return new com.isc.edrak.console.model.SwitchableConversationModel(properties, anthropic.getIfAvailable(), jdbc, clock, unified);
    }

    @Bean
    AnthropicClient consoleAnthropicClient(ConsoleChatProperties properties) {
        var builder = AnthropicOkHttpClient.builder()
                .apiKey(properties.apiKey() == null || properties.apiKey().isBlank()
                        ? "unset" : properties.apiKey())
                .timeout(Duration.ofMinutes(10))
                .maxRetries(2);
        if (properties.baseUrl() != null && !properties.baseUrl().isBlank()) {
            builder.baseUrl(properties.baseUrl());
        }
        return builder.build();
    }
}
