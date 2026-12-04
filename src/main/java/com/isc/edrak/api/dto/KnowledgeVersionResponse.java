package com.isc.edrak.api.dto;

import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.knowledge.KnowledgeType;
import com.isc.edrak.knowledge.KnowledgeVersion;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Section 16.2: every knowledge-bearing response carries the canonical ID and
 * version, its lifecycle state, effective dates, authority and its grounding.
 * Nothing here is optional decoration - an agent that cannot see the version it
 * reasoned over cannot be audited later.
 */
public record KnowledgeVersionResponse(
        UUID canonicalObjectId,
        String canonicalPublicId,
        KnowledgeType type,
        long version,
        String title,
        String content,
        Map<String, Object> structuredContent,
        List<String> domainCodes,
        List<String> conceptCodes,
        LifecycleState state,
        int authorityLevel,
        String ownerFunction,
        Classification classification,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        BigDecimal confidence,
        String origin,
        String originRef,
        Long supersedesVersion,
        String contentHash,
        boolean contentIntact,
        String createdBy,
        Instant createdAt,
        String validatedBy,
        Instant validatedAt,
        List<UUID> sourceFragmentIds,
        // ADR-081: who withdrew this version and on what words; null unless it is WITHDRAWN.
        com.isc.edrak.withdrawal.Withdrawal withdrawal) {

    public static KnowledgeVersionResponse from(KnowledgeVersion version) {
        return new KnowledgeVersionResponse(
                version.getId(),
                version.getEntry().getPublicId(),
                version.getEntry().getType(),
                version.getVersion(),
                version.getTitle(),
                version.getContent(),
                version.getStructuredContent(),
                version.getDomainCodes(),
                version.getConceptCodes(),
                version.getState(),
                version.getAuthorityLevel(),
                version.getOwnerFunction(),
                version.getClassification(),
                version.getEffectiveFrom(),
                version.getEffectiveTo(),
                version.getConfidence(),
                version.getOrigin() == null ? null : version.getOrigin().name(),
                version.getOriginRef(),
                version.getSupersedesVersion(),
                version.getContentHash(),
                version.hasIntactContent(),
                version.getCreatedBy(),
                version.getCreatedAt(),
                version.getValidatedBy(),
                version.getValidatedAt(),
                version.getSourceRefs().stream()
                        .map(fragment -> fragment.getId())
                        .sorted()
                        .toList(),
                version.getWithdrawal());
    }
}
