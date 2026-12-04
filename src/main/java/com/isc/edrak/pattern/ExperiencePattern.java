package com.isc.edrak.pattern;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * Stable identity of a reusable experience pattern (specification section 12).
 *
 * <p>Separate from its versions for the reason every canonical object here is:
 * a pattern is refined as it is used, and an experience that says it
 * instantiates "progressive-trust-onboarding" must keep meaning that after the
 * pattern is revised.
 */
@Entity
@Table(name = "experience_pattern")
public class ExperiencePattern {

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

    protected ExperiencePattern() {
    }

    ExperiencePattern(String publicId, String code, String createdBy, Instant createdAt) {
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
