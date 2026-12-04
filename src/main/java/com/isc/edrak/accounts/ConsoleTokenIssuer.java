package com.isc.edrak.accounts;

import java.time.Instant;

/**
 * Mints the bearer a console account works with (ADR-051): HS256 under
 * {@code edrak.console.accounts.signing-secret}, {@code iss} {@link ConsoleAccounts#ISSUER},
 * {@code sub} the username, a {@code jti}, {@code iat}/{@code exp}, and the
 * claims {@code CallerIdentityResolver} reads: {@code function}, {@code clearance},
 * {@code scope} (space-separated), plus {@code name} (display name) and
 * {@code must_change_password} when set. Never {@code agent_id}: an account is a person.
 */
public interface ConsoleTokenIssuer {

    record Issued(String token, Instant expiresAt) {
    }

    Issued issue(ConsoleAccount account);
}
