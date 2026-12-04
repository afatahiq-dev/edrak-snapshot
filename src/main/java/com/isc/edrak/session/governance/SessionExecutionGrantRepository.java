package com.isc.edrak.session.governance;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SessionExecutionGrantRepository extends JpaRepository<SessionExecutionGrant, UUID> {
    Optional<SessionExecutionGrant> findByPublicId(String publicId);
    List<SessionExecutionGrant> findBySessionIdOrderByIssuedAtDesc(UUID sessionId);
}
