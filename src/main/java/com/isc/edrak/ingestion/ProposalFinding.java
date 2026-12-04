package com.isc.edrak.ingestion;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Something screening noticed about a proposal, put in front of the validator.
 *
 * <p>A finding decides nothing. Similarity can discover a candidate but cannot
 * override authority (section 2), so a contradiction finding is information for
 * the person deciding, never an automatic rejection.
 */
@Entity
@Table(name = "proposal_finding")
public class ProposalFinding {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "proposal_id", nullable = false, updatable = false)
    private UUID proposalId;

    @Enumerated(EnumType.STRING)
    @Column(name = "finding_type", nullable = false, length = 32, updatable = false)
    private FindingType findingType;

    @Column(name = "knowledge_id", updatable = false)
    private UUID knowledgeId;

    @Column(name = "knowledge_version", updatable = false)
    private Long knowledgeVersion;

    @Column(name = "similarity", updatable = false)
    private BigDecimal similarity;

    @Column(name = "detail", updatable = false)
    private String detail;

    @Column(name = "detected_at", nullable = false, updatable = false)
    private Instant detectedAt;

    protected ProposalFinding() {
    }

    public ProposalFinding(UUID proposalId, FindingType findingType, UUID knowledgeId,
                           Long knowledgeVersion, BigDecimal similarity, String detail,
                           Instant detectedAt) {
        this.id = UUID.randomUUID();
        this.proposalId = proposalId;
        this.findingType = findingType;
        this.knowledgeId = knowledgeId;
        this.knowledgeVersion = knowledgeVersion;
        this.similarity = similarity;
        this.detail = detail;
        this.detectedAt = detectedAt;
    }

    public UUID getId() {
        return id;
    }

    public UUID getProposalId() {
        return proposalId;
    }

    public FindingType getFindingType() {
        return findingType;
    }

    public UUID getKnowledgeId() {
        return knowledgeId;
    }

    public Long getKnowledgeVersion() {
        return knowledgeVersion;
    }

    public BigDecimal getSimilarity() {
        return similarity;
    }

    public String getDetail() {
        return detail;
    }

    public Instant getDetectedAt() {
        return detectedAt;
    }
}
