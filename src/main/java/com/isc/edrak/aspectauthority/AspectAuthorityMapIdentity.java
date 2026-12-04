package com.isc.edrak.aspectauthority;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * The stable identity of the authority map (ADR-068, V086), {@code AMAP-########}. Its versions carry the entries;
 * this row only gives them a name to be cited by ({@code AMAP-00000001@2}).
 */
@Entity
@Table(name = "aspect_authority_map")
public class AspectAuthorityMapIdentity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "public_id", nullable = false, length = 32, updatable = false)
    private String publicId;

    @Column(name = "created_by", nullable = false, length = 160, updatable = false)
    private String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected AspectAuthorityMapIdentity() {
    }

    AspectAuthorityMapIdentity(String publicId, String createdBy, Instant createdAt) {
        this.id = UUID.randomUUID();
        this.publicId = publicId;
        this.createdBy = createdBy;
        this.createdAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public String getPublicId() {
        return publicId;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
