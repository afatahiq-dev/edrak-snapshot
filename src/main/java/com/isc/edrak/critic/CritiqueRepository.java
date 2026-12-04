package com.isc.edrak.critic;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CritiqueRepository extends JpaRepository<Critique, UUID> {

    @EntityGraph(attributePaths = "findings")
    Optional<Critique> findByPublicId(String publicId);

    /** Newest first: the most recent critique is the one that still applies. */
    @EntityGraph(attributePaths = "findings")
    List<Critique> findByExperienceIdOrderByCreatedAtDesc(UUID experienceId);
}
