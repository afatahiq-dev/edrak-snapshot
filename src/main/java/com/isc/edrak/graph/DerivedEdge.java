package com.isc.edrak.graph;

import java.util.Map;
import java.util.UUID;

/**
 * An edge derived from a canonical object rather than asserted as one.
 *
 * <p>A confirmed assembly says an experience is assembled from capabilities and
 * that some capabilities require others (section 14). Those are real
 * relationships of section 10.2, but nobody asserted them individually — they
 * follow from the document an authority confirmed. Mirroring them into
 * {@code knowledge_relationship} rows would give one fact two canonical homes
 * that could drift apart.
 *
 * <p>{@code derivedFrom} is the id of the object they came from, so the whole
 * derivation can be removed and redrawn when that object changes, and so a
 * reader can ask an edge where it came from.
 *
 * <p>{@code derivedKey} distinguishes edges that connect the same two objects
 * for different reasons. Two steps can depend on each other through more than
 * one outcome, and two steps of one assembly can use the same capability;
 * without the key, those would merge into a single edge and the graph would
 * quietly under-count what the document says.
 *
 * @param properties what the derivation knew that the edge alone would not —
 *                   which step, which outcome, which assembly version
 */
public record DerivedEdge(
        RelationshipType type,
        UUID derivedFrom,
        String derivedKey,
        CanonicalObjectType sourceType,
        UUID sourceObjectId,
        CanonicalObjectType targetType,
        UUID targetObjectId,
        Map<String, Object> properties) {
}
