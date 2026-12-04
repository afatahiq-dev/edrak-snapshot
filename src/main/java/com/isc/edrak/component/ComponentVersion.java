package com.isc.edrak.component;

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
 * One immutable wording of a component (BAIP-001 §5.1, §5.2).
 *
 * <p>The governed lifecycle every versioned object has ({@link LifecycleState}):
 * PROPOSED → CONFIRMED / REJECTED; a confirmed wording is SUPERSEDED by the next
 * confirmed one and ARCHIVED when the component is retired. One CONFIRMED and at
 * most one PROPOSED version per component at a time ({@code ux_component_confirmed},
 * {@code ux_component_proposed}).
 *
 * <p>Who decides is the confirmer of the component's domain, never an agent. A
 * version above the caller's clearance is invisible to them: it reads as not
 * found.
 */
@Entity
@Table(name = "component_version")
public class ComponentVersion {

    /** See {@code KnowledgeVersion} for why the separator is what it is. */
    private static final String FIELD_SEPARATOR = "\u001E";

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "component_id", nullable = false, updatable = false)
    private Component component;

    @Column(name = "version", nullable = false, updatable = false)
    private long version;

    @Column(name = "name", nullable = false, updatable = false)
    private String name;

    @Column(name = "boundary", updatable = false)
    private String boundary;

    @Column(name = "owner_function", length = 64, updatable = false)
    private String ownerFunction;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "people", nullable = false, updatable = false)
    private List<String> people;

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
    private ComponentOrigin origin;

    @Column(name = "origin_ref", nullable = false, length = 128, updatable = false)
    private String originRef;

    @Version
    @Column(name = "record_version", nullable = false)
    private long recordVersion;

    protected ComponentVersion() {
    }

    ComponentVersion(Component component, long version, String name, String boundary, String ownerFunction,
                     List<String> people, Classification classification, Long supersedesVersion,
                     ComponentOrigin origin, String originRef, String proposedBy, Instant proposedAt) {
        this.id = UUID.randomUUID();
        this.component = component;
        this.version = version;
        this.name = name;
        this.boundary = boundary;
        this.ownerFunction = ownerFunction;
        this.people = List.copyOf(people);
        this.classification = classification;
        this.supersedesVersion = supersedesVersion;
        this.origin = origin;
        this.originRef = originRef;
        this.proposedBy = proposedBy;
        this.proposedAt = proposedAt;
        this.state = LifecycleState.PROPOSED;
        this.contentHash = ContentHash.sha256Hex(canonicalContent());
    }

    /**
     * The exact text the content hash covers, in this order:
     *
     * <pre>
     * domainCode RS name RS boundary("" when null) RS ownerFunction("" when null) RS people(",")
     * </pre>
     */
    String canonicalContent() {
        return String.join(FIELD_SEPARATOR,
                component.getDomainCode(),
                name,
                boundary == null ? "" : boundary,
                ownerFunction == null ? "" : ownerFunction,
                String.join(",", people));
    }

    void transitionTo(LifecycleState target) {
        if (!state.canTransitionTo(target)) {
            throw new IllegalLifecycleTransitionException(component.getPublicId(), version, state, target);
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

    public Component getComponent() {
        return component;
    }

    public long getVersion() {
        return version;
    }

    public String getName() {
        return name;
    }

    public String getBoundary() {
        return boundary;
    }

    public String getOwnerFunction() {
        return ownerFunction;
    }

    public List<String> getPeople() {
        return people;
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

    public ComponentOrigin getOrigin() {
        return origin;
    }

    public String getOriginRef() {
        return originRef;
    }
}
