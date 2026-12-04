package com.isc.edrak.learning;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * Stable identity of something learned about an experience (section 6.1).
 *
 * <p>Belongs to an experience. A learning attached to nothing would never be
 * recalled by anyone designing anything, and the whole point of section 24's
 * last line is that "future requests retrieve the learned experience instead of
 * starting from zero".
 */
@Entity
@Table(name = "learning")
public class Learning {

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

    protected Learning() {
    }

    Learning(String publicId, UUID experienceId, String createdBy, Instant createdAt) {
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
