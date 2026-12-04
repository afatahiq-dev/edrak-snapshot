package com.isc.edrak.capabilitycontext;

import com.isc.edrak.common.Classification;

/**
 * Caches a capability identity from the registry.
 *
 * <p>The registry id is what the announcer calls it, not what ISC calls it:
 * ISC's identity is the capability's own {@code CAP-…}, and this becomes one of
 * its aliases (Architecture, 25 September 2026).
 *
 * @param registryId      the announcer's identifier, e.g. gini_commerce_an.gini_create_checkout_quote
 * @param registrySource  which registry it came from
 * @param registryVersion the registry version this snapshot reflects
 * @param endpointName    the MCP endpoint that announced it, when one did
 * @param provider        the system the announcer says it belongs to, in words
 * @param capabilityClass the capability class it declares it speaks for (ADR-068), e.g. FINANCE; evidence, never
 *                        authority, until a person confirms the binding it opens. Null when not declared
 */
public record RegisterCapabilityCommand(
        String registryId,
        String name,
        String description,
        String ownerFunction,
        Classification classification,
        String registrySource,
        String registryVersion,
        String endpointName,
        String provider,
        String capabilityClass) {

    /** Announced without a declared class. */
    public RegisterCapabilityCommand(String registryId, String name, String description, String ownerFunction,
                                     Classification classification, String registrySource, String registryVersion,
                                     String endpointName, String provider) {
        this(registryId, name, description, ownerFunction, classification, registrySource, registryVersion,
                endpointName, provider, null);
    }

    /** A capability that registered itself, or was announced without saying from where. */
    public RegisterCapabilityCommand(String registryId, String name, String description, String ownerFunction,
                                     Classification classification, String registrySource, String registryVersion) {
        this(registryId, name, description, ownerFunction, classification, registrySource, registryVersion, null, null, null);
    }
}
