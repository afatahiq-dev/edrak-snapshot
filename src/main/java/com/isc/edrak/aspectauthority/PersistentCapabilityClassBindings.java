package com.isc.edrak.aspectauthority;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Capability class bindings read from canonical memory (ADR-068, V086): only CONFIRMED bindings. A class a
 * capability declared and nobody has confirmed is not returned, and a revoked binding stops counting the moment it is
 * revoked.
 *
 * <p>{@code registryId} is resolved as the registry id the capability was first filed under, and only failing that
 * as ISC's {@code CAP-} id or an alias it has been announced as since.
 */
@Service
public class PersistentCapabilityClassBindings implements CapabilityClassBindings {

    private final CapabilityClassBindingRepository bindings;
    private final CapabilityClassBindingService service;

    public PersistentCapabilityClassBindings(CapabilityClassBindingRepository bindings,
                                             CapabilityClassBindingService service) {
        this.bindings = bindings;
        this.service = service;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<String> confirmedClassOf(String registryId) {
        // The caller's own registry id first: the aspect authority asks with an agent id, and an agent whose registry
        // id happens to spell another capability's CAP- id or alias must get its own class, not that one's.
        return service.resolveRegistryIdFirst(registryId)
                .flatMap(capability -> bindings.findFirstByCapabilityIdAndState(capability.getId(),
                        CapabilityClassBinding.State.CONFIRMED))
                .map(CapabilityClassBinding::getCapabilityClass);
    }

    @Override
    @Transactional(readOnly = true)
    public List<String> confirmedMembersOf(String capabilityClass) {
        if (capabilityClass == null || capabilityClass.isBlank()) {
            return List.of();
        }
        return bindings.findByCapabilityClassAndStateOrderByRegistryIdAsc(
                        capabilityClass.trim().toUpperCase(Locale.ROOT), CapabilityClassBinding.State.CONFIRMED)
                .stream().map(CapabilityClassBinding::getRegistryId).toList();
    }
}
