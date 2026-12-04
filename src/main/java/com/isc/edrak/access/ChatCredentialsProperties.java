package com.isc.edrak.access;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Where a chat's agent credential comes from, read from the keys it has
 * always had under {@code edrak.console.chat}, so no deployment changes a
 * line. Bound here rather than with the rest of the chat's settings because
 * the MCP directory issues the same credential to test and call a connection,
 * and it must be able to do that in a deployment that has no console at all.
 *
 * @param keyTtl   how long a locally minted per-chat agent key lives
 * @param exchange the IdP token exchange; absent, keys are minted locally
 */
@ConfigurationProperties(prefix = "edrak.console.chat")
public record ChatCredentialsProperties(Duration keyTtl, Exchange exchange) {

    /**
     * The IdP token exchange for deployed environments: the realm's token
     * endpoint and the confidential chat client registered there. Absent,
     * the chat mints local keys — possible only where EdrakQi is the issuer.
     */
    public record Exchange(String tokenUrl, String clientId, String clientSecret) {
        public boolean configured() {
            return tokenUrl != null && !tokenUrl.isBlank() && clientId != null && !clientId.isBlank();
        }
    }

    public ChatCredentialsProperties {
        if (keyTtl == null) {
            keyTtl = Duration.ofHours(8);
        }
    }
}
