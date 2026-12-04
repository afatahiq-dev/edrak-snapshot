package com.isc.edrak.api.dto;

import com.isc.edrak.capabilitycontext.RegisterCapabilityCommand;
import com.isc.edrak.common.Classification;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * Caches a capability identity from the registry (specification section 15).
 *
 * <p>{@code registryId} is the registry's own identifier and is the natural
 * key: Edrak attaches its memory to that, not to an identity of its own making.
 *
 * <p>{@code capabilityClass} (optional, ADR-068) is the class the capability declares it speaks for, e.g.
 * {@code FINANCE}. It opens a PROPOSED class binding; only a person's confirmation makes it count.
 */
public record RegisterCapabilityRequest(
        @NotBlank String registryId,
        @NotBlank String name,
        String description,
        String ownerFunction,
        @NotNull Classification classification,
        String registrySource,
        String registryVersion,
        String capabilityClass) {

    public RegisterCapabilityCommand toCommand() {
        return new RegisterCapabilityCommand(registryId, name, description, ownerFunction,
                classification, registrySource, registryVersion, null, null, capabilityClass);
    }
}
