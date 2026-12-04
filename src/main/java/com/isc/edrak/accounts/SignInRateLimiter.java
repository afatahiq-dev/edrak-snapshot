package com.isc.edrak.accounts;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Caps sign-in attempts per remote address (ADR-051 API: 20 per minute),
 * shared by the password and Google endpoints so that one cannot be used to
 * extend the other's budget.
 *
 * <p>The per-account lock stops guessing one person's password; this stops
 * one address walking through many usernames, which the lock alone would
 * allow. A fixed one-minute window does that with one counter per address.
 * Memory is bounded: expired windows are dropped whenever a new window opens,
 * and past {@link #MAX_TRACKED} addresses the least recently seen is evicted,
 * so a flood of rotating addresses costs a bounded map rather than the heap.
 * An evicted address simply starts a fresh window — the lock still stands
 * behind it.
 *
 * <p>In memory, per instance: a restart forgets the counts, and several
 * instances each allow the limit. Both are acceptable for a mitigation on
 * the sign-in door of a development or pilot instance.
 */
@Component
@ConditionalOnProperty(prefix = "edrak.console.accounts", name = "enabled", havingValue = "true")
public class SignInRateLimiter implements SignInThrottle {

    public static final int LIMIT = 20;
    static final Duration WINDOW = Duration.ofMinutes(1);
    static final int MAX_TRACKED = 10_000;

    private final Clock clock;
    private final int limit;
    private final int maxTracked;
    private final Map<String, Window> windows;

    @org.springframework.beans.factory.annotation.Autowired
    public SignInRateLimiter(Clock clock) {
        this(clock, LIMIT, MAX_TRACKED);
    }

    SignInRateLimiter(Clock clock, int limit, int maxTracked) {
        this.clock = clock;
        this.limit = limit;
        this.maxTracked = maxTracked;
        // access-ordered, so eviction drops the address least recently seen
        this.windows = new LinkedHashMap<>(256, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Window> eldest) {
                return size() > SignInRateLimiter.this.maxTracked;
            }
        };
    }

    /** Takes one attempt for this address; false once it has used its {@value #LIMIT} for the current minute. */
    @Override
    public synchronized boolean tryAcquire(String remoteAddress) {
        var now = clock.instant();
        var key = key(remoteAddress);
        var window = windows.get(key);
        if (window == null || expired(window, now)) {
            evictExpired(now);
            windows.put(key, new Window(now));
            return true;
        }
        if (window.count >= limit) {
            return false;
        }
        window.count++;
        return true;
    }

    /** Whole seconds until this address may try again, for {@code Retry-After}; at least 1. */
    public synchronized long retryAfterSeconds(String remoteAddress) {
        var window = windows.get(key(remoteAddress));
        if (window == null) {
            return 1;
        }
        var remaining = Duration.between(clock.instant(), window.start.plus(WINDOW));
        long seconds = remaining.toSeconds() + (remaining.toNanosPart() > 0 ? 1 : 0);
        return Math.max(1, seconds);
    }

    synchronized int tracked() {
        return windows.size();
    }

    private static String key(String remoteAddress) {
        return remoteAddress == null ? "" : remoteAddress;
    }

    private static boolean expired(Window window, Instant now) {
        return !now.isBefore(window.start.plus(WINDOW));
    }

    private void evictExpired(Instant now) {
        windows.values().removeIf(window -> expired(window, now));
    }

    private static final class Window {
        final Instant start;
        int count = 1;

        Window(Instant start) {
            this.start = start;
        }
    }
}
