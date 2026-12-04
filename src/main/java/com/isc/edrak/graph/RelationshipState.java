package com.isc.edrak.graph;

import java.util.EnumSet;
import java.util.Set;

/**
 * Lifecycle of an asserted relationship.
 *
 * <pre>
 * PROPOSED -> CONFIRMED -> ARCHIVED
 *          \-> REJECTED
 * </pre>
 *
 * <p>A relationship is a claim about the enterprise — "this policy governs that
 * capability" — and is governed exactly like the knowledge that states it
 * (ADR-004). Only CONFIRMED relationships are drawn in the graph, so a
 * traversal never crosses an edge nobody agreed to.
 *
 * <p>There is no SUPERSEDED: a relationship is not versioned content. Replacing
 * one means archiving it and asserting another.
 */
public enum RelationshipState {

    PROPOSED {
        @Override
        public Set<RelationshipState> allowedTransitions() {
            return EnumSet.of(CONFIRMED, REJECTED);
        }
    },
    CONFIRMED {
        @Override
        public Set<RelationshipState> allowedTransitions() {
            return EnumSet.of(ARCHIVED);
        }
    },
    REJECTED {
        @Override
        public Set<RelationshipState> allowedTransitions() {
            return EnumSet.noneOf(RelationshipState.class);
        }
    },
    ARCHIVED {
        @Override
        public Set<RelationshipState> allowedTransitions() {
            return EnumSet.noneOf(RelationshipState.class);
        }
    };

    public abstract Set<RelationshipState> allowedTransitions();

    public boolean canTransitionTo(RelationshipState target) {
        return allowedTransitions().contains(target);
    }

    public boolean isTerminal() {
        return allowedTransitions().isEmpty();
    }

    /** Only confirmed relationships are drawn in the graph. */
    public boolean isProjected() {
        return this == CONFIRMED;
    }
}
