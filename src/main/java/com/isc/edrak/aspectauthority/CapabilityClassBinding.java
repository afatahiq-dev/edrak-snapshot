package com.isc.edrak.aspectauthority;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.UUID;

/**
 * That a registered capability speaks for a capability class (ADR-068, V086). Opened PROPOSED by the capability's
 * own declaration, which is evidence and never authority; it counts only once CONFIRMED by a person holding the
 * class's fallback authority. Revoked, it is kept: the history of who could approve what is the point.
 */
@Entity
@Table(name = "capability_class_binding")
public class CapabilityClassBinding {

    /** The life of a binding. Only CONFIRMED counts. */
    public enum State {
        PROPOSED,
        CONFIRMED,
        REVOKED
    }

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "capability_id", nullable = false, updatable = false)
    private UUID capabilityId;

    @Column(name = "registry_id", nullable = false, length = 160, updatable = false)
    private String registryId;

    @Column(name = "capability_class", nullable = false, length = 64)
    private String capabilityClass;

    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 16)
    private State state;

    @Column(name = "proposed_by", nullable = false, length = 160)
    private String proposedBy;

    @Column(name = "proposed_at", nullable = false)
    private Instant proposedAt;

    @Column(name = "confirmed_by", length = 160)
    private String confirmedBy;

    @Column(name = "confirmed_at")
    private Instant confirmedAt;

    @Column(name = "revoked_by", length = 160)
    private String revokedBy;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Column(name = "note")
    private String note;

    @Version
    @Column(name = "record_version", nullable = false)
    private long recordVersion;

    protected CapabilityClassBinding() {
    }

    CapabilityClassBinding(UUID capabilityId, String registryId, String capabilityClass, String proposedBy,
                           Instant proposedAt) {
        this.id = UUID.randomUUID();
        this.capabilityId = capabilityId;
        this.registryId = registryId;
        this.capabilityClass = capabilityClass;
        this.proposedBy = proposedBy;
        this.proposedAt = proposedAt;
        this.state = State.PROPOSED;
    }

    /** A proposed binding re-declared under another class, before anyone confirmed it. */
    void redeclare(String capabilityClass, String by, Instant at) {
        if (state != State.PROPOSED) {
            throw new IllegalStateException("Only a proposed binding is re-declared.");
        }
        this.capabilityClass = capabilityClass;
        this.proposedBy = by;
        this.proposedAt = at;
    }

    void confirm(String by, String reason, Instant at) {
        if (state != State.PROPOSED) {
            throw new IllegalStateException("The binding of %s to %s is %s; only a proposed binding is confirmed."
                    .formatted(registryId, capabilityClass, state));
        }
        this.state = State.CONFIRMED;
        this.confirmedBy = by;
        this.confirmedAt = at;
        this.note = reason;
    }

    void revoke(String by, String reason, Instant at) {
        if (state == State.REVOKED) {
            throw new IllegalStateException("The binding of %s to %s is already revoked."
                    .formatted(registryId, capabilityClass));
        }
        this.state = State.REVOKED;
        this.revokedBy = by;
        this.revokedAt = at;
        this.note = reason;
    }

    public boolean isLive() {
        return state != State.REVOKED;
    }

    public UUID getId() {
        return id;
    }

    public UUID getCapabilityId() {
        return capabilityId;
    }

    public String getRegistryId() {
        return registryId;
    }

    public String getCapabilityClass() {
        return capabilityClass;
    }

    public State getState() {
        return state;
    }

    public String getProposedBy() {
        return proposedBy;
    }

    public Instant getProposedAt() {
        return proposedAt;
    }

    public String getConfirmedBy() {
        return confirmedBy;
    }

    public Instant getConfirmedAt() {
        return confirmedAt;
    }

    public String getRevokedBy() {
        return revokedBy;
    }

    public Instant getRevokedAt() {
        return revokedAt;
    }

    public String getNote() {
        return note;
    }
}
