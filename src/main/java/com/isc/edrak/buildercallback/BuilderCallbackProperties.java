package com.isc.edrak.buildercallback;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * Where EdrakQi calls the builder when a build request changes (ADR-101, owner's decision of 3 November 2026).
 *
 * <p>Off unless {@code url} is set (env {@code EDRAK_BUILDER_CALLBACK_URL}); the URL comes from configuration only,
 * never from a request. When it is set the secret (env {@code EDRAK_BUILDER_CALLBACK_SECRET}) must be at least
 * {@value #MIN_SECRET_BYTES} bytes, and the URL must be https outside the local and test profiles: the application
 * refuses to start otherwise ({@link BuilderCallbacks}). The secret is never logged or returned; {@link #toString()}
 * leaves it out.
 *
 * @param url            the builder's callback endpoint; empty = off
 * @param secret         the HMAC-SHA256 key both sides hold; a secret
 * @param connectTimeout how long a connection may take
 * @param requestTimeout how long the builder has to answer one POST
 * @param maxAttempts    attempts before an event is PARKED
 * @param initialBackoff the wait after the first failure; doubled after each further failure
 * @param maxBackoff     the longest wait between two attempts
 * @param pollEvery      how often the worker looks for events that are due
 */
@ConfigurationProperties(prefix = "edrak.builder-callback")
public record BuilderCallbackProperties(String url, String secret, Duration connectTimeout, Duration requestTimeout,
                                        Integer maxAttempts, Duration initialBackoff, Duration maxBackoff,
                                        Duration pollEvery) {

    public static final int MIN_SECRET_BYTES = 32;

    public BuilderCallbackProperties {
        url = url == null || url.isBlank() ? null : url.strip();
        // Not stripped: a secret with whitespace around it is refused at startup (invalid), never silently changed,
        // so the bytes EdrakQi signs with are the bytes the builder was given.
        secret = secret == null || secret.isEmpty() ? null : secret;
        connectTimeout = positive(connectTimeout, Duration.ofSeconds(5));
        requestTimeout = positive(requestTimeout, Duration.ofSeconds(10));
        maxAttempts = maxAttempts == null || maxAttempts < 1 ? 10 : maxAttempts;
        initialBackoff = positive(initialBackoff, Duration.ofSeconds(30));
        maxBackoff = positive(maxBackoff, Duration.ofHours(1));
        pollEvery = positive(pollEvery, Duration.ofSeconds(15));
    }

    private static Duration positive(Duration d, Duration fallback) {
        return d == null || d.isNegative() || d.isZero() ? fallback : d;
    }

    public boolean enabled() {
        return url != null;
    }

    /**
     * Why this configuration may not start, or null when it may. Names variables, never values.
     *
     * @param plainHttpAllowed whether an http URL is allowed (the local and test profiles)
     */
    public String invalid(boolean plainHttpAllowed) {
        if (url == null) {
            return null;
        }
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            return "EDRAK_BUILDER_CALLBACK_URL is not a URL.";
        }
        var scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        if (uri.getHost() == null || !(scheme.equals("https") || scheme.equals("http"))) {
            return "EDRAK_BUILDER_CALLBACK_URL must be an absolute https URL.";
        }
        if (scheme.equals("http") && !plainHttpAllowed) {
            return "EDRAK_BUILDER_CALLBACK_URL must be https outside the local and test profiles.";
        }
        if (uri.getUserInfo() != null) {
            return "EDRAK_BUILDER_CALLBACK_URL must not carry credentials; the secret signs the request.";
        }
        if (secret == null || secret.isBlank()) {
            return "EDRAK_BUILDER_CALLBACK_SECRET is required when EDRAK_BUILDER_CALLBACK_URL is set.";
        }
        if (!secret.equals(secret.strip())) {
            return "EDRAK_BUILDER_CALLBACK_SECRET has leading or trailing whitespace; remove it (the builder must hold "
                    + "exactly the same bytes).";
        }
        if (secret.getBytes(StandardCharsets.UTF_8).length < MIN_SECRET_BYTES) {
            return "EDRAK_BUILDER_CALLBACK_SECRET must be at least " + MIN_SECRET_BYTES + " bytes.";
        }
        return null;
    }

    @Override
    public String toString() {
        return "BuilderCallbackProperties[url=" + url + ", secret=" + (secret == null ? "unset" : "set")
                + ", connectTimeout=" + connectTimeout + ", requestTimeout=" + requestTimeout + ", maxAttempts="
                + maxAttempts + ", initialBackoff=" + initialBackoff + ", maxBackoff=" + maxBackoff + ", pollEvery="
                + pollEvery + "]";
    }
}
