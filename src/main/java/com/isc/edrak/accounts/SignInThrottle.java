package com.isc.edrak.accounts;

/**
 * How many sign-in attempts a remote address may make (ADR-051: 20 a minute
 * per address, on top of the per-account lock). The sign-in endpoints answer
 * {@code 429} with {@code Retry-After} when this says no.
 */
public interface SignInThrottle {

    /** Spends one attempt for this address; false when it has none left in the current window. */
    boolean tryAcquire(String remoteAddress);
}
