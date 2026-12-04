package com.isc.edrak.provenance;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ObjectSourceRefRepository extends JpaRepository<ObjectSourceRef, UUID> {

    @EntityGraph(attributePaths = {"fragment", "fragment.artifact"})
    List<ObjectSourceRef> findByObjectTypeAndObjectIdOrderByCreatedAtAsc(String objectType, UUID objectId);

    /** Quote citations not yet bound to a statement, by the agent that made them. */
    List<ObjectSourceRef> findByCreatedByAndFragmentIsNullOrderByCreatedAtAsc(String createdBy);
}
