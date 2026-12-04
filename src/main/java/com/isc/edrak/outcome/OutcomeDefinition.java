package com.isc.edrak.outcome;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * Stable identity for a metric (CC-3, sections 6.1 and 10.1).
 *
 * <p>The {@code code} is what a runtime reports —
 * {@code time_to_complete_seconds} — so it is part of the contract with the
 * rest of the Factory rather than something each episode invents. Before CC-3
 * it was invented per episode, and two spellings of one metric were aggregated
 * separately forever.
 *
 * <p>Holds no meaning, because the meaning changes. A target tightened next
 * year must not reclassify last year's evidence as failure, so what a metric
 * commits to lives on the version and a measurement pins the version it was
 * judged against.
 */
@Entity
@Table(name = "outcome_definition")
public class OutcomeDefinition {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "public_id", nullable = false, length = 32, updatable = false)
    private String publicId;

    @Column(name = "code", nullable = false, length = 64, updatable = false)
    private String code;

    @Column(name = "created_by", nullable = false, length = 160, updatable = false)
    private String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected OutcomeDefinition() {
    }

    OutcomeDefinition(String publicId, String code, String createdBy, Instant createdAt) {
        this.id = UUID.randomUUID();
        this.publicId = publicId;
        this.code = code;
        this.createdBy = createdBy;
        this.createdAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public String getPublicId() {
        return publicId;
    }

    public String getCode() {
        return code;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
