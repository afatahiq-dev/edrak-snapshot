package com.isc.edrak.capabilitygap;

import com.isc.edrak.common.Classification;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * A declared capability gap as ISC's demand (ADR-086, V129): one per
 * experience and journey step, OPEN until a person names who closes it.
 */
@Entity
@Table(name = "capability_gap")
public class CapabilityGap {

    public enum State {
        OPEN, ACCEPTED, RESOLVED, DECLINED, WITHDRAWN;

        /**
         * C-06: where a gap may go from here, the one table for it. A WITHDRAWN gap reopens when a journey declares
         * its step again; a RESOLVED one is done.
         */
        public java.util.Set<State> allowedTransitions() {
            return switch (this) {
                case OPEN -> java.util.EnumSet.of(ACCEPTED, DECLINED, WITHDRAWN);
                case ACCEPTED -> java.util.EnumSet.of(RESOLVED, DECLINED, WITHDRAWN);
                case DECLINED -> java.util.EnumSet.of(ACCEPTED, WITHDRAWN);
                case WITHDRAWN -> java.util.EnumSet.of(OPEN);
                case RESOLVED -> java.util.EnumSet.noneOf(State.class);
            };
        }

        public boolean canTransitionTo(State target) {
            return allowedTransitions().contains(target);
        }
    }

    private void moveTo(State target) {
        if (!state.canTransitionTo(target)) {
            throw new IllegalStateException("Capability gap %s cannot move from %s to %s."
                    .formatted(publicId, state, target));
        }
        this.state = target;
    }

    /** Who closes it: ISC builds it, ISC acquires it, or the builder builds it in the app. */
    public enum Route { ISC_BUILDS, ISC_ACQUIRES, BUILDER_BUILDS }

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "public_id", nullable = false, length = 32, updatable = false)
    private String publicId;

    @Column(name = "experience_id", nullable = false, updatable = false)
    private UUID experienceId;

    @Column(name = "experience_public_id", nullable = false, length = 32, updatable = false)
    private String experiencePublicId;

    @Column(name = "step_key", nullable = false, length = 128, updatable = false)
    private String stepKey;

    @Column(name = "capability_ref", nullable = false, length = 160)
    private String capabilityRef;

    @Column(name = "assembly_public_id", length = 32)
    private String assemblyPublicId;

    @Column(name = "assembly_version")
    private Long assemblyVersion;

    @Column(name = "missing", nullable = false)
    private String missing;

    @Enumerated(EnumType.STRING)
    @Column(name = "classification", nullable = false, length = 32)
    private Classification classification;

    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 16)
    private State state;

    @Enumerated(EnumType.STRING)
    @Column(name = "route", length = 16)
    private Route route;

    @Column(name = "owner_function", length = 64)
    private String ownerFunction;

    @Column(name = "due_on")
    private LocalDate dueOn;

    @Column(name = "decided_by", length = 160)
    private String decidedBy;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "decision_reason")
    private String decisionReason;

    @Column(name = "resolved_capability_id")
    private UUID resolvedCapabilityId;

    @Column(name = "resolved_by", length = 160)
    private String resolvedBy;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    @Column(name = "raised_by", nullable = false, length = 160, updatable = false)
    private String raisedBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "record_version", nullable = false)
    private long recordVersion;

    protected CapabilityGap() {
    }

    public CapabilityGap(String publicId, UUID experienceId, String experiencePublicId, String stepKey,
                         String capabilityRef, String assemblyPublicId, Long assemblyVersion, String missing,
                         Classification classification, String raisedBy, Instant at) {
        this.id = UUID.randomUUID();
        this.publicId = publicId;
        this.experienceId = experienceId;
        this.experiencePublicId = experiencePublicId;
        this.stepKey = stepKey;
        this.capabilityRef = capabilityRef;
        this.assemblyPublicId = assemblyPublicId;
        this.assemblyVersion = assemblyVersion;
        this.missing = missing;
        this.classification = classification;
        this.state = State.OPEN;
        this.raisedBy = raisedBy;
        this.createdAt = at;
        this.updatedAt = at;
    }

    /**
     * A later journey declares it again: it carries over, pointing at the journey that declared it last, at that
     * journey's classification (a gap is read as the journey that declares it is).
     */
    void carriedBy(String capabilityRef, String assemblyPublicId, Long assemblyVersion, String missing,
                   Classification classification, Instant at) {
        this.capabilityRef = capabilityRef;
        if (classification != null) {
            this.classification = classification;
        }
        this.assemblyPublicId = assemblyPublicId;
        this.assemblyVersion = assemblyVersion;
        if (state == State.OPEN && missing != null) {
            this.missing = missing;
        }
        this.updatedAt = at;
    }

    void describe(String missing, Instant at) {
        this.missing = missing;
        this.updatedAt = at;
    }

    /** Declared again after it was withdrawn: open, owned by nobody until a person accepts it again. */
    void reopen(Instant at) {
        moveTo(State.OPEN);
        this.route = null;
        this.ownerFunction = null;
        this.dueOn = null;
        this.updatedAt = at;
    }

    void withdraw(String reason, Instant at) {
        moveTo(State.WITHDRAWN);
        this.decisionReason = reason;
        this.updatedAt = at;
    }

    void accept(Route route, String ownerFunction, LocalDate dueOn, String by, String reason, Instant at) {
        moveTo(State.ACCEPTED);
        this.route = route;
        this.ownerFunction = ownerFunction;
        this.dueOn = dueOn;
        this.decidedBy = by;
        this.decidedAt = at;
        this.decisionReason = reason;
        this.updatedAt = at;
    }

    void resolve(UUID capabilityId, String by, String reason, Instant at) {
        moveTo(State.RESOLVED);
        this.resolvedCapabilityId = capabilityId;
        this.resolvedBy = by;
        this.resolvedAt = at;
        if (reason != null && !reason.isBlank()) {
            this.decisionReason = reason;
        }
        this.updatedAt = at;
    }

    void decline(String by, String reason, Instant at) {
        moveTo(State.DECLINED);
        this.decidedBy = by;
        this.decidedAt = at;
        this.decisionReason = reason;
        this.updatedAt = at;
    }

    /** Owned: a person named its route and owner, and it is still on its way or closed by a capability. */
    public boolean isOwned() {
        return state == State.ACCEPTED || state == State.RESOLVED;
    }

    public UUID getId() {
        return id;
    }

    public String getPublicId() {
        return publicId;
    }

    public UUID getExperienceId() {
        return experienceId;
    }

    public String getExperiencePublicId() {
        return experiencePublicId;
    }

    public String getStepKey() {
        return stepKey;
    }

    public String getCapabilityRef() {
        return capabilityRef;
    }

    public String getAssemblyPublicId() {
        return assemblyPublicId;
    }

    public Long getAssemblyVersion() {
        return assemblyVersion;
    }

    public String getMissing() {
        return missing;
    }

    public Classification getClassification() {
        return classification;
    }

    public State getState() {
        return state;
    }

    public Route getRoute() {
        return route;
    }

    public String getOwnerFunction() {
        return ownerFunction;
    }

    public LocalDate getDueOn() {
        return dueOn;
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

    public UUID getResolvedCapabilityId() {
        return resolvedCapabilityId;
    }

    public String getResolvedBy() {
        return resolvedBy;
    }

    public Instant getResolvedAt() {
        return resolvedAt;
    }

    public String getRaisedBy() {
        return raisedBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
