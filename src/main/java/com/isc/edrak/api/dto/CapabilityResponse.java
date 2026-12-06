package com.isc.edrak.api.dto;

import com.isc.edrak.capabilitycontext.CapabilityReference;
import com.isc.edrak.common.Classification;

import java.time.Instant;
import java.util.UUID;

/**
 * A capability in ISC's register. {@code kind} and {@code state} (ADR-086): ISC (PROPOSED, CONFIRMED, RETIRED) or a
 * builder block (ANNOUNCED, CONFIRMED, RETIRED); only a person confirms or retires one.
 */
public record CapabilityResponse(
        UUID id,
        String publicId,
        String registryId,
        String name,
        String description,
        String ownerFunction,
        Classification classification,
        String registrySource,
        String registryVersion,
        String declaredClass,
        Instant updatedAt,
        String kind,
        String state,
        String provides,
        String proposedBy,
        String confirmedBy,
        Instant confirmedAt,
        String retiredBy,
        Instant retiredAt,
        String stateReason,
        // C-05: what a re-announcement would change, field -> {from, to}, held for a person; empty when none.
        java.util.Map<String, java.util.Map<String, String>> heldChange,
        String heldBy,
        Instant heldAt) {

    public static CapabilityResponse from(CapabilityReference capability) {
        return new CapabilityResponse(
                capability.getId(),
                capability.getPublicId(),
                capability.getRegistryId(),
                capability.getName(),
                capability.getDescription(),
                capability.getOwnerFunction(),
                capability.getClassification(),
                capability.getRegistrySource(),
                capability.getRegistryVersion(),
                capability.getDeclaredClass(),
                capability.getUpdatedAt(),
                capability.getKind().name(),
                capability.getState().name(),
                capability.getProvides(),
                capability.getCreatedBy(),
                capability.getConfirmedBy(),
                capability.getConfirmedAt(),
                capability.getRetiredBy(),
                capability.getRetiredAt(),
                capability.getStateReason(),
                capability.heldChange(),
                capability.getHeldBy(),
                capability.getHeldAt());
    }
}
