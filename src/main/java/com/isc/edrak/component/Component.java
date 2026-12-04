package com.isc.edrak.component;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * Stable component identity, {@code COMP-########} (BAIP-001 §5.1; D-2,
 * decided by Architecture on 14 October 2026; ADR-059).
 *
 * <p>A component is a bounded part of a domain that has its own people,
 * outcome and owner: merchant → onboarding, terminal logistics, settlement.
 * It is <em>not</em> a sub-domain. The domain registry forbids hierarchy
 * ({@code DomainKind}), so a component is its own object, PART_OF exactly one
 * domain, and COMPOSES the experiences people live in it
 * ({@link ComponentComposition}).
 *
 * <p>Holds no content, for the reason {@code Pain} and {@code Experience} hold
 * none: the wording is refined in versions and remains this component. What
 * makes two components the same component is the domain plus the name in its
 * normal form, so a second session that names "Terminal logistics" finds the
 * component the first one proposed instead of minting another.
 *
 * <p>A component whose every wording was rejected is retired: archived, with
 * the rejection as the reason, so it no longer holds its name. It is never
 * deleted; a citation or audit row naming it still resolves.
 */
@Entity
@Table(name = "component")
public class Component {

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

    protected Component() {
    }

    Component(String publicId, String domainCode, String normalizedName, String createdBy, Instant createdAt) {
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
