package com.isc.edrak.component;

/**
 * A COMPOSES edge's lifecycle: PROPOSED → CONFIRMED or REJECTED by a person;
 * a live edge is ARCHIVED when its component is retired. Only CONFIRMED is
 * drawn in the graph.
 */
public enum ComponentCompositionState {
    PROPOSED,
    CONFIRMED,
    REJECTED,
    ARCHIVED;

    public boolean isLive() {
        return this == PROPOSED || this == CONFIRMED;
    }
}
