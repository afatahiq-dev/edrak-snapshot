package com.isc.edrak.governance;

/** Raised when a lifecycle move is not permitted by section 6.2. */
public class IllegalLifecycleTransitionException extends RuntimeException {

    public IllegalLifecycleTransitionException(String publicId, long version,
                                               LifecycleState from, LifecycleState to) {
        super("Knowledge %s version %d cannot move from %s to %s."
                .formatted(publicId, version, from, to));
    }
}
