package com.isc.edrak.domain;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

/** Stable domain identity, by code or public id. */
public interface KnowledgeDomainRepository extends JpaRepository<KnowledgeDomain, UUID> {

    Optional<KnowledgeDomain> findByCode(String code);

    Optional<KnowledgeDomain> findByPublicId(String publicId);
}
