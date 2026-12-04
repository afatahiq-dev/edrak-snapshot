package com.isc.edrak.transaction;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * Stable transaction pattern identity, {@code TXP-########} (ADR-070, V089).
 *
 * <p>A transaction pattern is how value changes hands in an experience: who
 * takes part, who gives what to whom and when, the steps, where the money goes
 * and how it settles, what makes the parties trust each other, how a dispute
 * ends and who carries which risk. The owner's identity of 17 October 2026
 * (ADR-069) calls it the real value of breaking a domain down.
 *
 * <p>Holds no content, for the reason {@code Component} holds none: the wording
 * is refined in versions and remains this pattern. What makes two patterns the
 * same pattern is the first domain plus the name in its normal form. A pattern
 * whose every wording was rejected is retired (archived), never deleted.
 */
@Entity
@Table(name = "transaction_pattern")
public class TransactionPattern {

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

    protected TransactionPattern() {
    }

    TransactionPattern(String publicId, String domainCode, String normalizedName, String createdBy, Instant createdAt) {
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
