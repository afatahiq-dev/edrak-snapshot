package com.isc.edrak.graph;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * The cognitive graph when it is switched off.
 *
 * <p>Same reasoning as the disabled semantic index: an environment without a
 * graph is a normal state, the graph is an accelerator rather than truth
 * (ADR-001), and giving the port a real no-op keeps the projector, the rebuild
 * command and recall identical in both cases.
 */
public class DisabledCognitiveGraph implements CognitiveGraph {

    private static final Logger log = LoggerFactory.getLogger(DisabledCognitiveGraph.class);

    public DisabledCognitiveGraph() {
        log.info("Cognitive graph is disabled; relationship expansion is inactive.");
    }

    @Override
    public void ensureSchema() {
    }

    @Override
    public void clear() {
    }

    @Override
    public boolean isAvailable() {
        return false;
    }

    @Override
    public long countNodes() {
        return 0L;
    }

    @Override
    public long countRelationships() {
        return 0L;
    }

    @Override
    public void mergeNode(GraphNode node) {
    }

    @Override
    public boolean mergeEdge(GraphEdge edge) {
        // No graph, so no edge. Callers test isAvailable() before treating
        // this as a disagreement with canonical state.
        return false;
    }

    @Override
    public void deleteNode(CanonicalObjectType type, UUID canonicalObjectId) {
    }

    @Override
    public void deleteEdge(UUID canonicalRelationshipId) {
    }

    @Override
    public void mergeDerivedEdge(DerivedEdge edge) {
    }

    @Override
    public void deleteAssemblyEdges(UUID derivedFrom) {
    }

    @Override
    public java.util.Set<UUID> presentNodes(java.util.Collection<UUID> canonicalObjectIds) {
        return java.util.Set.of();
    }

    @Override
    public List<GraphNeighbour> neighbours(UUID canonicalObjectId,
                                           Collection<RelationshipType> types, int limit) {
        return List.of();
    }
}
