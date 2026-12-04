package com.isc.edrak.learning;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface LearningRepository extends JpaRepository<Learning, UUID> {

    Optional<Learning> findByPublicId(String publicId);
}
