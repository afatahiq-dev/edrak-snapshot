package com.isc.edrak.source;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface SourceArtifactRepository extends JpaRepository<SourceArtifact, UUID> {

    Optional<SourceArtifact> findByPublicId(String publicId);

    Optional<SourceArtifact> findBySha256(String sha256);

    Optional<SourceArtifact> findBySessionId(String sessionId);
}
