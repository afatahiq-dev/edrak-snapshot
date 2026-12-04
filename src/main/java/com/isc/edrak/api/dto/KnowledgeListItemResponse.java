package com.isc.edrak.api.dto;

import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.knowledge.KnowledgeQueryService;
import com.isc.edrak.knowledge.KnowledgeType;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One row of {@code GET /api/v1/knowledge}: every field of
 * {@link KnowledgeVersionResponse}, in the same order and under the same
 * names, plus who proposed the version.
 *
 * <p>{@code createdBy} only ever held a subject, which does not say whether a
 * person or an agent wrote it. The three fields at the end say so:
 * {@code createdByActorType} is HUMAN, AGENT or SYSTEM (null when the record
 * no longer says), {@code createdByAgent} is true for an agent, and
 * {@code createdByAgentId} names it. Fields are only ever added here, never
 * renamed or removed: the list's existing callers read the rest unchanged.
 */
public record KnowledgeListItemResponse(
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
        Long supersedesVersion,
        String contentHash,
        boolean contentIntact,
        String createdBy,
        Instant createdAt,
        String validatedBy,
        Instant validatedAt,
        List<UUID> sourceFragmentIds,
        String createdByActorType,
        boolean createdByAgent,
        String createdByAgentId,
        String origin,
        String originRef) {

    public static KnowledgeListItemResponse from(KnowledgeQueryService.BrowsedVersion row) {
        var v = KnowledgeVersionResponse.from(row.version());
        var proposer = row.proposer();
        return new KnowledgeListItemResponse(
                v.canonicalObjectId(), v.canonicalPublicId(), v.type(), v.version(), v.title(), v.content(),
                v.structuredContent(), v.domainCodes(), v.conceptCodes(), v.state(), v.authorityLevel(),
                v.ownerFunction(), v.classification(), v.effectiveFrom(), v.effectiveTo(), v.confidence(),
                v.supersedesVersion(), v.contentHash(), v.contentIntact(), v.createdBy(), v.createdAt(),
                v.validatedBy(), v.validatedAt(), v.sourceFragmentIds(),
                proposer.actorType(), proposer.isAgent(), proposer.agentId(), v.origin(), v.originRef());
    }
}
