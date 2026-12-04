package com.isc.edrak.security;

import com.isc.edrak.accounts.ConsoleAccounts;
import com.nimbusds.jwt.JWTParser;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;

/**
 * The resource server's decoder while console accounts are enabled (ADR-051 §4).
 *
 * <p>Reads the token's {@code iss} without verifying anything, only to choose
 * who verifies it: {@link ConsoleAccounts#ISSUER} goes to the accounts decoder
 * (HS256 under the accounts signing secret, issuer pinned, and the account
 * still active with the token issued after its {@code tokens_valid_after});
 * everything else goes to the decoder that exists without accounts, untouched.
 *
 * <p>By construction a token claiming {@code iss=edrak-console} never reaches
 * the existing decoder, so a token signed with the development secret cannot
 * pose as an account token; and an account-secret token claiming another
 * issuer reaches only the existing decoder, which does not know that secret
 * (startup refuses the two secrets being equal).
 */
final class ConsoleAccountJwtDecoder implements JwtDecoder {

    static final String SESSION_ENDED = "This console session has ended.";

    private final JwtDecoder accounts;
    private final JwtDecoder existing;

    ConsoleAccountJwtDecoder(JwtDecoder accounts, JwtDecoder existing) {
        this.accounts = accounts;
        this.existing = existing;
    }

    @Override
    public Jwt decode(String token) throws JwtException {
        return ConsoleAccounts.ISSUER.equals(unverifiedIssuer(token)) ? accounts.decode(token) : existing.decode(token);
    }

    /**
     * Null for anything that is not a readable JWT: the existing decoder then
     * refuses it in its own words, exactly as it did before accounts existed.
     */
    private static String unverifiedIssuer(String token) {
        try {
            var claims = JWTParser.parse(token).getJWTClaimsSet();
            return claims == null ? null : claims.getIssuer();
        } catch (Exception unreadable) {
            return null;
        }
    }

    /**
     * The decoder for tokens EdrakQi minted for a console account. Only these
     * tokens consult {@link ConsoleAccounts}; with no implementation available
     * every one of them is refused.
     */
    static JwtDecoder accountsDecoder(String signingSecret, ObjectProvider<ConsoleAccounts> consoleAccounts) {
        var key = new SecretKeySpec(signingSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        var decoder = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        OAuth2TokenValidator<Jwt> standard = JwtValidators.createDefaultWithIssuer(ConsoleAccounts.ISSUER);
        decoder.setJwtValidator(jwt -> {
            var result = standard.validate(jwt);
            if (result.hasErrors()) {
                return result;
            }
            var service = consoleAccounts.getIfAvailable();
            var subject = jwt.getSubject();
            var issuedAt = jwt.getIssuedAt();
            if (service == null || subject == null || issuedAt == null || !service.tokenStillValid(subject, issuedAt)) {
                return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", SESSION_ENDED, null));
            }
            return OAuth2TokenValidatorResult.success();
        });
        return decoder;
    }
}
