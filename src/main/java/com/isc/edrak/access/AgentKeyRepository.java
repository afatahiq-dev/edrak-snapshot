package com.isc.edrak.access;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AgentKeyRepository extends JpaRepository<AgentKey, UUID> {

    Optional<AgentKey> findByPublicId(String publicId);

    Optional<AgentKey> findByJti(UUID jti);

    List<AgentKey> findAllByOrderByIssuedAtDesc();
}
