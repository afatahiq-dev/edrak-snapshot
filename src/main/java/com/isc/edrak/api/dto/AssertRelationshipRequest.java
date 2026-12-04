package com.isc.edrak.api.dto;

import com.isc.edrak.graph.RelationshipType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.util.List;

/**
 * Asserts a typed relationship between two canonical objects.
 *
 * <p>{@code domainCodes} is required for the same reason it is on a knowledge
 * proposal: domain decides which function can confirm the claim, and a
 * relationship nobody owns could never be confirmed by anyone.
 */
public record AssertRelationshipRequest(
        @NotNull RelationshipType relationshipType,
        @NotBlank String sourcePublicId,
        @NotBlank String targetPublicId,
        @NotEmpty List<String> domainCodes,
        BigDecimal confidence,
        String rationale,
        List<String> sourceFragmentIds,
        List<String> sourceQuotes) {
}
