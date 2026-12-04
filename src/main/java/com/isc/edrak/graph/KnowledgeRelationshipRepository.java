package com.isc.edrak.graph;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface KnowledgeRelationshipRepository extends JpaRepository<KnowledgeRelationship, UUID> {

    Optional<KnowledgeRelationship> findByPublicId(String publicId);

    List<KnowledgeRelationship> findByState(RelationshipState state);

    long countByState(RelationshipState state);

    Optional<KnowledgeRelationship> findByRelationshipTypeAndSourceObjectIdAndTargetObjectId(
            RelationshipType relationshipType, UUID sourceObjectId, UUID targetObjectId);

    /** Confirmed edges touching an object, in either direction. */
    List<KnowledgeRelationship> findByStateAndSourceObjectId(RelationshipState state, UUID objectId);

    List<KnowledgeRelationship> findByStateAndTargetObjectId(RelationshipState state, UUID objectId);
}
