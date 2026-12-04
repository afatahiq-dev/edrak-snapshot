package com.isc.edrak.api.dto;

import com.isc.edrak.ingestion.FindingType;
import com.isc.edrak.ingestion.ProposalFinding;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** What screening noticed. Information for the validator, never a decision. */
public record ProposalFindingResponse(
        UUID id,
        FindingType findingType,
        UUID knowledgeId,
        Long knowledgeVersion,
        BigDecimal similarity,
        String detail,
        Instant detectedAt) {

    public static ProposalFindingResponse from(ProposalFinding finding) {
        return new ProposalFindingResponse(
                finding.getId(),
                finding.getFindingType(),
                finding.getKnowledgeId(),
                finding.getKnowledgeVersion(),
                finding.getSimilarity(),
                finding.getDetail(),
                finding.getDetectedAt());
    }
}
