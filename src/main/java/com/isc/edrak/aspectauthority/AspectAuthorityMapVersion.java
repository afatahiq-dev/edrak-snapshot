package com.isc.edrak.aspectauthority;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * One version of the authority map (ADR-068, V086). Its entries are fixed when it is proposed; what changes is only
 * its state, by a person's decision.
 */
@Entity
@Table(name = "aspect_authority_map_version")
public class AspectAuthorityMapVersion {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "map_id", nullable = false, updatable = false)
    private AspectAuthorityMapIdentity map;

    @Column(name = "version", nullable = false, updatable = false)
    private long version;

    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 16)
    private AspectAuthorityMapState state;

    @Column(name = "note", updatable = false)
    private String note;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "aspect_authority_entry", joinColumns = @JoinColumn(name = "version_id"))
    @OrderBy("facetCode ASC")
    private List<AspectAuthorityEntry> entries = new ArrayList<>();

    @Column(name = "proposed_by", nullable = false, length = 160, updatable = false)
    private String proposedBy;

    @Column(name = "proposed_at", nullable = false, updatable = false)
    private Instant proposedAt;

    @Column(name = "confirmed_by", length = 160)
    private String confirmedBy;

    @Column(name = "confirmed_at")
    private Instant confirmedAt;

    @Column(name = "rejected_by", length = 160)
    private String rejectedBy;

    @Column(name = "rejected_at")
    private Instant rejectedAt;

    @Column(name = "superseded_at")
    private Instant supersededAt;

    @Column(name = "decision_reason")
    private String decisionReason;

    @Version
    @Column(name = "record_version", nullable = false)
    private long recordVersion;

    protected AspectAuthorityMapVersion() {
    }

    AspectAuthorityMapVersion(AspectAuthorityMapIdentity map, long version, List<AspectAuthorityEntry> entries,
                              String note, String proposedBy, Instant proposedAt) {
        this.id = UUID.randomUUID();
        this.map = map;
        this.version = version;
        this.entries = new ArrayList<>(entries);
        this.note = note;
        this.proposedBy = proposedBy;
        this.proposedAt = proposedAt;
        this.state = AspectAuthorityMapState.PROPOSED;
    }

    void confirm(String by, String reason, Instant at) {
        requireProposed();
        this.state = AspectAuthorityMapState.CONFIRMED;
        this.confirmedBy = by;
        this.confirmedAt = at;
        this.decisionReason = reason;
    }

    void reject(String by, String reason, Instant at) {
        requireProposed();
        this.state = AspectAuthorityMapState.REJECTED;
        this.rejectedBy = by;
        this.rejectedAt = at;
        this.decisionReason = reason;
    }

    void supersede(Instant at) {
        if (state != AspectAuthorityMapState.CONFIRMED) {
            throw new IllegalStateException("Only the confirmed map is superseded; %s is %s.".formatted(ref(), state));
        }
        this.state = AspectAuthorityMapState.SUPERSEDED;
        this.supersededAt = at;
    }

    private void requireProposed() {
        if (state != AspectAuthorityMapState.PROPOSED) {
            throw new IllegalStateException(
                    "%s is %s; only a proposed map version is decided.".formatted(ref(), state));
        }
    }

    /** The citation form, {@code AMAP-00000001@2}. */
    public String ref() {
        return map.getPublicId() + "@" + version;
    }

    public UUID getId() {
        return id;
    }

    public AspectAuthorityMapIdentity getMap() {
        return map;
    }

    public long getVersion() {
        return version;
    }

    public AspectAuthorityMapState getState() {
        return state;
    }

    public String getNote() {
        return note;
    }

    public List<AspectAuthorityEntry> getEntries() {
        return List.copyOf(entries);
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

    public String getRejectedBy() {
        return rejectedBy;
    }

    public Instant getRejectedAt() {
        return rejectedAt;
    }

    public Instant getSupersededAt() {
        return supersededAt;
    }

    public String getDecisionReason() {
        return decisionReason;
    }
}
