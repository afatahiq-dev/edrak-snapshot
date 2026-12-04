package com.isc.edrak.security;

import com.isc.edrak.accounts.ConsoleAccountProperties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Identity first (Constitution): a person signs in with the identity ISC
 * already holds; nobody is asked to paste a token. This public endpoint
 * tells the console where that identity lives — the enterprise IdP's
 * issuer and the console's public client — so the browser can run the
 * authorization-code flow with PKCE against it. Where no IdP is configured
 * (development, the local signer), it says so and the console falls back to
 * the token box, which is an engineering surface.
 *
 * <p>When console accounts are enabled (ADR-051) it also says so, under
 * {@code accounts}: password sign-in is always offered, and Google sign-in
 * with the client id the console's button needs when one is configured.
 * Without accounts the field is absent and the response is what it always was.
 *
 * <p>Served at {@code /api/v1/identity}, because where identity lives is the
 * resource server's to say and any console needs it before it holds a token.
 * The console's route stays as an alias on the same handler. Both are open, by
 * the same rule in {@link SecurityConfig}.
 */
@RestController
@RequestMapping({"/api/v1/identity", "/api/v1/console/identity"})
public class IdentityController {

    private final String issuer;
    private final String clientId;
    private final boolean localJwt;
    private final ConsoleAccountProperties consoleAccounts;

    public IdentityController(@Value("${edrak.console.oidc.issuer:${spring.security.oauth2.resourceserver.jwt.issuer-uri:}}") String issuer,
                              @Value("${edrak.console.oidc.client-id:edrak-console}") String clientId,
                              @Value("${edrak.security.local-jwt.enabled:false}") boolean localJwt,
                              ConsoleAccountProperties consoleAccounts) {
        this.issuer = issuer == null ? "" : issuer.strip();
        this.clientId = clientId;
        this.localJwt = localJwt;
        this.consoleAccounts = consoleAccounts;
    }

    @GetMapping
    public Map<String, Object> identity() {
        Map<String, Object> identity = new LinkedHashMap<>();
        if (!issuer.isBlank()) {
            identity.put("mode", "oidc");
            identity.put("issuer", issuer);
            identity.put("clientId", clientId);
            identity.put("accountUrl", issuer + "/account");
            identity.put("scopes", "openid edrak.read edrak.propose edrak.validate");
        } else {
            identity.put("mode", localJwt ? "token" : "none");
        }
        if (consoleAccounts != null && consoleAccounts.enabled()) {
            Map<String, Object> accounts = new LinkedHashMap<>();
            accounts.put("password", true);
            accounts.put("google", consoleAccounts.googleEnabled()
                    ? Map.of("clientId", consoleAccounts.google().clientId().strip())
                    : null);
            identity.put("accounts", accounts);
        }
        return identity;
    }
}
