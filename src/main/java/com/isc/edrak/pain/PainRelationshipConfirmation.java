package com.isc.edrak.pain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * One area's confirmation of one pain edge (ISC Ontology v1 §5, ruling M(b)).
 *
 * <p>When a pain and an experience belong to different areas, each affected
 * area's confirming authority must confirm; this row is how each one is
 * recorded. One row per (edge, area): a person holding authority over several
 * affected areas writes one row for each, never a single row standing for
 * all. The edge becomes CONFIRMED when every code in
 * {@link PainRelationship#getAffectedAreaCodes()} has a row. Append-only: a
 * confirmation is never withdrawn by editing it.
 *
 * <p>The Knowledge Office's wildcard authority rules on whether a relation
 * <em>type</em> is valid, never on whether a particular edge holds; it confirms
 * here only for an area it actually governs.
 */
@Entity
@Table(name = "pain_relationship_confirmation")
public class PainRelationshipConfirmation {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "relationship_id", nullable = false, updatable = false)
    private PainRelationship relationship;

    @Column(name = "area_code", nullable = false, length = 64, updatable = false)
    private String areaCode;

    @Column(name = "confirmed_by", nullable = false, length = 160, updatable = false)
    private String confirmedBy;

    @Column(name = "confirmed_at", nullable = false, updatable = false)
    private Instant confirmedAt;

    @Column(name = "reason", updatable = false)
    private String reason;

    protected PainRelationshipConfirmation() {
    }

    PainRelationshipConfirmation(PainRelationship relationship, String areaCode, String confirmedBy,
                                 Instant confirmedAt, String reason) {
        this.id = UUID.randomUUID();
        this.relationship = relationship;
        this.areaCode = areaCode;
        this.confirmedBy = confirmedBy;
        this.confirmedAt = confirmedAt;
        this.reason = reason;
    }

    public UUID getId() {
        return id;
    }

    public PainRelationship getRelationship() {
        return relationship;
    }

    public String getAreaCode() {
        return areaCode;
    }

    public String getConfirmedBy() {
        return confirmedBy;
    }

    public Instant getConfirmedAt() {
        return confirmedAt;
    }

    public String getReason() {
        return reason;
    }
}
