package com.isc.edrak.accounts;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Mints the HS256 bearer a console account works with (ADR-051 §3).
 *
 * <p>The secret is checked when the bean is built rather than when the first
 * person signs in: an instance that cannot mint safe tokens must not start
 * with accounts enabled and then fail one sign-in at a time. Too short, and
 * HS256 is guessable; equal to the local JWT secret, and anyone holding
 * {@code dev-token.sh} could mint an account token (or the reverse), which is
 * exactly the confusion a separate issuer exists to prevent.
 *
 * <p>{@code iat} is whole seconds, as JWT requires, but the account's
 * {@code tokensValidAfter} is not. A token minted in the same second a
 * password change bumped that instant would otherwise carry an {@code iat}
 * just before it and be refused the moment it was issued; so the issue time
 * is never earlier than {@code tokensValidAfter}, rounded up to the second.
 */
@Component
@ConditionalOnProperty(prefix = "edrak.console.accounts", name = "enabled", havingValue = "true")
public class HmacConsoleTokenIssuer implements ConsoleTokenIssuer {

    static final int MIN_SECRET_BYTES = 32;

    private final byte[] secret;
    private final Duration lifetime;
    private final Clock clock;

    public HmacConsoleTokenIssuer(ConsoleAccountProperties properties,
                                  @Value("${edrak.security.local-jwt.secret:}") String localJwtSecret,
                                  Clock clock) {
        var configured = properties.signingSecret();
        if (configured == null || configured.getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("Console accounts are enabled but edrak.console.accounts.signing-secret "
                    + "(EDRAK_CONSOLE_ACCOUNT_SECRET) is missing or shorter than " + MIN_SECRET_BYTES
                    + " bytes. Set a random secret of at least " + MIN_SECRET_BYTES
                    + " bytes, or disable console accounts.");
        }
        if (localJwtSecret != null && !localJwtSecret.isEmpty() && configured.equals(localJwtSecret)) {
            throw new IllegalStateException("Console accounts are enabled but edrak.console.accounts.signing-secret "
                    + "is the same as edrak.security.local-jwt.secret. Account tokens must be signed with their "
                    + "own secret; choose a different one.");
        }
        if (properties.tokenHoursOrDefault() <= 0) {
            throw new IllegalStateException("edrak.console.accounts.token-hours must be positive.");
        }
        this.secret = configured.getBytes(StandardCharsets.UTF_8);
        this.lifetime = Duration.ofHours(properties.tokenHoursOrDefault());
        this.clock = clock;
    }

    @Override
    public Issued issue(ConsoleAccount account) {
        var issuedAt = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        var validAfter = account.tokensValidAfter();
        if (validAfter != null && issuedAt.isBefore(validAfter)) {
            issuedAt = ceilingSecond(validAfter);
        }
        var expiresAt = issuedAt.plus(lifetime);
        var claims = new JWTClaimsSet.Builder()
                .issuer(ConsoleAccounts.ISSUER)
                .subject(account.username())
                .jwtID(UUID.randomUUID().toString())
                .issueTime(Date.from(issuedAt))
                .expirationTime(Date.from(expiresAt))
                .claim("function", account.function())
                .claim("clearance", account.clearance().name())
                // sorted, so one account's scope claim reads the same in every token it is issued
                .claim("scope", String.join(" ", new TreeSet<>(account.scopes())));
        if (account.displayName() != null && !account.displayName().isBlank()) {
            claims.claim("name", account.displayName());
        }
        if (account.mustChangePassword()) {
            claims.claim("must_change_password", true);
        }
        try {
            var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims.build());
            jwt.sign(new MACSigner(secret));
            return new Issued(jwt.serialize(), expiresAt);
        } catch (JOSEException exception) {
            throw new IllegalStateException("Could not sign a console account token.", exception);
        }
    }

    private static Instant ceilingSecond(Instant instant) {
        var truncated = instant.truncatedTo(ChronoUnit.SECONDS);
        return truncated.equals(instant) ? truncated : truncated.plusSeconds(1);
    }
}
