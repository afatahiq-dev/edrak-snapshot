package com.isc.edrak.accounts;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Google sign-in (ADR-051 §6): the console posts the ID token Google Identity
 * Services gave it; EdrakQi verifies it, discards it, and — when the address
 * belongs to an active account with Google allowed — answers with a bearer of
 * its own.
 *
 * <p>A token that does not verify and an address that is not allowed get the
 * same {@code 401} and the same words, so the endpoint does not tell anyone
 * which addresses have accounts. Only verified attempts reach
 * {@link ConsoleAccounts}, which audits them; an unverifiable token is logged,
 * not audited, because nothing in it can be trusted to name anyone.
 *
 * <p>Present while accounts are enabled; {@code 404} until a Google client id is set.
 */
@RestController
@RequestMapping("/api/v1/console/session/google")
@ConditionalOnProperty(prefix = "edrak.console.accounts", name = "enabled", havingValue = "true")
public class GoogleSessionController {

    private static final Logger log = LoggerFactory.getLogger(GoogleSessionController.class);

    static final String REFUSED = "This Google account is not allowed into the console.";
    static final String RETRY_AFTER_SECONDS = "60";

    public record GoogleCredential(String credential) {
    }

    private final ObjectProvider<GoogleIdTokenVerifier> verifier;
    private final ConsoleAccounts accounts;
    private final ConsoleTokenIssuer tokens;
    private final SignInThrottle throttle;

    public GoogleSessionController(ObjectProvider<GoogleIdTokenVerifier> verifier, ConsoleAccounts accounts,
                                   ConsoleTokenIssuer tokens, SignInThrottle throttle) {
        this.verifier = verifier;
        this.accounts = accounts;
        this.tokens = tokens;
        this.throttle = throttle;
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> signIn(@RequestBody(required = false) GoogleCredential request,
                                                      HttpServletRequest http) {
        var google = verifier.getIfAvailable();
        if (google == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Map.of("message", "Google sign-in is not enabled on this instance."));
        }
        var remoteAddress = http.getRemoteAddr();
        if (!throttle.tryAcquire(remoteAddress)) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .header(HttpHeaders.RETRY_AFTER, RETRY_AFTER_SECONDS)
                    .body(Map.of("message", "Too many sign-in attempts. Try again in a minute."));
        }
        if (request == null || request.credential() == null || request.credential().isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("message", "credential is required."));
        }
        var email = google.verify(request.credential());
        if (email.isEmpty()) {
            log.info("Google sign-in refused: token did not verify");
            return refused();
        }
        var signIn = accounts.signInWithGoogle(email.get(), remoteAddress);
        if (signIn.outcome() != ConsoleAccounts.Outcome.SIGNED_IN || signIn.account().isEmpty()) {
            return refused();
        }
        // A Google sign-in is not a temporary password, and its token never says the password must change:
        // a person given a first password and Google would otherwise be sent to a change-password screen
        // asking for a password they may never have been told (security review, 11 October). The flag
        // stays on the account for the day they sign in with the password.
        var issued = tokens.issue(withoutPasswordChange(signIn.account().get()));
        return ResponseEntity.ok(Map.of("token", issued.token(), "expiresAt", issued.expiresAt().toString(),
                "mustChangePassword", false));
    }

    static ConsoleAccount withoutPasswordChange(ConsoleAccount a) {
        return new ConsoleAccount(a.id(), a.username(), a.displayName(), a.email(), a.googleAllowed(), a.hasPassword(),
                false, a.function(), a.clearance(), a.scopes(), a.active(), a.lockedUntil(), a.tokensValidAfter(),
                a.createdAt(), a.createdBy(), a.lastSignInAt(), a.lastSignInMethod());
    }

    private static ResponseEntity<Map<String, Object>> refused() {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("message", REFUSED));
    }
}
