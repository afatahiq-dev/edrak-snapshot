package com.isc.edrak.session;

import java.util.Set;

/**
 * The session state machine of ARP-001 §5.1.
 *
 * <p>DISCONNECTED and RESUMED are moments, not resting states: a session is
 * created already past HANDSHAKE, and a resume lands in ACTIVE. The three
 * pending states are sub-states of ACTIVE that WP2 and WP4 enter and leave;
 * WP1 defines them so the machine is complete from the first migration.
 */
public enum SessionState {
    HANDSHAKE,
    IDENTITY_VERIFIED,
    CONTEXT_BOOTSTRAP,
    ACTIVE,
    INTERVENTION_PENDING,
    GOVERNANCE_PENDING,
    CAPABILITY_NEGOTIATION,
    SUSPENDED,
    /** Closed by the agent; the transcript awaits a human validator's seal (ADR-036). */
    CLOSING,
    CLOSED;

    private static final Set<SessionState> LIVE = Set.of(ACTIVE, INTERVENTION_PENDING, GOVERNANCE_PENDING, CAPABILITY_NEGOTIATION);

    /** ACTIVE or one of its pending sub-states: turns may be synced, events emitted. */
    public boolean isLive() {
        return LIVE.contains(this);
    }

    public boolean isOpen() {
        return this != CLOSING && this != CLOSED;
    }

    public boolean canMoveTo(SessionState next) {
        return switch (this) {
            case HANDSHAKE -> next == IDENTITY_VERIFIED || next == CLOSED;
            case IDENTITY_VERIFIED -> next == CONTEXT_BOOTSTRAP || next == CLOSED;
            case CONTEXT_BOOTSTRAP -> next == ACTIVE || next == CLOSED;
            case ACTIVE -> next.isLive() || next == SUSPENDED || next == CLOSING || next == CLOSED;
            case INTERVENTION_PENDING, GOVERNANCE_PENDING, CAPABILITY_NEGOTIATION ->
                    next == ACTIVE || next == SUSPENDED || next == CLOSING || next == CLOSED;
            case SUSPENDED -> next == ACTIVE || next == CLOSING || next == CLOSED;
            case CLOSING -> next == CLOSED;
            case CLOSED -> false;
        };
    }
}
