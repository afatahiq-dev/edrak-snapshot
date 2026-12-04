package com.isc.edrak.objective;

import java.util.Set;

/**
 * The lifecycle of one version of an Interaction Objective (BAIP-001 §6.3):
 * {@code DRAFT -> APPROVED -> ACTIVE -> MET | ABANDONED | SUPERSEDED}.
 *
 * <p>Two transitions the spec's line does not draw are allowed because the
 * record needs them: a DRAFT may be ABANDONED (a person declines to approve it,
 * or a later version overtakes it), and an APPROVED version may end ABANDONED
 * or SUPERSEDED before any session ran under it.
 */
public enum ObjectiveState {
    DRAFT,
    APPROVED,
    ACTIVE,
    MET,
    ABANDONED,
    SUPERSEDED;

    public boolean canTransitionTo(ObjectiveState target) {
        return switch (this) {
            case DRAFT -> Set.of(APPROVED, ABANDONED).contains(target);
            case APPROVED -> Set.of(ACTIVE, ABANDONED, SUPERSEDED).contains(target);
            case ACTIVE -> Set.of(MET, ABANDONED, SUPERSEDED).contains(target);
            case MET, ABANDONED, SUPERSEDED -> false;
        };
    }

    /** The version sessions run under: approved by a person and not yet ended. */
    public boolean inForce() {
        return this == APPROVED || this == ACTIVE;
    }

    public boolean ended() {
        return this == MET || this == ABANDONED || this == SUPERSEDED;
    }
}
