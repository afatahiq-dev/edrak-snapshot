package com.isc.edrak.api.dto;

import com.isc.edrak.common.Classification;
import com.isc.edrak.ingestion.ExtractionClass;
import com.isc.edrak.ingestion.ExtractionProposal;
import com.isc.edrak.ingestion.ProposalState;
import com.isc.edrak.knowledge.KnowledgeType;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A proposal as the validator sees it.
 *
 * <p>Confidence is reported, and is the extractor's own estimate: it carries no
 * authority (section 2). {@code sourceFragmentIds} is what makes the claim
 * reviewable — a proposal whose evidence cannot be inspected should not be
 * confirmed.
 */
public record ProposalResponse(
        UUID id,
        String publicId,
        String ingestionJobPublicId,
        ExtractionClass extractionClass,
        KnowledgeType knowledgeType,
        ProposalState state,
        String title,
        String content,
        Map<String, Object> structuredContent,
        List<String> domainCodes,
        List<String> conceptCodes,
        Classification classification,
        BigDecimal confidence,
        String contentHash,
        String assignedOwnerFunction,
        Instant assignedAt,
        String decidedBy,
        Instant decidedAt,
        String decisionReason,
        String promotedKnowledgeId,
        Long promotedVersion,
        String extractionMethod,
        String extractionVersion,
        List<UUID> sourceFragmentIds,
        Instant createdAt) {

    public static ProposalResponse from(ExtractionProposal proposal) {
        return new ProposalResponse(
                proposal.getId(),
                proposal.getPublicId(),
                proposal.getJob().getPublicId(),
                proposal.getExtractionClass(),
                proposal.getKnowledgeType(),
                proposal.getState(),
                proposal.getTitle(),
                proposal.getContent(),
                proposal.getStructuredContent(),
                proposal.getDomainCodes(),
                proposal.getConceptCodes(),
                proposal.getClassification(),
                proposal.getConfidence(),
                proposal.getContentHash(),
                proposal.getAssignedOwnerFunction(),
                proposal.getAssignedAt(),
                proposal.getDecidedBy(),
                proposal.getDecidedAt(),
                proposal.getDecisionReason(),
                proposal.getPromotedKnowledgeId() == null
                        ? null : proposal.getPromotedKnowledgeId().toString(),
                proposal.getPromotedVersion(),
                proposal.getExtractionMethod(),
                proposal.getExtractionVersion(),
                proposal.getSourceRefs().stream().map(fragment -> fragment.getId()).sorted().toList(),
                proposal.getCreatedAt());
    }
}
