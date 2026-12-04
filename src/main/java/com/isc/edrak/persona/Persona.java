package com.isc.edrak.persona;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * Stable persona identity (CC-2, sections 6.1 and 12).
 *
 * <p>Holds no content, for the same reason {@code Experience} holds none. Who
 * the enterprise serves is redefined as the business learns: a "small business
 * owner" in 2026 may be understood quite differently in 2028. Every version has
 * to remain the same audience, or an experience aimed at that audience would
 * appear to change who it serves whenever the definition was refined.
 *
 * <p>The {@code code} is what an experience writes in its persona list. It is
 * the reason this table exists: before CC-2 that code matched nothing, so a
 * typo created an audience of one.
 */
@Entity
@Table(name = "persona")
public class Persona {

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

    protected Persona() {
    }

    Persona(String publicId, String code, String createdBy, Instant createdAt) {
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
