package com.isc.edrak.solution;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * Stable solution identity, {@code SOL-########} (ADR-071, V096).
 *
 * <p>A solution is what somebody proposes against a pain: Labeeb, facing the
 * person who met the pain, brings the pain in their words and the solution it
 * proposes (ADR-069). It holds no content, for the reason {@code Component}
 * and {@code TransactionPattern} hold none: the wording is refined in versions
 * and remains this solution. What makes two solutions the same solution is the
 * pain plus the title in its normal form. The pain's area when first proposed
 * is held here too: it names whose authority decides. A solution whose every
 * wording was rejected is retired (archived), never deleted.
 */
@Entity
@Table(name = "solution")
public class Solution {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "public_id", nullable = false, length = 32, updatable = false)
    private String publicId;

    @Column(name = "pain_ref", nullable = false, length = 32, updatable = false)
    private String painRef;

    @Column(name = "domain_code", nullable = false, length = 64, updatable = false)
    private String domainCode;

    @Column(name = "normalized_title", nullable = false, length = 400, updatable = false)
    private String normalizedTitle;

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

    protected Solution() {
    }

    Solution(String publicId, String painRef, String domainCode, String normalizedTitle, String createdBy,
             Instant createdAt) {
        this.id = UUID.randomUUID();
        this.publicId = publicId;
        this.painRef = painRef;
        this.domainCode = domainCode;
        this.normalizedTitle = normalizedTitle;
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

    public String getPainRef() {
        return painRef;
    }

    public String getDomainCode() {
        return domainCode;
    }

    public String getNormalizedTitle() {
        return normalizedTitle;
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
