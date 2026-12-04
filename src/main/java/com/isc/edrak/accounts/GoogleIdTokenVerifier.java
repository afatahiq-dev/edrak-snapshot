package com.isc.edrak.accounts;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.stereotype.Component;

import java.net.MalformedURLException;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Verifies the ID token Google Identity Services hands the console (ADR-051 §6)
 * and gives back the address it vouches for — nothing else of it is kept, and
 * it is never a bearer to EdrakQi.
 *
 * <p>Accepted only when: signed RS256 by a key in Google's published set
 * (cached), {@code iss} is Google, {@code aud} is exactly this console's client
 * id, {@code exp}/{@code iat} hold within a minute of skew, and {@code email}
 * is present and {@code email_verified} true. Any other token answers empty;
 * why is logged at debug, the token never.
 *
 * <p>A bean only while accounts are enabled and a Google client id is set.
 */
@Component
@Conditional(GoogleIdTokenVerifier.GoogleSignInEnabled.class)
public class GoogleIdTokenVerifier {

    private static final Logger log = LoggerFactory.getLogger(GoogleIdTokenVerifier.class);

    static final String GOOGLE_CERTS = "https://www.googleapis.com/oauth2/v3/certs";
    static final Set<String> GOOGLE_ISSUERS = Set.of("accounts.google.com", "https://accounts.google.com");
    static final int CLOCK_SKEW_SECONDS = 60;
    private static final Duration KEYS_LIVE = Duration.ofHours(1);
    private static final Duration KEYS_REFRESH_TIMEOUT = Duration.ofSeconds(15);

    private final String clientId;
    private final DefaultJWTProcessor<SecurityContext> processor;

    @Autowired
    public GoogleIdTokenVerifier(ConsoleAccountProperties properties) {
        this(properties.google().clientId(), googleKeys());
    }

    /** @param keys where signing keys come from; tests pass a fixed set, the bean Google's cached JWKS */
    public GoogleIdTokenVerifier(String clientId, JWKSource<SecurityContext> keys) {
        if (clientId == null || clientId.isBlank()) {
            throw new IllegalArgumentException("A Google client id is required to verify Google ID tokens.");
        }
        this.clientId = clientId.strip();
        var claims = new DefaultJWTClaimsVerifier<SecurityContext>(this.clientId, null,
                Set.of("iss", "sub", "aud", "exp", "iat", "email"));
        claims.setMaxClockSkew(CLOCK_SKEW_SECONDS);
        this.processor = new DefaultJWTProcessor<>();
        processor.setJWSKeySelector(new JWSVerificationKeySelector<>(JWSAlgorithm.RS256, keys));
        processor.setJWTClaimsSetVerifier(claims);
    }

    /** The lower-cased, Google-verified email the token vouches for; empty when the token does not hold. */
    public Optional<String> verify(String idToken) {
        if (idToken == null || idToken.isBlank()) {
            return Optional.empty();
        }
        JWTClaimsSet claims;
        try {
            claims = processor.process(idToken.strip(), null);
        } catch (Exception e) {
            log.debug("Google ID token refused: {}", e.getMessage());
            return Optional.empty();
        }
        if (!GOOGLE_ISSUERS.contains(claims.getIssuer())) {
            log.debug("Google ID token refused: issuer {} is not Google", claims.getIssuer());
            return Optional.empty();
        }
        if (claims.getAudience().size() != 1 || !clientId.equals(claims.getAudience().getFirst())) {
            log.debug("Google ID token refused: audience is not exactly this console's client id");
            return Optional.empty();
        }
        var issuedAt = claims.getIssueTime();
        if (issuedAt == null || issuedAt.toInstant().isAfter(Instant.now().plusSeconds(CLOCK_SKEW_SECONDS))) {
            log.debug("Google ID token refused: issued in the future");
            return Optional.empty();
        }
        if (!emailVerified(claims.getClaim("email_verified"))) {
            log.debug("Google ID token refused: email not verified by Google");
            return Optional.empty();
        }
        var email = claims.getClaim("email");
        if (!(email instanceof String address) || address.isBlank()) {
            log.debug("Google ID token refused: no email");
            return Optional.empty();
        }
        return Optional.of(address.strip().toLowerCase(Locale.ROOT));
    }

    private static boolean emailVerified(Object claim) {
        return Boolean.TRUE.equals(claim) || (claim instanceof String s && "true".equalsIgnoreCase(s.strip()));
    }

    private static JWKSource<SecurityContext> googleKeys() {
        try {
            return JWKSourceBuilder.<SecurityContext>create(URI.create(GOOGLE_CERTS).toURL())
                    .cache(KEYS_LIVE.toMillis(), KEYS_REFRESH_TIMEOUT.toMillis())
                    .build();
        } catch (MalformedURLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Accounts enabled and a non-blank Google client id: an empty {@code client-id} placeholder does not count. */
    static class GoogleSignInEnabled implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return Binder.get(context.getEnvironment())
                    .bind("edrak.console.accounts", ConsoleAccountProperties.class)
                    .map(ConsoleAccountProperties::googleEnabled)
                    .orElse(false);
        }
    }
}
