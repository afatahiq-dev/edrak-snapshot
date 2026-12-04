package com.isc.edrak.graph;

import java.util.UUID;

/**
 * A confirmed relationship as the graph draws it.
 *
 * @param canonicalRelationshipId the canonical row this edge projects, so an
 *                                edge can always be traced back to the claim
 *                                and the authority decision behind it
 */
public record GraphEdge(RelationshipType type, UUID canonicalRelationshipId, String publicId,
                        CanonicalObjectType sourceType, UUID sourceObjectId,
                        CanonicalObjectType targetType, UUID targetObjectId) {
}
