package com.isc.edrak.graph;

import org.neo4j.driver.Driver;
import org.neo4j.driver.Values;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;

/**
 * Neo4j implementation of {@link CognitiveGraph} (specification section 10).
 *
 * <p>Cypher through the driver rather than object mapping. Spring Data Neo4j's
 * OGM exists to persist a domain model, and the graph is not one: it is a
 * projection whose shape is dictated by sections 10.1 and 10.2, and mapping
 * entities onto it would create a second model of objects PostgreSQL already
 * owns (ADR-001).
 *
 * <p>Labels are interpolated into the Cypher rather than parameterised, because
 * Neo4j does not accept a label as a parameter. Every label comes from
 * {@link CanonicalObjectType} and {@link RelationshipType} — compile-time
 * constants, never caller input.
 */
public class Neo4jCognitiveGraph implements CognitiveGraph {

    private static final Logger log = LoggerFactory.getLogger(Neo4jCognitiveGraph.class);

    /**
     * Marks everything Edrak projected, so {@link #clear()} can remove exactly
     * that and nothing a co-tenant put in the same database.
     */
    private static final String EDRAK_LABEL = "EdrakProjected";

    private final Driver driver;
    private final GraphProperties properties;

    public Neo4jCognitiveGraph(Driver driver, GraphProperties properties) {
        this.driver = driver;
        this.properties = properties;
    }

    @Override
    public void ensureSchema() {
        try (var session = driver.session()) {
            for (var type : CanonicalObjectType.values()) {
                if (!type.isAvailable()) {
                    continue;
                }
                // One node per canonical object, enforced by the database
                // rather than by the projector remembering to check.
                session.run("""
                        CREATE CONSTRAINT %s IF NOT EXISTS
                        FOR (n:%s) REQUIRE n.canonicalObjectId IS UNIQUE
                        """.formatted("edrak_unique_" + type.name().toLowerCase(),
                        type.nodeLabel()));
            }
            session.run("""
                    CREATE INDEX edrak_projected_public_id IF NOT EXISTS
                    FOR (n:%s) ON (n.canonicalPublicId)
                    """.formatted(EDRAK_LABEL));
        }
    }

    @Override
    public void clear() {
        try (var session = driver.session()) {
            session.run("MATCH (n:%s) DETACH DELETE n".formatted(EDRAK_LABEL));
        }
    }

    @Override
    public boolean isAvailable() {
        try {
            driver.verifyConnectivity();
            return true;
        } catch (RuntimeException exception) {
            log.warn("Cognitive graph is not reachable: {}", exception.getMessage());
            return false;
        }
    }

    @Override
    public long countNodes() {
        try (var session = driver.session()) {
            return session.run("MATCH (n:%s) RETURN count(n) AS total".formatted(EDRAK_LABEL))
                    .single().get("total").asLong();
        }
    }

    @Override
    public long countRelationships() {
        try (var session = driver.session()) {
            return session.run(
                            "MATCH (:%s)-[r]->(:%s) RETURN count(r) AS total"
                                    .formatted(EDRAK_LABEL, EDRAK_LABEL))
                    .single().get("total").asLong();
        }
    }

    @Override
    public void mergeNode(GraphNode node) {
        var parameters = new HashMap<String, Object>();
        parameters.put("canonicalObjectId", node.canonicalObjectId().toString());
        parameters.put("canonicalPublicId", node.canonicalPublicId());
        parameters.put("canonicalVersion", node.canonicalVersion());
        parameters.put("properties", node.properties());

        try (var session = driver.session()) {
            session.run("""
                    MERGE (n:%s {canonicalObjectId: $canonicalObjectId})
                    SET n:%s,
                        n.canonicalPublicId = $canonicalPublicId,
                        n.canonicalVersion = $canonicalVersion,
                        n += $properties
                    """.formatted(node.type().nodeLabel(), EDRAK_LABEL), parameters);
        }
    }

    @Override
    public boolean mergeEdge(GraphEdge edge) {
        var parameters = new HashMap<String, Object>();
        parameters.put("sourceId", edge.sourceObjectId().toString());
        parameters.put("targetId", edge.targetObjectId().toString());
        parameters.put("relationshipId", edge.canonicalRelationshipId().toString());
        parameters.put("publicId", edge.publicId());

        try (var session = driver.session()) {
            // MATCH rather than MERGE on the endpoints: an edge to a node that
            // was never projected would create an empty node with no canonical
            // identity, which is exactly the untraceable state section 10.3
            // rules out.
            var result = session.run("""
                    MATCH (source:%s {canonicalObjectId: $sourceId})
                    MATCH (target:%s {canonicalObjectId: $targetId})
                    MERGE (source)-[r:%s {canonicalRelationshipId: $relationshipId}]->(target)
                    SET r.canonicalPublicId = $publicId
                    RETURN count(r) AS drawn
                    """.formatted(edge.sourceType().nodeLabel(), edge.targetType().nodeLabel(),
                    edge.type().name()), parameters);
            // An un-grouped aggregation still returns one row, so this is a
            // count of nothing rather than an exception: the caller must be
            // told, which is why this method is not void.
            return result.single().get("drawn").asLong() > 0;
        }
    }

    @Override
    public void deleteNode(CanonicalObjectType type, UUID canonicalObjectId) {
        try (var session = driver.session()) {
            session.run("""
                    MATCH (n:%s {canonicalObjectId: $id}) DETACH DELETE n
                    """.formatted(type.nodeLabel()),
                    Values.parameters("id", canonicalObjectId.toString()));
        }
    }

    @Override
    public void deleteEdge(UUID canonicalRelationshipId) {
        try (var session = driver.session()) {
            session.run("""
                    MATCH (:%s)-[r {canonicalRelationshipId: $id}]->(:%s) DELETE r
                    """.formatted(EDRAK_LABEL, EDRAK_LABEL),
                    Values.parameters("id", canonicalRelationshipId.toString()));
        }
    }

    @Override
    public void mergeDerivedEdge(DerivedEdge edge) {
        var parameters = new HashMap<String, Object>();
        parameters.put("sourceId", edge.sourceObjectId().toString());
        parameters.put("targetId", edge.targetObjectId().toString());
        parameters.put("derivedFrom", edge.derivedFrom().toString());
        parameters.put("derivedKey", edge.derivedKey());
        parameters.put("properties", edge.properties());

        try (var session = driver.session()) {
            // MATCH on both endpoints, as with an asserted edge: a derivation
            // must not conjure a node any more than an assertion may.
            //
            // Keyed on where it came from and why, so redrawing an unchanged
            // assembly is idempotent, two assemblies asserting the same
            // dependency stay distinguishable, and two dependencies between
            // one pair of capabilities do not collapse into one.
            var result = session.run("""
                    MATCH (source:%s {canonicalObjectId: $sourceId})
                    MATCH (target:%s {canonicalObjectId: $targetId})
                    MERGE (source)-[r:%s {derivedFrom: $derivedFrom, derivedKey: $derivedKey}]->(target)
                    SET r += $properties, r.derived = true
                    RETURN count(r) AS drawn
                    """.formatted(edge.sourceType().nodeLabel(), edge.targetType().nodeLabel(),
                    edge.type().name()), parameters);
            if (result.single().get("drawn").asLong() == 0) {
                log.warn("Derived {} edge was not drawn: an endpoint is missing from the graph.",
                        edge.type());
            }
        }
    }

    @Override
    public void deleteAssemblyEdges(UUID derivedFrom) {
        try (var session = driver.session()) {
            session.run("""
                    MATCH (:%s)-[r {derivedFrom: $id}]->(:%s) DELETE r
                    """.formatted(EDRAK_LABEL, EDRAK_LABEL),
                    Values.parameters("id", derivedFrom.toString()));
        }
    }

    @Override
    public java.util.Set<UUID> presentNodes(java.util.Collection<UUID> canonicalObjectIds) {
        if (canonicalObjectIds == null || canonicalObjectIds.isEmpty()) {
            return java.util.Set.of();
        }
        var ids = canonicalObjectIds.stream().map(UUID::toString).toList();
        try (var session = driver.session()) {
            // One round trip with the whole list rather than a query per
            // endpoint: the consistency check runs on a schedule, and a
            // per-edge query would make the monitor's cost grow with the
            // graph it is monitoring.
            var records = session.run("""
                    MATCH (n:%s) WHERE n.canonicalObjectId IN $ids
                    RETURN n.canonicalObjectId AS id
                    """.formatted(EDRAK_LABEL), Values.parameters("ids", ids)).list();
            var present = new java.util.HashSet<UUID>(records.size());
            for (var record : records) {
                present.add(UUID.fromString(record.get("id").asString()));
            }
            return present;
        }
    }

    @Override
    public List<GraphNeighbour> neighbours(UUID canonicalObjectId,
                                           Collection<RelationshipType> types, int limit) {
        var typeFilter = types == null || types.isEmpty()
                ? ""
                : ":" + types.stream().map(Enum::name).reduce((a, b) -> a + "|" + b).orElse("");

        // Which neighbours survive the limit is decided here, not by the order
        // Neo4j happens to walk a node's edges in. That order is unspecified:
        // it changed with nothing more than the amount of data in the store,
        // and an experience with more runs than the limit lost its
        // capabilities, personas and outcomes behind its episodes. So: the
        // same neighbour by the same relationship counts once (duplicates no
        // longer spend the limit); what the experience is made of comes
        // before what was observed of it (episodes last); and within each,
        // a fixed order, the newest episodes first.
        try (var session = driver.session()) {
            var records = session.run("""
                    MATCH (seed:%s {canonicalObjectId: $id})-[r%s]-(other:%s)
                    WITH DISTINCT labels(other) AS labels,
                           other.canonicalObjectId AS id,
                           other.canonicalPublicId AS publicId,
                           type(r) AS via,
                           CASE WHEN startNode(r) = seed THEN 'OUTGOING' ELSE 'INCOMING' END
                               AS direction
                    RETURN labels, id, publicId, via, direction
                    ORDER BY CASE via WHEN 'HAS_EPISODE' THEN 1 ELSE 0 END, via, publicId DESC, id
                    LIMIT $limit
                    """.formatted(EDRAK_LABEL, typeFilter, EDRAK_LABEL),
                    Values.parameters("id", canonicalObjectId.toString(), "limit", limit))
                    .list();

            var neighbours = new ArrayList<GraphNeighbour>(records.size());
            for (var record : records) {
                var labels = record.get("labels").asList(value -> value.asString());
                var type = typeOf(labels);
                if (type == null) {
                    continue;
                }
                neighbours.add(new GraphNeighbour(
                        type,
                        UUID.fromString(record.get("id").asString()),
                        record.get("publicId").isNull() ? null : record.get("publicId").asString(),
                        RelationshipType.valueOf(record.get("via").asString()),
                        record.get("direction").asString()));
            }
            return neighbours;
        }
    }

    private CanonicalObjectType typeOf(List<String> labels) {
        for (var type : CanonicalObjectType.values()) {
            if (labels.contains(type.nodeLabel())) {
                return type;
            }
        }
        return null;
    }
}
