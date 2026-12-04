package com.isc.edrak.access;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * The chat's credential source exists whether or not the chat is enabled, or
 * there is a console at all: the console's chat needs it, and so does the MCP
 * directory when it tests a connection.
 */
@Configuration
public class ChatCredentialsConfiguration {

    /**
     * Where the chat's agent credential comes from: the IdP by token exchange
     * when configured (every deployed environment), else EdrakQi's own local
     * key — which only works where the local signer is the issuer.
     */
    @Bean
    ChatAgentCredentials chatAgentCredentials(ChatCredentialsProperties properties, AgentKeyService agentKeys) {
        var x = properties.exchange();
        if (x != null && x.configured()) {
            var factory = new org.springframework.http.client.SimpleClientHttpRequestFactory();
            factory.setConnectTimeout(Duration.ofSeconds(10));
            factory.setReadTimeout(Duration.ofSeconds(20));
            return new TokenExchangeChatCredentials(org.springframework.web.client.RestClient.builder().requestFactory(factory),
                    x.tokenUrl(), x.clientId(), x.clientSecret());
        }
        return new LocalKeyChatCredentials(agentKeys, properties.keyTtl());
    }

}
