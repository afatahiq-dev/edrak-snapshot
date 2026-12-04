package com.isc.edrak.aspectauthority;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface AspectAuthorityMapIdentityRepository extends JpaRepository<AspectAuthorityMapIdentity, UUID> {

    Optional<AspectAuthorityMapIdentity> findByPublicId(String publicId);

    Optional<AspectAuthorityMapIdentity> findFirstByOrderByCreatedAtAsc();
}
