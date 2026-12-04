package com.isc.edrak.pain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * Stable pain identity, {@code PAIN-########} (ISC Ontology v1 §3; ADR-046
 * amendment 1).
 *
 * <p>Holds no content, for the reason {@code Persona} and {@code Experience}
 * hold none: the words are refined in versions and remain this pain. What makes
 * two pains the same pain is the core statement in the person's words plus the
 * area, and two pains become one <em>only</em> by a person's confirmed merge,
 * never by similarity: similarity may suggest a merge, a person decides.
 *
 * <p><strong>Merge</strong> (§5) has the same authority as confirming. It is
 * recorded here, on the pain that disappears: {@code mergedInto} names the
 * survivor, this pain's live version is archived, and its edges are re-pointed
 * (archived and re-written against the survivor, see {@link PainRelationship}).
 * A merged pain is never deleted, so a citation or audit row naming it still
 * resolves, and a reader is sent on to the survivor.
 *
 * <p><strong>Not projected</strong> (ruling M(c), still held): a pain is never
 * embedded, never in A1's denominator and never in existing recall.
 */
@Entity
@Table(name = "pain")
public class Pain {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "public_id", nullable = false, length = 32, updatable = false)
    private String publicId;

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

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "merged_into")
    private Pain mergedInto;

    @Column(name = "merged_by", length = 160)
    private String mergedBy;

    @Column(name = "merged_at")
    private Instant mergedAt;

    @Column(name = "merge_reason")
    private String mergeReason;

    protected Pain() {
    }

    Pain(String publicId, String createdBy, Instant createdAt) {
        this.id = UUID.randomUUID();
        this.publicId = publicId;
        this.createdBy = createdBy;
        this.createdAt = createdAt;
    }

    void recordArchive(String by, Instant at, String reason) {
        this.archivedBy = by;
        this.archivedAt = at;
        this.archiveReason = reason;
    }

    /** Records that this pain is the one that disappears into {@code survivor}. */
    void recordMerge(Pain survivor, String by, Instant at, String reason) {
        if (survivor == null || survivor.getId().equals(id)) {
            throw new IllegalArgumentException("A pain cannot be merged into itself.");
        }
        if (mergedInto != null) {
            throw new IllegalStateException(
                    "%s was already merged into %s.".formatted(publicId, mergedInto.getPublicId()));
        }
        this.mergedInto = survivor;
        this.mergedBy = by;
        this.mergedAt = at;
        this.mergeReason = reason;
    }

    public boolean isMerged() {
        return mergedInto != null;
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

    public Pain getMergedInto() {
        return mergedInto;
    }

    public String getMergedBy() {
        return mergedBy;
    }

    public Instant getMergedAt() {
        return mergedAt;
    }

    public String getMergeReason() {
        return mergeReason;
    }
}
