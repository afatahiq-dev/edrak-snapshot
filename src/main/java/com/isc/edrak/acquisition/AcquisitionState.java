package com.isc.edrak.acquisition;

/**
 * The life of a request EdrakQi made of the enterprise (ruling B §5).
 *
 * <p>The shape carries the governance: an answer moves a request to
 * {@link #PROPOSED} and no further. Only a person with authority, confirming
 * that proposal, reaches {@link #CLOSED}. A request that could be closed by its
 * own answer would be a formality rather than a commission.
 */
public enum AcquisitionState {
    /** Asked, unanswered. */
    OPEN,
    /** Answered by a proposal that cites it; the proposal awaits its authority. */
    PROPOSED,
    /** The authority confirmed the proposal that answered it. The only closure by success. */
    CLOSED,
    /** The gap closed another way — the object was confirmed by someone else, or the cycle changed. */
    WITHDRAWN,
    /** Past its due date, unanswered. Surfaced in salience rather than deleted. */
    EXPIRED;

    /**
     * C-06: where a request may go from here, the one table for it. Answered (PROPOSED) or not, a live request
     * closes, is withdrawn, or (unanswered) expires; a closed one stays closed.
     */
    public java.util.Set<AcquisitionState> allowedTransitions() {
        return switch (this) {
            case OPEN -> java.util.EnumSet.of(PROPOSED, CLOSED, WITHDRAWN, EXPIRED);
            case PROPOSED -> java.util.EnumSet.of(CLOSED, WITHDRAWN);
            case CLOSED, WITHDRAWN, EXPIRED -> java.util.EnumSet.noneOf(AcquisitionState.class);
        };
    }

    public boolean canTransitionTo(AcquisitionState target) {
        return allowedTransitions().contains(target);
    }

    public boolean isLive() {
        return this == OPEN || this == PROPOSED;
    }
}
