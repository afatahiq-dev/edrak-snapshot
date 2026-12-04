package com.isc.edrak.transaction;

import com.isc.edrak.common.Classification;
import com.isc.edrak.common.ContentHash;
import com.isc.edrak.governance.IllegalLifecycleTransitionException;
import com.isc.edrak.governance.LifecycleState;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One immutable wording of a service (ADR-070), with the lifecycle every
 * versioned object has. One CONFIRMED and at most one PROPOSED per service.
 */
@Entity
@Table(name = "business_service_version")
public class BusinessServiceVersion {

    private static final String FIELD_SEPARATOR = "\u001E";

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "service_id", nullable = false, updatable = false)
    private BusinessService service;

    @Column(name = "version", nullable = false, updatable = false)
    private long version;

    @Column(name = "name", nullable = false, updatable = false)
    private String name;

    @Column(name = "description", updatable = false)
    private String description;

    @Column(name = "component_ref", length = 32, updatable = false)
    private String componentRef;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "experience_refs", nullable = false, updatable = false)
    private List<String> experienceRefs;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "capability_refs", nullable = false, updatable = false)
    private List<String> capabilityRefs;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "evidence", nullable = false, updatable = false)
    private Map<String, Object> evidence;

    @Enumerated(EnumType.STRING)
    @Column(name = "classification", nullable = false, length = 32, updatable = false)
    private Classification classification;

    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 32)
    private LifecycleState state;

    @Column(name = "supersedes_version", updatable = false)
    private Long supersedesVersion;

    @Column(name = "content_hash", nullable = false, length = 64, updatable = false)
    private String contentHash;

    @Column(name = "proposed_by", nullable = false, length = 160, updatable = false)
    private String proposedBy;

    @Column(name = "proposed_at", nullable = false, updatable = false)
    private Instant proposedAt;

    @Column(name = "validated_by", length = 160)
    private String validatedBy;

    @Column(name = "validated_at")
    private Instant validatedAt;

    @Column(name = "rejection_reason")
    private String rejectionReason;

    @Enumerated(EnumType.STRING)
    @Column(name = "origin", nullable = false, length = 32, updatable = false)
    private TransactionOrigin origin;

    @Column(name = "origin_ref", length = 128, updatable = false)
    private String originRef;

    @Column(name = "confidence", updatable = false)
    private BigDecimal confidence;

    @Column(name = "external_ref", length = 32, updatable = false)
    private String externalRef;

    @Version
    @Column(name = "record_version", nullable = false)
    private long recordVersion;

    /**
     * Who withdrew this version and on what words (ADR-081), read from
     * {@code proposal_withdrawal} the first time it is asked, and only of a
     * WITHDRAWN version.
     */
    @jakarta.persistence.Transient
    private com.isc.edrak.withdrawal.Withdrawal withdrawal;

    protected BusinessServiceVersion() {
    }

    BusinessServiceVersion(BusinessService service, long version, Long supersedesVersion, ProposeServiceCommand c,
                           TransactionOrigin origin, BigDecimal confidence, String proposedBy, Instant proposedAt) {
        this.id = UUID.randomUUID();
        this.service = service;
        this.version = version;
        this.supersedesVersion = supersedesVersion;
        this.name = c.name();
        this.description = c.description();
        this.componentRef = c.componentRef();
        this.experienceRefs = List.copyOf(c.experienceRefs());
        this.capabilityRefs = List.copyOf(c.capabilityRefs());
        this.evidence = c.evidence().json();
        this.classification = c.classification();
        this.origin = origin;
        this.originRef = c.originRef();
        this.externalRef = origin == TransactionOrigin.EXTERNAL_AGENT ? c.externalRef() : null;
        this.confidence = confidence;
        this.proposedBy = proposedBy;
        this.proposedAt = proposedAt;
        this.state = LifecycleState.PROPOSED;
        this.contentHash = ContentHash.sha256Hex(canonicalContent());
    }

    /**
     * The exact text the content hash covers:
     *
     * <pre>
     * domainCode RS name RS description RS componentRef RS experienceRefs(",") RS capabilityRefs(",")
     * </pre>
     */
    String canonicalContent() {
        return canonicalContent(service.getDomainCode(), name, description, componentRef, experienceRefs,
                capabilityRefs);
    }

    static String canonicalContent(String domain, ProposeServiceCommand c) {
        return canonicalContent(domain, c.name(), c.description(), c.componentRef(), c.experienceRefs(),
                c.capabilityRefs());
    }

    private static String canonicalContent(String domain, String name, String description, String componentRef,
                                           List<String> experienceRefs, List<String> capabilityRefs) {
        return String.join(FIELD_SEPARATOR, domain, name, description == null ? "" : description,
                componentRef == null ? "" : componentRef, String.join(",", experienceRefs),
                String.join(",", capabilityRefs));
    }

    void transitionTo(LifecycleState target) {
        if (!state.canTransitionTo(target)) {
            throw new IllegalLifecycleTransitionException(service.getPublicId(), version, state, target);
        }
        this.state = target;
    }

    void recordValidation(String validator, Instant at) {
        this.validatedBy = validator;
        this.validatedAt = at;
    }

    void recordRejection(String validator, Instant at, String reason) {
        transitionTo(LifecycleState.REJECTED);
        recordValidation(validator, at);
        this.rejectionReason = reason;
    }

    public UUID getId() {
        return id;
    }

    public BusinessService getService() {
        return service;
    }

    public long getVersion() {
        return version;
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }

    public String getComponentRef() {
        return componentRef;
    }

    public List<String> getExperienceRefs() {
        return experienceRefs;
    }

    public List<String> getCapabilityRefs() {
        return capabilityRefs;
    }

    public TransactionEvidence getEvidence() {
        return TransactionEvidence.from(evidence);
    }

    public Classification getClassification() {
        return classification;
    }

    public LifecycleState getState() {
        return state;
    }

    public Long getSupersedesVersion() {
        return supersedesVersion;
    }

    public String getContentHash() {
        return contentHash;
    }

    public String getProposedBy() {
        return proposedBy;
    }

    public Instant getProposedAt() {
        return proposedAt;
    }

    public String getValidatedBy() {
        return validatedBy;
    }

    public Instant getValidatedAt() {
        return validatedAt;
    }

    public String getRejectionReason() {
        return rejectionReason;
    }

    public TransactionOrigin getOrigin() {
        return origin;
    }

    public String getOriginRef() {
        return originRef;
    }

    public BigDecimal getConfidence() {
        return confidence;
    }

    public String getExternalRef() {
        return externalRef;
    }

    /** Who withdrew this version and on what words (ADR-081); null unless it is WITHDRAWN. */
    public com.isc.edrak.withdrawal.Withdrawal getWithdrawal() {
        if (state != LifecycleState.WITHDRAWN) {
            return null;
        }
        if (withdrawal == null) {
            withdrawal = com.isc.edrak.withdrawal.Withdrawal.of(com.isc.edrak.withdrawal.ProposalKind.SERVICE,
                    service.getPublicId(), version);
        }
        return withdrawal;
    }
}
