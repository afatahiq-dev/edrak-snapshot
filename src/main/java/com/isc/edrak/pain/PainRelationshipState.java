package com.isc.edrak.pain;

import java.util.EnumSet;
import java.util.Set;

/**
 * An edge's lifecycle (ISC Ontology v1 §2, §5):
 *
 * <pre>
 * PROPOSED -> CONFIRMED -> ARCHIVED
 *          \-> REJECTED
 *          \-> ARCHIVED   (an end archived or merged away before a decision)
 * </pre>
 *
 * <p>Not {@code LifecycleState}: an edge has no versions, so nothing
 * supersedes it. It is archived when an end is superseded or merged and the
 * edge is not re-asserted, and a merge re-points by archiving and writing a new
 * row, never by editing this one.
 */
public enum PainRelationshipState {

    PROPOSED {
        @Override
        public Set<PainRelationshipState> allowedTransitions() {
            return EnumSet.of(CONFIRMED, REJECTED, ARCHIVED);
        }
    },
    CONFIRMED {
        @Override
        public Set<PainRelationshipState> allowedTransitions() {
            return EnumSet.of(ARCHIVED);
        }
    },
    REJECTED {
        @Override
        public Set<PainRelationshipState> allowedTransitions() {
            return EnumSet.noneOf(PainRelationshipState.class);
        }
    },
    ARCHIVED {
        @Override
        public Set<PainRelationshipState> allowedTransitions() {
            return EnumSet.noneOf(PainRelationshipState.class);
        }
    };

    public abstract Set<PainRelationshipState> allowedTransitions();

    public boolean canTransitionTo(PainRelationshipState target) {
        return allowedTransitions().contains(target);
    }

    /** PROPOSED or CONFIRMED: the states {@code ux_pain_relationship_live} allows one of. */
    public boolean isLive() {
        return this == PROPOSED || this == CONFIRMED;
    }
}
