package com.isc.edrak.capabilitycontext;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface CapabilityReferenceRepository extends JpaRepository<CapabilityReference, UUID> {

    Optional<CapabilityReference> findByPublicId(String publicId);

    Optional<CapabilityReference> findByRegistryId(String registryId);
}
