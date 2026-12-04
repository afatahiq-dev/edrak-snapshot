package com.isc.edrak.constitution;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * Stable identity of an ISC Experience Constitution principle (section 13).
 *
 * <p>Section 13's first sentence is the design: "Constitution principles are
 * canonical governed objects, not static system-prompt text." A principle in a
 * prompt cannot be versioned, carries no owner or authority, cannot be cited as
 * the reason a design was rejected, and changes without anyone noticing. Held
 * here, "Identity First" has an identity, a history and a validator.
 *
 * <p>The {@code code} — {@code identity-first} — is what an experience version
 * and an EAL document cite, so it must survive rewording of the principle.
 */
@Entity
@Table(name = "constitution_principle")
public class ConstitutionPrinciple {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "public_id", nullable = false, length = 32, updatable = false)
    private String publicId;

    @Column(name = "code", nullable = false, length = 64, updatable = false)
    private String code;

    /**
     * Which constitution this principle belongs to (V073): {@code experience}
     * for the ISC Experience Constitution, {@code operating} for EOC-001.
     * Fixed for the life of the principle.
     */
    @Column(name = "scope", nullable = false, length = 32, updatable = false)
    private String scope;

    @Column(name = "created_by", nullable = false, length = 160, updatable = false)
    private String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected ConstitutionPrinciple() {
    }

    ConstitutionPrinciple(String publicId, String code, String createdBy, Instant createdAt) {
        this(publicId, code, ConstitutionService.SCOPE_EXPERIENCE, createdBy, createdAt);
    }

    ConstitutionPrinciple(String publicId, String code, String scope, String createdBy, Instant createdAt) {
        this.id = UUID.randomUUID();
        this.publicId = publicId;
        this.code = code;
        this.scope = scope;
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

    public String getScope() {
        return scope;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
