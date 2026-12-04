package com.isc.edrak.graph;

/** Raised when a relationship does not exist. */
public class RelationshipNotFoundException extends RuntimeException {

    public RelationshipNotFoundException(String reference) {
        super("Relationship not found: " + reference);
    }
}
