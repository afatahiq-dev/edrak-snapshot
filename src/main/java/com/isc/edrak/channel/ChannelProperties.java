package com.isc.edrak.channel;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * One person across channels (ADR-049 amendment 2). Off unless a handle secret of at least 32 bytes is set: without
 * it no handle can be kept safely, so nothing is linked, attributed or requested.
 *
 * @param handleSecret        HMAC key for channel handles ({@code EDRAK_CHANNEL_HANDLE_SECRET})
 * @param codeTtl             how long a link code stands (10 minutes)
 * @param codeAttempts        wrong codes an agent may send before the code is spent (5)
 * @param activationTtl       how long an activation link stands (24 hours)
 * @param minPasswordLength   shortest password an activation accepts (12)
 * @param consoleUrl          the console's public address, for the activation link
 *                            ({@code EDRAK_CONSOLE_PUBLIC_URL}, e.g. https://edrak.example.com/console/)
 * @param keycloak            the identity provider EdrakQi provisions accounts in
 */
@ConfigurationProperties(prefix = "edrak.channel")
public record ChannelProperties(String handleSecret, Duration codeTtl, Integer codeAttempts, Duration activationTtl,
                                Integer minPasswordLength, String consoleUrl, Keycloak keycloak) {

    /** Shortest secret accepted, in bytes. */
    public static final int MIN_SECRET_BYTES = 32;

    public ChannelProperties {
        codeTtl = codeTtl == null ? Duration.ofMinutes(10) : codeTtl;
        codeAttempts = codeAttempts == null || codeAttempts < 1 ? 5 : codeAttempts;
        activationTtl = activationTtl == null ? Duration.ofHours(24) : activationTtl;
        minPasswordLength = minPasswordLength == null || minPasswordLength < 12 ? 12 : minPasswordLength;
        keycloak = keycloak == null ? new Keycloak(null, null, null, null) : keycloak;
    }

    /** Whether channels are on: a secret long enough to key the handles. */
    public boolean enabled() {
        return handleSecret != null && handleSecret.getBytes(java.nio.charset.StandardCharsets.UTF_8).length >= MIN_SECRET_BYTES;
    }

    /**
     * EdrakQi's confidential client in the realm, whose service account may only manage users
     * ({@code EDRAK_ACCOUNTS_KEYCLOAK_*}).
     *
     * @param baseUrl      Keycloak's base, e.g. http://keycloak:8080/auth
     * @param realm        e.g. edrak-staging
     * @param clientId     edrak-accounts
     * @param clientSecret its secret
     */
    public record Keycloak(String baseUrl, String realm, String clientId, String clientSecret) {
        /** Whether accounts can be provisioned: every part is set. */
        public boolean configured() {
            return baseUrl != null && !baseUrl.isBlank() && realm != null && !realm.isBlank()
                    && clientId != null && !clientId.isBlank() && clientSecret != null && !clientSecret.isBlank();
        }
    }
}
