package com.isc.edrak.experience;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * Stable experience identity (specification section 12).
 *
 * <p>Holds no content, for the reason {@code KnowledgeEntry} holds none: an
 * experience is redesigned repeatedly, and every version of Merchant Onboarding
 * has to remain the same experience. An episode recorded against version 3 must
 * still be an episode of this experience after version 7 supersedes it.
 *
 * <p>The {@code code} is the name the business uses — {@code
 * merchant-onboarding}. Section 14's EAL references an experience by it, so it
 * is part of the contract with the rest of the Factory rather than an internal
 * convenience.
 */
@Entity
@Table(name = "experience")
public class Experience {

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

    protected Experience() {
    }

    Experience(String publicId, String code, String createdBy, Instant createdAt) {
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
