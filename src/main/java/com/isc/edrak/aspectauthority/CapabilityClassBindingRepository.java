package com.isc.edrak.aspectauthority;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CapabilityClassBindingRepository extends JpaRepository<CapabilityClassBinding, UUID> {

    Optional<CapabilityClassBinding> findFirstByCapabilityIdAndStateIn(UUID capabilityId,
                                                                      java.util.Collection<CapabilityClassBinding.State> states);

    /** The live (proposed or confirmed) binding of a capability; V086 allows at most one. */
    default Optional<CapabilityClassBinding> findLive(UUID capabilityId) {
        return findFirstByCapabilityIdAndStateIn(capabilityId,
                List.of(CapabilityClassBinding.State.PROPOSED, CapabilityClassBinding.State.CONFIRMED));
    }

    List<CapabilityClassBinding> findByCapabilityIdOrderByProposedAtDesc(UUID capabilityId);

    Optional<CapabilityClassBinding> findFirstByCapabilityIdAndState(UUID capabilityId,
                                                                    CapabilityClassBinding.State state);

    List<CapabilityClassBinding> findByCapabilityClassAndStateOrderByRegistryIdAsc(
            String capabilityClass, CapabilityClassBinding.State state);
}
