package com.isc.edrak.graph;

import java.util.Map;
import java.util.UUID;

/**
 * A node as the graph holds it.
 *
 * <p>Section 10.3: "Every graph node must retain canonicalObjectId and
 * canonicalVersion." Those two properties are what make the graph a projection
 * rather than a second source of truth — any node can be resolved back to the
 * row it came from, and a node whose version trails the canonical one is
 * detectably stale rather than quietly wrong.
 *
 * @param canonicalVersion the version projected; zero for objects that are not
 *                         versioned, such as a capability reference
 */
public record GraphNode(CanonicalObjectType type, UUID canonicalObjectId, String canonicalPublicId,
                        long canonicalVersion, Map<String, Object> properties) {
}
