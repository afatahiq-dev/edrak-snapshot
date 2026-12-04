package com.isc.edrak.graph;

/**
 * Raised when a relationship type is real but its endpoints are not built yet.
 *
 * <p>Names the milestone rather than saying "unsupported": an agent that tried
 * to assert {@code EPISODE -[:SUPPORTS]-> LEARNING} was not wrong about the
 * model, it was early.
 */
public class UnavailableRelationshipException extends RuntimeException {

    public UnavailableRelationshipException(RelationshipType type) {
        super("Relationship %s connects %s, and is assertable from %s."
                .formatted(type, describe(type), type.arrivesAt()));
    }

    private static String describe(RelationshipType type) {
        return type.allowedEndpoints().stream()
                .map(endpoints -> "%s to %s".formatted(endpoints.source(), endpoints.target()))
                .reduce((a, b) -> a + ", or " + b)
                .orElse("nothing");
    }
}
