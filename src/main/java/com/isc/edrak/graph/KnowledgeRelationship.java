package com.isc.edrak.graph;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A typed relationship between two canonical objects (specification sections
 * 6.1 and 10.3).
 *
 * <p>This is the canonical form. The graph draws it; PostgreSQL owns it. A
 * relationship asserted only in Neo4j could not survive the rebuild section
 * 20.1 requires, and nothing would record who asserted it or whether an
 * authority ever agreed.
 *
 * <p>Governed like knowledge (ADR-004): an agent may assert an edge, and it is
 * drawn only once a validator confirms it. "This policy governs that
 * capability" is as consequential a claim as the policy itself.
 */
@Entity
@Table(name = "knowledge_relationship")
public class KnowledgeRelationship {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "public_id", nullable = false, length = 32, updatable = false)
    private String publicId;

    @Enumerated(EnumType.STRING)
    @Column(name = "relationship_type", nullable = false, length = 48, updatable = false)
    private RelationshipType relationshipType;

    @Enumerated(EnumType.STRING)
    @Column(name = "source_object_type", nullable = false, length = 32, updatable = false)
    private CanonicalObjectType sourceObjectType;

    @Column(name = "source_object_id", nullable = false, updatable = false)
    private UUID sourceObjectId;

    @Enumerated(EnumType.STRING)
    @Column(name = "target_object_type", nullable = false, length = 32, updatable = false)
    private CanonicalObjectType targetObjectType;

    @Column(name = "target_object_id", nullable = false, updatable = false)
    private UUID targetObjectId;

    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 32)
    private RelationshipState state;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "domain_codes", nullable = false, updatable = false)
    private String[] domainCodes = new String[0];

    @Column(name = "confidence", updatable = false)
    private BigDecimal confidence;

    @Column(name = "created_by", nullable = false, length = 160, updatable = false)
    private String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "validated_by", length = 160)
    private String validatedBy;

    @Column(name = "validated_at")
    private Instant validatedAt;

    @Column(name = "decision_reason")
    private String decisionReason;

    @Version
    @Column(name = "record_version", nullable = false)
    private long recordVersion;

    protected KnowledgeRelationship() {
    }

    @Column(name = "rationale", updatable = false)
    private String rationale;

    @Column(name = "resolved_in_favour_of")
    private UUID resolvedInFavourOf;

    /** For a resolved contradiction: which side stands (ADR-039). */
    public void resolvedInFavourOf(UUID objectId) {
        this.resolvedInFavourOf = objectId;
    }

    public UUID getResolvedInFavourOf() {
        return resolvedInFavourOf;
    }

    public KnowledgeRelationship(String publicId, RelationshipType relationshipType,
                                 RelationshipType.Endpoints endpoints,
                                 UUID sourceObjectId, UUID targetObjectId,
                                 List<String> domainCodes, BigDecimal confidence,
                                 String createdBy, Instant createdAt) {
        this(publicId, relationshipType, endpoints, sourceObjectId, targetObjectId, domainCodes,
                confidence, null, createdBy, createdAt);
    }

    public KnowledgeRelationship(String publicId, RelationshipType relationshipType,
                                 RelationshipType.Endpoints endpoints,
                                 UUID sourceObjectId, UUID targetObjectId,
                                 List<String> domainCodes, BigDecimal confidence,
                                 String rationale, String createdBy, Instant createdAt) {
        this.rationale = rationale;
        this.id = UUID.randomUUID();
        this.publicId = publicId;
        this.relationshipType = relationshipType;
        // The endpoint types come from the pair the assertion resolved against,
        // never from the caller: section 10.2 fixes what each relationship may
        // connect, so there is nothing for a caller to get wrong. Storing which
        // pair it was matters for SUPPORTS, which has two.
        this.sourceObjectType = endpoints.source();
        this.targetObjectType = endpoints.target();
        this.sourceObjectId = sourceObjectId;
        this.targetObjectId = targetObjectId;
        this.domainCodes = domainCodes == null ? new String[0] : domainCodes.toArray(String[]::new);
        this.confidence = confidence;
        this.createdBy = createdBy;
        this.createdAt = createdAt;
        this.state = RelationshipState.PROPOSED;
    }

    public void transitionTo(RelationshipState target) {
        if (!state.canTransitionTo(target)) {
            throw new IllegalRelationshipTransitionException(publicId, state, target);
        }
        this.state = target;
    }

    public void recordDecision(String validatedBy, String reason, Instant at) {
        this.validatedBy = validatedBy;
        this.decisionReason = reason;
        this.validatedAt = at;
    }

    public UUID getId() {
        return id;
    }

    public String getPublicId() {
        return publicId;
    }

    public RelationshipType getRelationshipType() {
        return relationshipType;
    }

    public CanonicalObjectType getSourceObjectType() {
        return sourceObjectType;
    }

    public UUID getSourceObjectId() {
        return sourceObjectId;
    }

    public CanonicalObjectType getTargetObjectType() {
        return targetObjectType;
    }

    public UUID getTargetObjectId() {
        return targetObjectId;
    }

    public RelationshipState getState() {
        return state;
    }

    public List<String> getDomainCodes() {
        return List.of(domainCodes);
    }

    public BigDecimal getConfidence() {
        return confidence;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public String getValidatedBy() {
        return validatedBy;
    }

    public Instant getValidatedAt() {
        return validatedAt;
    }

    /** Why it holds, in the proposer's words (ADR-037). */
    public String getRationale() {
        return rationale;
    }

    public String getDecisionReason() {
        return decisionReason;
    }
}
