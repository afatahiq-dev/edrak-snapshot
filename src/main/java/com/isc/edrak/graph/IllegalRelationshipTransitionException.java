package com.isc.edrak.graph;

/** Raised when a relationship decision is not permitted from its current state. */
public class IllegalRelationshipTransitionException extends RuntimeException {

    public IllegalRelationshipTransitionException(String publicId, RelationshipState from,
                                                  RelationshipState to) {
        super("Relationship %s cannot move from %s to %s.".formatted(publicId, from, to));
    }
}
