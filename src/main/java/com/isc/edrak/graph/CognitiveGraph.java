package com.isc.edrak.graph;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * The cognitive graph (specification section 10).
 *
 * <p>A derived store, like the semantic index (ADR-001, ADR-003). Neo4j answers
 * the relationship and path questions vector similarity cannot — "what governs
 * this capability?", "what else is connected to this rule?" — and holds nothing
 * that PostgreSQL could not rebuild.
 */
public interface CognitiveGraph {

    /** Creates constraints and indexes if absent. Idempotent. */
    void ensureSchema();

    /** Removes everything Edrak projected. Used by rebuild and by tests. */
    void clear();

    boolean isAvailable();

    long countNodes();

    long countRelationships();

    void mergeNode(GraphNode node);

    /**
     * Draws an asserted edge.
     *
     * <p>Returns whether the edge now exists. An edge is drawn only between two
     * nodes that are already projected (section 10.3 forbids inventing an
     * endpoint), and an endpoint is legitimately absent whenever its canonical
     * row has no projectable version yet — a relationship may be confirmed
     * against a knowledge entry that is still only proposed. So "not drawn" is
     * a state to be carried, not an error to be thrown, and never a success to
     * be reported: on 2 October 2026 this returned void, logged a warning and
     * let the caller mark the event published, which lost the edge for good.
     *
     * @return true when the edge exists in the graph after this call
     */
    boolean mergeEdge(GraphEdge edge);

    void deleteNode(CanonicalObjectType type, UUID canonicalObjectId);

    void deleteEdge(UUID canonicalRelationshipId);

    /**
     * Draws an edge that follows from a canonical object rather than from an
     * asserted relationship (see {@link DerivedEdge}).
     */
    void mergeDerivedEdge(DerivedEdge edge);

    /**
     * Removes every edge derived from one object, so a redraw replaces the
     * derivation wholesale. Patching it incrementally would leave edges from a
     * step the document no longer has.
     */
    void deleteAssemblyEdges(UUID derivedFrom);

    /**
     * Which of these canonical objects are present as projected nodes.
     *
     * <p>Used by the consistency check to tell an edge that is <em>missing</em>
     * from one that could never have been drawn. A confirmed relationship whose
     * endpoint is not projected — a persona nobody serves, an object with no
     * confirmed version — is a dangling relationship, not projection drift, and
     * reporting it as drift would show an operator a number that no rebuild can
     * ever clear.
     */
    java.util.Set<UUID> presentNodes(java.util.Collection<UUID> canonicalObjectIds);

    /**
     * Neighbours of an object, one hop out, in either direction.
     *
     * @param types restrict to these relationship types, or empty for all
     */
    List<GraphNeighbour> neighbours(UUID canonicalObjectId, Collection<RelationshipType> types,
                                    int limit);

    /**
     * @param direction OUTGOING when the seed is the source of the edge
     */
    record GraphNeighbour(CanonicalObjectType type, UUID canonicalObjectId,
                          String canonicalPublicId, RelationshipType via, String direction) {
    }
}
