package com.isc.edrak.outbox;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.UUID;

/**
 * What a projection target holds for one canonical object (section 9.3).
 *
 * <p>Carrying the canonical version, the content hash and the embedding profile
 * turns "is the index stale?" into a comparison rather than a re-embedding
 * exercise, and makes a consistency check something an operator can run.
 */
@Entity
@Table(name = "projection_state")
public class ProjectionState {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Enumerated(EnumType.STRING)
    @Column(name = "projection_target", nullable = false, length = 32, updatable = false)
    private ProjectionTarget projectionTarget;

    @Column(name = "canonical_object_id", nullable = false, updatable = false)
    private UUID canonicalObjectId;

    @Column(name = "canonical_public_id", length = 32)
    private String canonicalPublicId;

    @Column(name = "canonical_version", nullable = false)
    private long canonicalVersion;

    @Column(name = "content_hash", nullable = false, length = 64)
    private String contentHash;

    @Column(name = "embedding_profile", length = 96)
    private String embeddingProfile;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private ProjectionStatus status;

    @Column(name = "projected_at", nullable = false)
    private Instant projectedAt;

    @Column(name = "last_error")
    private String lastError;

    @Version
    @Column(name = "record_version", nullable = false)
    private long recordVersion;

    protected ProjectionState() {
    }

    public ProjectionState(ProjectionTarget projectionTarget, UUID canonicalObjectId,
                           String canonicalPublicId, long canonicalVersion, String contentHash,
                           String embeddingProfile, ProjectionStatus status, Instant projectedAt) {
        this.id = UUID.randomUUID();
        this.projectionTarget = projectionTarget;
        this.canonicalObjectId = canonicalObjectId;
        this.canonicalPublicId = canonicalPublicId;
        this.canonicalVersion = canonicalVersion;
        this.contentHash = contentHash;
        this.embeddingProfile = embeddingProfile;
        this.status = status;
        this.projectedAt = projectedAt;
    }

    public void update(long canonicalVersion, String contentHash, String embeddingProfile,
                       ProjectionStatus status, Instant projectedAt) {
        this.canonicalVersion = canonicalVersion;
        this.contentHash = contentHash;
        this.embeddingProfile = embeddingProfile;
        this.status = status;
        this.projectedAt = projectedAt;
        this.lastError = null;
    }

    public void markFailed(String error, Instant at) {
        this.status = ProjectionStatus.FAILED;
        this.lastError = error;
        this.projectedAt = at;
    }

    /** Whether the target already holds exactly this version, under this profile. */
    public boolean matches(long canonicalVersion, String contentHash, String embeddingProfile) {
        return this.status == ProjectionStatus.PROJECTED
                && this.canonicalVersion == canonicalVersion
                && this.contentHash.equals(contentHash)
                && java.util.Objects.equals(this.embeddingProfile, embeddingProfile);
    }

    public UUID getId() {
        return id;
    }

    public ProjectionTarget getProjectionTarget() {
        return projectionTarget;
    }

    public UUID getCanonicalObjectId() {
        return canonicalObjectId;
    }

    public String getCanonicalPublicId() {
        return canonicalPublicId;
    }

    public long getCanonicalVersion() {
        return canonicalVersion;
    }

    public String getContentHash() {
        return contentHash;
    }

    public String getEmbeddingProfile() {
        return embeddingProfile;
    }

    public ProjectionStatus getStatus() {
        return status;
    }

    public Instant getProjectedAt() {
        return projectedAt;
    }

    public String getLastError() {
        return lastError;
    }
}
