package com.isc.edrak.capabilitycontext;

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

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * What the enterprise has found about composing two capabilities (CC-8).
 *
 * <p>Not registry metadata. Section 15 keeps contracts and discovery in the
 * Capability Registry and gives Edrak what it alone knows: that these two were
 * composed, and it did not work, and why. Section 13 asks authors to prefer
 * proven compositions; before this there was nowhere to look up which ones had
 * been tried.
 *
 * <p>The pair is stored in a canonical order, so A-with-B and B-with-A are one
 * row. Compatibility is symmetric — two capabilities that cannot be composed
 * cannot be composed in either direction — and permitting both orderings would
 * let the enterprise hold two contradictory declarations about one fact, with a
 * validator answering whichever it read first.
 *
 * <p>Governed like anything else, and the asymmetry of the risk is worth
 * stating: a wrong incompatibility breaks nothing. It just quietly stops good
 * designs being proposed, and nobody ever notices the ones that were not.
 */
@Entity
@Table(name = "capability_compatibility")
public class CapabilityCompatibility {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "public_id", nullable = false, length = 32, updatable = false)
    private String publicId;

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "left_capability_id", nullable = false, updatable = false)
    private CapabilityReference left;

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "right_capability_id", nullable = false, updatable = false)
    private CapabilityReference right;

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, length = 32, updatable = false)
    private CompatibilityKind kind;

    @Column(name = "reason", nullable = false, updatable = false)
    private String reason;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "conditions", nullable = false, updatable = false)
    private List<String> conditions;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "evidence_refs", nullable = false, updatable = false)
    private List<String> evidenceRefs;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "domain_codes", nullable = false, updatable = false)
    private List<String> domainCodes;

    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 32)
    private LifecycleState state;

    @Enumerated(EnumType.STRING)
    @Column(name = "classification", nullable = false, length = 32, updatable = false)
    private Classification classification;

    @Column(name = "authority_level", nullable = false)
    private int authorityLevel;

    @Column(name = "owner_function", length = 64, updatable = false)
    private String ownerFunction;

    @Column(name = "content_hash", nullable = false, length = 64, updatable = false)
    private String contentHash;

    @Column(name = "created_by", nullable = false, length = 160, updatable = false)
    private String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "validated_by", length = 160)
    private String validatedBy;

    @Column(name = "validated_at")
    private Instant validatedAt;

    @Version
    @Column(name = "record_version", nullable = false)
    private long recordVersion;

    protected CapabilityCompatibility() {
    }

    /**
     * @param left  the capability whose registry id sorts first — the caller
     *              orders the pair, so the invariant is established once rather
     *              than trusted at every call site
     */
    CapabilityCompatibility(String publicId, CapabilityReference left, CapabilityReference right,
                            DeclareCompatibilityCommand command, String createdBy,
                            Instant createdAt) {
        this.id = UUID.randomUUID();
        this.publicId = publicId;
        this.left = left;
        this.right = right;
        this.kind = command.kind();
        this.reason = command.reason();
        this.conditions = List.copyOf(command.conditions());
        this.evidenceRefs = List.copyOf(command.evidenceRefs());
        this.domainCodes = List.copyOf(command.domainCodes());
        this.classification = command.classification();
        this.ownerFunction = command.ownerFunction();
        this.createdBy = createdBy;
        this.createdAt = createdAt;
        this.state = LifecycleState.PROPOSED;
        this.authorityLevel = 0;
        this.contentHash = ContentHash.sha256Hex(canonicalContent());
    }

    /** See {@code KnowledgeVersion} for why the separator is what it is. */
    private static final String FIELD_SEPARATOR = "\u001E";

    /**
     * The exact text the content hash covers, in this order:
     *
     * <pre>
     * leftRegistryId RS rightRegistryId RS kind RS reason RS conditions
     * </pre>
     *
     * <p>The conditions are in the basis. A CONDITIONAL declaration whose
     * conditions could be edited afterwards would let the caveat that made it
     * safe be removed from a confirmed record — which is the same edit as
     * turning it into COMPATIBLE, made in a field nobody reviews.
     */
    private String canonicalContent() {
        return String.join(FIELD_SEPARATOR,
                left.getRegistryId(),
                right.getRegistryId(),
                kind.name(),
                reason,
                String.join(",", conditions));
    }

    public boolean hasIntactContent() {
        return contentHash.equals(ContentHash.sha256Hex(canonicalContent()));
    }

    void transitionTo(LifecycleState target) {
        if (!state.canTransitionTo(target)) {
            throw new IllegalLifecycleTransitionException(publicId, 1L, state, target);
        }
        this.state = target;
    }

    void recordValidation(String validator, int level, Instant at) {
        this.validatedBy = validator;
        this.authorityLevel = level;
        this.validatedAt = at;
    }

    /** Whether this declaration concerns the given pair, in either order. */
    public boolean concerns(UUID first, UUID second) {
        return (left.getId().equals(first) && right.getId().equals(second))
                || (left.getId().equals(second) && right.getId().equals(first));
    }

    public UUID getId() {
        return id;
    }

    public String getPublicId() {
        return publicId;
    }

    public CapabilityReference getLeft() {
        return left;
    }

    public CapabilityReference getRight() {
        return right;
    }

    public CompatibilityKind getKind() {
        return kind;
    }

    public String getReason() {
        return reason;
    }

    public List<String> getConditions() {
        return conditions;
    }

    public List<String> getEvidenceRefs() {
        return evidenceRefs;
    }

    public List<String> getDomainCodes() {
        return domainCodes;
    }

    public LifecycleState getState() {
        return state;
    }

    public Classification getClassification() {
        return classification;
    }

    public int getAuthorityLevel() {
        return authorityLevel;
    }

    public String getOwnerFunction() {
        return ownerFunction;
    }

    public String getContentHash() {
        return contentHash;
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
}
