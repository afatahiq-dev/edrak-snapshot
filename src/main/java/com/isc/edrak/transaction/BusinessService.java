package com.isc.edrak.transaction;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * Stable service identity, {@code SVC-########} (ADR-070, V089).
 *
 * <p>A service is something a domain offers that experiences use: merchant →
 * terminal rental, settlement to a bank account. Nawaar's experts break a
 * domain into experiences, services and transaction patterns (ADR-069); a
 * transaction pattern names the services it runs through.
 *
 * <p>Called {@code BusinessService} in code, and {@code business_service} in
 * the schema, only to keep it apart from every technical service; to people
 * and agents it is a service, {@code SVC-}. Identity is its domain plus its
 * name in its normal form, as a component's is.
 */
@Entity
@Table(name = "business_service")
public class BusinessService {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "public_id", nullable = false, length = 32, updatable = false)
    private String publicId;

    @Column(name = "domain_code", nullable = false, length = 64, updatable = false)
    private String domainCode;

    @Column(name = "normalized_name", nullable = false, length = 400, updatable = false)
    private String normalizedName;

    @Column(name = "created_by", nullable = false, length = 160, updatable = false)
    private String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "archived_by", length = 160)
    private String archivedBy;

    @Column(name = "archived_at")
    private Instant archivedAt;

    @Column(name = "archive_reason")
    private String archiveReason;

    protected BusinessService() {
    }

    BusinessService(String publicId, String domainCode, String normalizedName, String createdBy, Instant createdAt) {
        this.id = UUID.randomUUID();
        this.publicId = publicId;
        this.domainCode = domainCode;
        this.normalizedName = normalizedName;
        this.createdBy = createdBy;
        this.createdAt = createdAt;
    }

    void recordArchive(String by, Instant at, String reason) {
        this.archivedBy = by;
        this.archivedAt = at;
        this.archiveReason = reason;
    }

    public boolean isArchived() {
        return archivedAt != null;
    }

    public UUID getId() {
        return id;
    }

    public String getPublicId() {
        return publicId;
    }

    public String getDomainCode() {
        return domainCode;
    }

    public String getNormalizedName() {
        return normalizedName;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public String getArchivedBy() {
        return archivedBy;
    }

    public Instant getArchivedAt() {
        return archivedAt;
    }

    public String getArchiveReason() {
        return archiveReason;
    }
}
