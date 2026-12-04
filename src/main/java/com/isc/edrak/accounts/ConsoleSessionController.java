package com.isc.edrak.accounts;

import com.isc.edrak.api.dto.ApiError;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.observability.CorrelationId;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

/**
 * Password sign-in and the signed-in person's own password change (ADR-051 §5).
 *
 * <p>Exists only while console accounts are enabled, so with them off these
 * paths answer {@code 404} like any other unknown route — nothing advertises
 * a door that is shut.
 *
 * <p>A refusal says one thing whatever caused it: an unknown username, a
 * wrong password and an inactive account all read the same, so the response
 * cannot be used to learn who has an account. A lock is the one exception
 * the ADR allows ({@code 423}), and even then the body says only "later",
 * never when: the unlock instant would tell a guesser exactly when to resume.
 *
 * <p>Every request costs one attempt from the remote address's budget before
 * anything else is looked at, malformed ones included, so a flood of bad
 * requests is throttled as surely as a flood of guesses. The change-password
 * endpoint spends from the same budget: it also checks a password.
 */
@RestController
@RequestMapping("/api/v1/console/session")
@ConditionalOnProperty(prefix = "edrak.console.accounts", name = "enabled", havingValue = "true")
public class ConsoleSessionController {

    static final String REFUSED = "The username or password is not right.";
    static final String LOCKED = "Too many attempts; try again later.";
    static final String RATE_LIMITED = "Too many sign-in attempts from this address; try again shortly.";
    static final String NOT_AN_ACCOUNT = "Only a console account has a password here.";

    private final ConsoleAccounts accounts;
    private final ConsoleTokenIssuer issuer;
    private final SignInRateLimiter rateLimiter;

    public ConsoleSessionController(ConsoleAccounts accounts, ConsoleTokenIssuer issuer,
                                    SignInRateLimiter rateLimiter) {
        this.accounts = accounts;
        this.issuer = issuer;
        this.rateLimiter = rateLimiter;
    }

    /** Never echo either field: a record's generated {@code toString} would put the password in any log line. */
    public record PasswordSignInRequest(String username, String password) {
        @Override
        public String toString() {
            return "PasswordSignInRequest[username=" + username + ", password=***]";
        }
    }

    public record ChangePasswordRequest(String currentPassword, String newPassword) {
        @Override
        public String toString() {
            return "ChangePasswordRequest[***]";
        }
    }

    /** @param expiresAt ISO-8601, so the console can schedule the return to the sign-in screen */
    public record SessionResponse(String token, String expiresAt, boolean mustChangePassword) {
    }

    @PostMapping("/password")
    public ResponseEntity<?> signIn(@RequestBody(required = false) PasswordSignInRequest request,
                                    HttpServletRequest http) {
        var remote = http.getRemoteAddr();
        if (!rateLimiter.tryAcquire(remote)) {
            return tooMany(remote);
        }
        if (request == null || blank(request.username()) || blank(request.password())) {
            return error(HttpStatus.BAD_REQUEST, request == null || blank(request.username())
                    ? "username: must not be blank" : "password: must not be blank");
        }
        var result = accounts.signInWithPassword(request.username(), request.password(), remote);
        return switch (result.outcome()) {
            case SIGNED_IN -> result.account()
                    .<ResponseEntity<?>>map(account -> ResponseEntity.ok(session(account)))
                    // SIGNED_IN without an account breaks the contract; refusing is the only safe reading
                    .orElseGet(() -> error(HttpStatus.UNAUTHORIZED, REFUSED));
            case LOCKED -> error(HttpStatus.LOCKED, LOCKED);
            case REFUSED -> error(HttpStatus.UNAUTHORIZED, REFUSED);
        };
    }

    /**
     * Whose password changes comes from the verified token, never the body:
     * a person can only change their own. Only a token this service issued
     * has a password behind it; an OIDC or local-mode bearer is refused.
     */
    @PostMapping("/change-password")
    public ResponseEntity<?> changePassword(@RequestBody(required = false) ChangePasswordRequest request,
                                            HttpServletRequest http) {
        var jwt = currentJwt();
        if (jwt == null || !ConsoleAccounts.ISSUER.equals(issuerOf(jwt)) || blank(jwt.getSubject())) {
            return error(HttpStatus.FORBIDDEN, NOT_AN_ACCOUNT);
        }
        var remote = http.getRemoteAddr();
        if (!rateLimiter.tryAcquire(remote)) {
            return tooMany(remote);
        }
        if (request == null || blank(request.currentPassword()) || blank(request.newPassword())) {
            return error(HttpStatus.BAD_REQUEST, request == null || blank(request.currentPassword())
                    ? "currentPassword: must not be blank" : "newPassword: must not be blank");
        }
        var account = accounts.changeOwnPassword(jwt.getSubject(), request.currentPassword(), request.newPassword());
        return ResponseEntity.ok(session(account));
    }

    /** A new password that breaks the rules: the service's message names the rule, never the password. */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiError> invalid(IllegalArgumentException exception) {
        return error(HttpStatus.BAD_REQUEST, exception.getMessage());
    }

    @ExceptionHandler(NotAuthorizedException.class)
    public ResponseEntity<ApiError> notAuthorized(NotAuthorizedException exception) {
        return error(HttpStatus.FORBIDDEN, exception.getMessage());
    }

    private SessionResponse session(ConsoleAccount account) {
        var issued = issuer.issue(account);
        return new SessionResponse(issued.token(), issued.expiresAt().toString(), account.mustChangePassword());
    }

    private ResponseEntity<ApiError> tooMany(String remote) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(rateLimiter.retryAfterSeconds(remote)))
                .contentType(MediaType.APPLICATION_JSON)
                .body(body(HttpStatus.TOO_MANY_REQUESTS, RATE_LIMITED));
    }

    private static ResponseEntity<ApiError> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(body(status, message));
    }

    private static ApiError body(HttpStatus status, String message) {
        return new ApiError(Instant.now(), status.value(), status.getReasonPhrase(), message, CorrelationId.current());
    }

    private static Jwt currentJwt() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication instanceof JwtAuthenticationToken token ? token.getToken() : null;
    }

    private static String issuerOf(Jwt jwt) {
        // getIssuer() insists on a URL; "edrak-console" is not one
        return jwt.getClaimAsString("iss");
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
