package com.isc.edrak.pain;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface PainRepository extends JpaRepository<Pain, UUID> {

    Optional<Pain> findByPublicId(String publicId);
}
