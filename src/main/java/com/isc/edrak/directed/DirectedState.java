package com.isc.edrak.directed;

import java.util.Set;

/**
 * The directed lifecycle of BAIP-001 §10.2 (ADR-055).
 *
 * <pre>
 * OPENING ─(objective APPROVED, EOC hash acknowledged, credential ⇄ envelope)─▶ BRIEFED
 * BRIEFED ─(OPEN voiced, the expert consents)─▶ ACTIVE
 * ACTIVE ⇄ PAUSED          (PAUSE directive, the expert asks, budget, media gap over 2 minutes)
 * ACTIVE ─(CLOSE directive or the expert stops)─▶ CLOSING ─(agent closes)─▶ AWAITING_SEAL ─(validator seals)─▶ SEALED
 * any ─(consent withdrawn or refused)─▶ WITHDRAWN
 * </pre>
 *
 * <p>{@code CLOSED} is the one state the drawing does not have: a session
 * closed with nothing the expert said on the record has nothing to seal, so it
 * ends there instead of waiting for a validator who would find an empty
 * transcript (the relationship layer's own rule, WP1).
 */
public enum DirectedState {
    OPENING,
    BRIEFED,
    ACTIVE,
    PAUSED,
    CLOSING,
    AWAITING_SEAL,
    SEALED,
    WITHDRAWN,
    CLOSED;

    private static final Set<DirectedState> ENDED = Set.of(SEALED, WITHDRAWN, CLOSED);

    /** No more turns, directives or patches. */
    public boolean ended() {
        return ENDED.contains(this);
    }

    /** Utterances are taken: the session is being spoken in. */
    public boolean speaking() {
        return this == BRIEFED || this == ACTIVE || this == CLOSING;
    }
}
