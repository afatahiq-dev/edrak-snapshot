package com.isc.edrak.assembly;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * Stable identity of an assembly (specification section 6.1).
 *
 * <p>Always an assembly <em>of</em> an experience. Section 14's document names
 * its experience in the first line, and a composition of capabilities with no
 * stated outcome is precisely the build-first habit section 13's "Assemble
 * Before Build" exists to discourage.
 *
 * <p>One assembly identity per experience: alternative compositions are its
 * versions, so "what did we try before" is the version history rather than a
 * scatter of sibling rows nobody can order.
 */
@Entity
@Table(name = "assembly")
public class Assembly {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "public_id", nullable = false, length = 32, updatable = false)
    private String publicId;

    @Column(name = "experience_id", nullable = false, updatable = false)
    private UUID experienceId;

    @Column(name = "created_by", nullable = false, length = 160, updatable = false)
    private String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected Assembly() {
    }

    Assembly(String publicId, UUID experienceId, String createdBy, Instant createdAt) {
        this.id = UUID.randomUUID();
        this.publicId = publicId;
        this.experienceId = experienceId;
        this.createdBy = createdBy;
        this.createdAt = createdAt;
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

    public String getCreatedBy() {
        return createdBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
