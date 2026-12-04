package com.isc.edrak.semantic;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Stops the semantic index being asked again once it has stopped answering.
 *
 * <p>Measured against a frozen Qdrant, every recall took the full index timeout —
 * 10.04s, 10.04s, 10.03s on three consecutive calls, against 23ms healthy. The
 * timeout bounds the damage of one call; nothing bounded how many calls paid it.
 * That is what this closes: after a few failures the semantic leg is skipped
 * outright, so recall degrades to lexical <em>immediately</em> rather than after
 * a timeout, and one frozen dependency stops costing every agent turn.
 *
 * <p>Three states, and the third is the one that matters. <strong>Closed</strong>
 * passes calls through. <strong>Open</strong> refuses without calling.
 * <strong>Half-open</strong> lets exactly one call through after the cooldown: if
 * it succeeds the breaker closes, if it fails the cooldown restarts. Without a
 * half-open state a breaker either never recovers or stampedes the recovering
 * store with everything it has.
 *
 * <p>Written here rather than taken from a library. The behaviour needed is one
 * state machine over one call path, the codebase carries no resilience framework,
 * and the library that would supply it targets a Spring Boot generation this
 * service has moved past. The trade is deliberate and it is small: what follows
 * is the whole of it.
 */
public class SemanticCircuitBreaker {

    private static final Logger log = LoggerFactory.getLogger(SemanticCircuitBreaker.class);

    /** Not exposed as state; derived from the counters and the clock. */
    private enum State { CLOSED, OPEN, HALF_OPEN }

    private final int failureThreshold;
    private final Duration openDuration;
    private final Clock clock;

    private final AtomicInteger consecutiveFailures = new AtomicInteger();
    private final AtomicReference<Instant> openedAt = new AtomicReference<>();
    /** Guards the single probe a half-open breaker allows. */
    private final AtomicReference<Instant> probeInFlightSince = new AtomicReference<>();

    public SemanticCircuitBreaker(int failureThreshold, Duration openDuration, Clock clock) {
        this.failureThreshold = Math.max(failureThreshold, 1);
        this.openDuration = openDuration;
        this.clock = clock;
    }

    /**
     * Whether the semantic leg should be attempted at all.
     *
     * <p>Has a side effect by design: taking the single half-open probe. A
     * caller that asks is a caller that is about to try, and two callers must
     * not both be told yes while the store is still suspect.
     */
    public boolean allowRequest() {
        var state = currentState();
        if (state == State.CLOSED) {
            return true;
        }
        if (state == State.OPEN) {
            return false;
        }
        // Half-open: exactly one probe, claimed atomically.
        return probeInFlightSince.compareAndSet(null, clock.instant());
    }

    /** The index answered. Whatever was wrong is over. */
    public void recordSuccess() {
        probeInFlightSince.set(null);
        if (openedAt.getAndSet(null) != null) {
            log.info("Semantic index answered again; closing the circuit and resuming "
                    + "semantic recall.");
        }
        consecutiveFailures.set(0);
    }

    /**
     * The index failed or timed out.
     *
     * <p>Consecutive failures rather than a rate, because the failure this
     * exists for is total: a store that is down or frozen fails every call, and
     * a rate window would let a slow trickle through for longer than the
     * latency budget allows.
     */
    public void recordFailure() {
        probeInFlightSince.set(null);
        var failures = consecutiveFailures.incrementAndGet();
        if (failures >= failureThreshold && openedAt.get() == null) {
            openedAt.set(clock.instant());
            log.warn("Semantic index failed {} times in a row; opening the circuit for {}. "
                            + "Recall degrades to lexical search immediately rather than waiting "
                            + "for a timeout on every call.",
                    failures, openDuration);
        } else if (failures >= failureThreshold) {
            // A failed probe restarts the cooldown rather than extending it
            // indefinitely, so a store that recovers is found within one period.
            openedAt.set(clock.instant());
        }
    }

    /** For the degradation warning and for tests. */
    public boolean isOpen() {
        return currentState() != State.CLOSED;
    }

    private State currentState() {
        var opened = openedAt.get();
        if (opened == null) {
            return State.CLOSED;
        }
        return Duration.between(opened, clock.instant()).compareTo(openDuration) >= 0
                ? State.HALF_OPEN
                : State.OPEN;
    }
}
