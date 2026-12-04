package com.isc.edrak.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * A governed domain: stable identity across every version of its definition.
 *
 * <p>A domain code used to be a free-form string, and by the time anyone looked
 * it was deciding which business function may confirm an object, what an
 * authority grant is granted over, how recall narrows, and what a governance
 * review has to consider. A value that decides those things cannot stay
 * uncontrolled — a mistyped domain does not create a harmless synonym the way a
 * mistyped persona did. It creates an object nobody is authorized to confirm,
 * or one the wrong function is.
 */
@Entity
@Table(name = "knowledge_domain")
public class KnowledgeDomain {

    @Id
    private UUID id;

    @Column(name = "public_id", nullable = false, updatable = false)
    private String publicId;

    @Column(nullable = false, updatable = false)
    private String code;

    @Column(name = "created_by", nullable = false, updatable = false)
    private String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected KnowledgeDomain() {
    }

    public KnowledgeDomain(String publicId, String code, String createdBy, Instant createdAt) {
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
