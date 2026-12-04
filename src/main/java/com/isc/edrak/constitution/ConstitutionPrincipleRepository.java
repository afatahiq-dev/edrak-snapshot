package com.isc.edrak.constitution;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface ConstitutionPrincipleRepository
        extends JpaRepository<ConstitutionPrinciple, UUID> {

    Optional<ConstitutionPrinciple> findByPublicId(String publicId);

    Optional<ConstitutionPrinciple> findByCode(String code);
}
