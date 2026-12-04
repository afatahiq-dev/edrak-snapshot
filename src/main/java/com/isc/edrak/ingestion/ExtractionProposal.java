package com.isc.edrak.ingestion;

import com.isc.edrak.common.Classification;
import com.isc.edrak.common.ContentHash;
import com.isc.edrak.knowledge.KnowledgeType;
import com.isc.edrak.source.SourceFragment;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * A typed cognitive object proposed by extraction, awaiting authority
 * (specification sections 8 and 8.1).
 *
 * <p>This is deliberately not a knowledge version. A proposal has no authority
 * level, no effective window and no canonical identity: it is a candidate. It
 * becomes memory only when a validator confirms it, at which point it produces
 * a {@code KnowledgeVersion} and records what it became (ADR-004).
 *
 * <p>Its content is derived from an uploaded document and is therefore
 * untrusted text (section 17). Nothing downstream may treat it as instruction.
 */
@Entity
@Table(name = "extraction_proposal")
public class ExtractionProposal {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "public_id", nullable = false, length = 32, updatable = false)
    private String publicId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "ingestion_job_id", nullable = false, updatable = false)
    private IngestionJob job;

    @Enumerated(EnumType.STRING)
    @Column(name = "extraction_class", nullable = false, length = 32, updatable = false)
    private ExtractionClass extractionClass;

    @Enumerated(EnumType.STRING)
    @Column(name = "knowledge_type", nullable = false, length = 32, updatable = false)
    private KnowledgeType knowledgeType;

    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 32)
    private ProposalState state;

    @Column(name = "title", nullable = false, updatable = false)
    private String title;

    @Column(name = "content", nullable = false, updatable = false)
    private String content;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "structured_content", updatable = false)
    private Map<String, Object> structuredContent;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "domain_codes", nullable = false, updatable = false)
    private String[] domainCodes = new String[0];

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "concept_codes", nullable = false, updatable = false)
    private String[] conceptCodes = new String[0];

    @Enumerated(EnumType.STRING)
    @Column(name = "classification", nullable = false, length = 32, updatable = false)
    private Classification classification;

    @Column(name = "confidence", updatable = false)
    private BigDecimal confidence;

    @Column(name = "content_hash", nullable = false, length = 64, updatable = false)
    private String contentHash;

    @Column(name = "assigned_owner_function", length = 64)
    private String assignedOwnerFunction;

    @Column(name = "assigned_by", length = 160)
    private String assignedBy;

    @Column(name = "assigned_at")
    private Instant assignedAt;

    @Column(name = "decided_by", length = 160)
    private String decidedBy;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "decision_reason")
    private String decisionReason;

    @Column(name = "promoted_knowledge_id")
    private UUID promotedKnowledgeId;

    @Column(name = "promoted_version")
    private Long promotedVersion;

    @Column(name = "extraction_method", length = 160, updatable = false)
    private String extractionMethod;

    @Column(name = "extraction_version", length = 64, updatable = false)
    private String extractionVersion;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @ManyToMany(fetch = FetchType.LAZY)
    @JoinTable(
            name = "proposal_source_ref",
            joinColumns = @JoinColumn(name = "proposal_id"),
            inverseJoinColumns = @JoinColumn(name = "source_fragment_id"))
    private Set<SourceFragment> sourceRefs = new LinkedHashSet<>();

    @Version
    @Column(name = "record_version", nullable = false)
    private long recordVersion;

    protected ExtractionProposal() {
    }

    public ExtractionProposal(String publicId, IngestionJob job, ExtractionClass extractionClass,
                              String title, String content, Map<String, Object> structuredContent,
                              List<String> domainCodes, List<String> conceptCodes,
                              Classification classification, BigDecimal confidence,
                              String extractionMethod, String extractionVersion, Instant createdAt) {
        this.id = UUID.randomUUID();
        this.publicId = publicId;
        this.job = job;
        this.extractionClass = extractionClass;
        this.knowledgeType = extractionClass.knowledgeType();
        this.title = title;
        this.content = content;
        this.structuredContent = structuredContent;
        this.domainCodes = domainCodes == null ? new String[0] : domainCodes.toArray(String[]::new);
        this.conceptCodes = conceptCodes == null ? new String[0] : conceptCodes.toArray(String[]::new);
        this.classification = classification;
        this.confidence = confidence;
        this.extractionMethod = extractionMethod;
        this.extractionVersion = extractionVersion;
        this.createdAt = createdAt;
        this.state = ProposalState.PENDING;
        this.contentHash = ContentHash.sha256Hex(title + content);
    }

    public void transitionTo(ProposalState target) {
        if (!state.canTransitionTo(target)) {
            throw new IllegalProposalTransitionException(publicId, state, target);
        }
        this.state = target;
    }

    /** Authority routing (section 8): the function expected to decide this. */
    public void assignOwner(String ownerFunction, String assignedBy, Instant at) {
        this.assignedOwnerFunction = ownerFunction;
        this.assignedBy = assignedBy;
        this.assignedAt = at;
        if (state == ProposalState.PENDING) {
            transitionTo(ProposalState.ROUTED);
        }
    }

    public void recordPromotion(UUID knowledgeId, long version, String decidedBy, String reason,
                                Instant at) {
        transitionTo(ProposalState.CONFIRMED);
        this.promotedKnowledgeId = knowledgeId;
        this.promotedVersion = version;
        this.decidedBy = decidedBy;
        this.decisionReason = reason;
        this.decidedAt = at;
    }

    public void recordRejection(String decidedBy, String reason, Instant at) {
        transitionTo(ProposalState.REJECTED);
        this.decidedBy = decidedBy;
        this.decisionReason = reason;
        this.decidedAt = at;
    }

    public void recordDuplicate(String reason, Instant at) {
        transitionTo(ProposalState.DUPLICATE);
        this.decisionReason = reason;
        this.decidedAt = at;
    }

    public void addSourceRef(SourceFragment fragment) {
        sourceRefs.add(fragment);
    }

    public UUID getId() {
        return id;
    }

    public String getPublicId() {
        return publicId;
    }

    public IngestionJob getJob() {
        return job;
    }

    public ExtractionClass getExtractionClass() {
        return extractionClass;
    }

    public KnowledgeType getKnowledgeType() {
        return knowledgeType;
    }

    public ProposalState getState() {
        return state;
    }

    public String getTitle() {
        return title;
    }

    public String getContent() {
        return content;
    }

    public Map<String, Object> getStructuredContent() {
        return structuredContent;
    }

    public List<String> getDomainCodes() {
        return List.of(domainCodes);
    }

    public List<String> getConceptCodes() {
        return List.of(conceptCodes);
    }

    public Classification getClassification() {
        return classification;
    }

    public BigDecimal getConfidence() {
        return confidence;
    }

    public String getContentHash() {
        return contentHash;
    }

    public String getAssignedOwnerFunction() {
        return assignedOwnerFunction;
    }

    public String getAssignedBy() {
        return assignedBy;
    }

    public Instant getAssignedAt() {
        return assignedAt;
    }

    public String getDecidedBy() {
        return decidedBy;
    }

    public Instant getDecidedAt() {
        return decidedAt;
    }

    public String getDecisionReason() {
        return decisionReason;
    }

    public UUID getPromotedKnowledgeId() {
        return promotedKnowledgeId;
    }

    public Long getPromotedVersion() {
        return promotedVersion;
    }

    public String getExtractionMethod() {
        return extractionMethod;
    }

    public String getExtractionVersion() {
        return extractionVersion;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Set<SourceFragment> getSourceRefs() {
        return Set.copyOf(sourceRefs);
    }
}
