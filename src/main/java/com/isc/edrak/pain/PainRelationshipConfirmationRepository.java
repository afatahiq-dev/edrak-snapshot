package com.isc.edrak.pain;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface PainRelationshipConfirmationRepository
        extends JpaRepository<PainRelationshipConfirmation, UUID> {

    List<PainRelationshipConfirmation> findByRelationshipIdOrderByConfirmedAtAsc(UUID relationshipId);

    boolean existsByRelationshipIdAndAreaCode(UUID relationshipId, String areaCode);
}
