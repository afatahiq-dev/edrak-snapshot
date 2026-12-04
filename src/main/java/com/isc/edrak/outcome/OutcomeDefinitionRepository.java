package com.isc.edrak.outcome;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface OutcomeDefinitionRepository extends JpaRepository<OutcomeDefinition, UUID> {

    Optional<OutcomeDefinition> findByPublicId(String publicId);

    Optional<OutcomeDefinition> findByCode(String code);
}
