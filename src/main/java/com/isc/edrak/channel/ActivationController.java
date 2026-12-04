package com.isc.edrak.channel;

import com.isc.edrak.accounts.SignInRateLimiter;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.util.Map;

/**
 * The activation page's two calls (ADR-049 amendment 2, decision 9), before anyone is signed in: the person holds
 * only the link. An unknown, used or expired token answers the same 404. Both calls share one budget per remote
 * address, the sign-in door's (ADR-051: 20 a minute), kept here whether or not console accounts are on.
 */
@RestController
@RequestMapping("/api/v1/activation")
public class ActivationController {

    private final AccessRequests requests;
    private final SignInRateLimiter limiter;

    public ActivationController(AccessRequests requests, Clock clock) {
        this.requests = requests;
        // Its own counter, not the sign-in endpoints' bean: that one exists only where console accounts are on.
        this.limiter = new SignInRateLimiter(clock);
    }

    /** Never echoes the password: a record's generated toString would put it in any log line. */
    public record ActivateRequest(String token, String password) {
        @Override
        public String toString() {
            return "ActivateRequest[***]";
        }
    }

    public record LookupRequest(String token) {
        @Override
        public String toString() {
            return "LookupRequest[***]";
        }
    }

    /**
     * Who the link is for. A POST with the token in the body, never a GET with it in the path: the proxy's access log
     * records every path, and would keep the link there.
     */
    @PostMapping("/lookup")
    public ResponseEntity<?> lookup(@RequestBody(required = false) LookupRequest body, HttpServletRequest http) {
        var remote = http.getRemoteAddr();
        if (!limiter.tryAcquire(remote)) {
            return tooMany(remote);
        }
        enabled();
        return ResponseEntity.ok(requests.activation(body == null ? null : body.token()));
    }

    @PostMapping
    public ResponseEntity<?> activate(@RequestBody(required = false) ActivateRequest body, HttpServletRequest http) {
        var remote = http.getRemoteAddr();
        if (!limiter.tryAcquire(remote)) {
            return tooMany(remote);
        }
        enabled();
        if (body == null) {
            throw AccessRequests.activationNotFound();
        }
        return ResponseEntity.ok(requests.activate(body.token(), body.password()));
    }

    private void enabled() {
        if (!requests.enabled()) {
            throw AccessRequests.activationNotFound();
        }
    }

    private ResponseEntity<?> tooMany(String remote) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(limiter.retryAfterSeconds(remote)))
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("status", 429, "code", "TOO_MANY_ATTEMPTS",
                        "message", "Too many attempts from this address; wait a minute and try again."));
    }
}
