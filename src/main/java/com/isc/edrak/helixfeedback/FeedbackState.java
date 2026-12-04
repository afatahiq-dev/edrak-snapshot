package com.isc.edrak.helixfeedback;

/**
 * Where an item of feedback stands. QUEUED waits to be sent; HELD was stopped by a person and waits for them;
 * SENT left for Helix; DISCARDED a person decided it never will.
 */
public enum FeedbackState {
    QUEUED, HELD, SENT, DISCARDED
}
