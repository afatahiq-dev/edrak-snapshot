package com.isc.edrak.capabilitycontext;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CapabilityAliasRepository extends JpaRepository<CapabilityAlias, UUID> {

    Optional<CapabilityAlias> findByAlias(String alias);

    List<CapabilityAlias> findByCapabilityId(UUID capabilityId);
}
