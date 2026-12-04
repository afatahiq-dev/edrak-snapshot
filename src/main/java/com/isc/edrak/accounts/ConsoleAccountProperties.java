package com.isc.edrak.accounts;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Console accounts (ADR-051). Off unless enabled; enabling requires a signing
 * secret of at least 32 bytes that is not the local development JWT secret.
 *
 * @param enabled            whether people may sign in with a console account
 * @param signingSecret      HS256 key for the tokens issued to accounts ({@code EDRAK_CONSOLE_ACCOUNT_SECRET})
 * @param tokenHours         lifetime of an issued token
 * @param minPasswordLength  shortest password accepted
 * @param maxFailedAttempts  consecutive failures before the account is locked
 * @param lockMinutes        how long a lock lasts
 * @param google             Google sign-in; off while no client id is set
 */
@ConfigurationProperties(prefix = "edrak.console.accounts")
public record ConsoleAccountProperties(boolean enabled, String signingSecret, Integer tokenHours,
                                       Integer minPasswordLength, Integer maxFailedAttempts, Integer lockMinutes,
                                       Google google) {

    /** @param clientId the OAuth client id the console's Google button uses and every ID token's {@code aud} must equal */
    public record Google(String clientId) {
        public boolean enabled() {
            return clientId != null && !clientId.isBlank();
        }
    }

    public int tokenHoursOrDefault() {
        return tokenHours == null ? 8 : tokenHours;
    }

    public int minPasswordLengthOrDefault() {
        return minPasswordLength == null ? 12 : minPasswordLength;
    }

    public int maxFailedAttemptsOrDefault() {
        return maxFailedAttempts == null ? 5 : maxFailedAttempts;
    }

    public int lockMinutesOrDefault() {
        return lockMinutes == null ? 15 : lockMinutes;
    }

    public boolean googleEnabled() {
        return enabled && google != null && google.enabled();
    }
}
