package com.isc.edrak.pattern;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface ExperiencePatternRepository extends JpaRepository<ExperiencePattern, UUID> {

    Optional<ExperiencePattern> findByPublicId(String publicId);

    Optional<ExperiencePattern> findByCode(String code);
}
