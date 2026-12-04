package com.isc.edrak.accounts;

import com.isc.edrak.common.Classification;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/**
 * A person let into the console by a super admin (ADR-051). Never carries the
 * password hash: nothing outside {@link ConsoleAccounts}' implementation ever
 * holds one.
 *
 * @param username          lower-case, unique; the token's {@code sub}
 * @param email             the Google account allowed to sign in as this person, lower-case; null if none
 * @param hasPassword       whether a password sign-in is possible
 * @param tokensValidAfter  tokens issued before this instant are refused
 */
public record ConsoleAccount(UUID id, String username, String displayName, String email, boolean googleAllowed,
                             boolean hasPassword, boolean mustChangePassword, String function,
                             Classification clearance, Set<String> scopes, boolean active, Instant lockedUntil,
                             Instant tokensValidAfter, Instant createdAt, String createdBy, Instant lastSignInAt,
                             String lastSignInMethod) {

    public boolean isSuperAdmin() {
        return scopes.contains(ConsoleAccounts.SCOPE_ADMIN);
    }
}
