package com.isc.edrak.capabilitycontext;

import com.isc.edrak.common.Classification;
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
 * A cached identity from the Capability Registry (specification sections 6.1
 * and 15).
 *
 * <p>Section 15 draws the line clearly: "Edrak does not replace the Capability
 * Registry. It stores context and accumulated experience around capabilities."
 * So this holds the registry's identifier and enough metadata to talk about a
 * capability, and nothing that would make it a second registry — no contract,
 * no configuration, no discovery. What Edrak adds is the memory of where the
 * capability was used, what governs it and what was learned.
 *
 * <p>The registry's own identifier is the natural key. Two rows for one
 * capability would let two halves of Edrak's memory attach to different copies
 * of it and never meet.
 */
@Entity
@Table(name = "capability_reference")
public class CapabilityReference {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "public_id", nullable = false, length = 32, updatable = false)
    private String publicId;

    @Column(name = "registry_id", nullable = false, length = 160, updatable = false)
    private String registryId;

    @Column(name = "name", nullable = false, length = 256)
    private String name;

    @Column(name = "description")
    private String description;

    @Column(name = "owner_function", length = 64)
    private String ownerFunction;

    @Enumerated(EnumType.STRING)
    @Column(name = "classification", nullable = false, length = 32)
    private Classification classification;

    @Column(name = "registry_source", length = 160)
    private String registrySource;

    @Column(name = "registry_version", length = 64)
    private String registryVersion;

    /**
     * The capability class it declared when it registered (ADR-068, V086). Evidence, never authority: only a
     * confirmed capability class binding makes a capability speak for its class.
     */
    @Column(name = "declared_class", length = 64)
    private String declaredClass;

    @Column(name = "created_by", nullable = false, length = 160, updatable = false)
    private String createdBy;

    /** ADR-086: ISC provides it, or a builder agent announced it. */
    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, length = 16)
    private CapabilityKind kind = CapabilityKind.BUILDER;

    /** ADR-086: ISC PROPOSED / CONFIRMED / RETIRED; BUILDER ANNOUNCED / CONFIRMED / RETIRED. */
    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 16)
    private CapabilityState state = CapabilityState.ANNOUNCED;

    /** What it provides, in the proposer's words. */
    @Column(name = "provides")
    private String provides;

    @Column(name = "confirmed_by", length = 160)
    private String confirmedBy;

    @Column(name = "confirmed_at")
    private Instant confirmedAt;

    @Column(name = "retired_by", length = 160)
    private String retiredBy;

    @Column(name = "retired_at")
    private Instant retiredAt;

    @Column(name = "state_reason")
    private String stateReason;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "record_version", nullable = false)
    private long recordVersion;

    protected CapabilityReference() {
    }

    public CapabilityReference(String publicId, String registryId, String name, String description,
                               String ownerFunction, Classification classification,
                               String registrySource, String registryVersion, String createdBy,
                               Instant createdAt) {
        this.id = UUID.randomUUID();
        this.publicId = publicId;
        this.registryId = registryId;
        this.name = name;
        this.description = description;
        this.ownerFunction = ownerFunction;
        this.classification = classification;
        this.registrySource = registrySource;
        this.registryVersion = registryVersion;
        this.createdBy = createdBy;
        this.createdAt = createdAt;
        this.updatedAt = createdAt;
    }

    /**
     * An enterprise capability ISC provides, proposed by a person (ADR-086). It
     * stays PROPOSED until a person of its owner function, or the Knowledge
     * Office, confirms it.
     */
    public static CapabilityReference proposedByIsc(String publicId, String registryId, String name,
                                                    String description, String provides, String ownerFunction,
                                                    Classification classification, String createdBy, Instant at) {
        var c = new CapabilityReference(publicId, registryId, name, description, ownerFunction, classification,
                ISC_SOURCE, null, createdBy, at);
        c.kind = CapabilityKind.ISC;
        c.state = CapabilityState.PROPOSED;
        c.provides = provides;
        return c;
    }

    /**
     * Where an ISC capability was found, when a capability server offered it as a tool (ADR-105): the server
     * ({@code mcp:<endpoint id>}) and the server's version when it was filed. A person still confirms it.
     */
    public void offeredBy(String source, String version, Instant at) {
        this.registrySource = source;
        this.registryVersion = version;
        this.updatedAt = at;
    }

    /** What an ISC capability's registry source reads: ISC's own register, not an announcer. */
    public static final String ISC_SOURCE = "isc";

    /** A person confirms it: an ISC capability ISC now provides, or a builder block a step may rest on. */
    public void confirm(String by, String reason, Instant at) {
        this.state = CapabilityState.CONFIRMED;
        this.confirmedBy = by;
        this.confirmedAt = at;
        this.stateReason = reason;
        this.updatedAt = at;
    }

    /** A person retires it: no experience may rest on it from now on. */
    public void retire(String by, String reason, Instant at) {
        this.state = CapabilityState.RETIRED;
        this.retiredBy = by;
        this.retiredAt = at;
        this.stateReason = reason;
        this.updatedAt = at;
    }

    public boolean isIsc() {
        return kind == CapabilityKind.ISC;
    }

    public CapabilityKind getKind() {
        return kind;
    }

    public CapabilityState getState() {
        return state;
    }

    public String getProvides() {
        return provides;
    }

    public String getConfirmedBy() {
        return confirmedBy;
    }

    public Instant getConfirmedAt() {
        return confirmedAt;
    }

    public String getRetiredBy() {
        return retiredBy;
    }

    public Instant getRetiredAt() {
        return retiredAt;
    }

    public String getStateReason() {
        return stateReason;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    /**
     * Refreshes the cached metadata. The registry owns these values; Edrak only
     * remembers them, so a refresh is an update rather than a new version.
     */
    /**
     * Re-caches what the registry now says. {@code registrySource} is refreshed
     * with the rest: it records which registry the cached record came from, so
     * keeping a stale one would leave the reference describing a provenance it
     * no longer has.
     */
    /**
     * Re-registration. Returns whether anything the enterprise would notice
     * changed — name, description, owner, classification, source; the
     * registry's version stamp and the time are bookkeeping, not a change.
     */
    public boolean refresh(String name, String description, String ownerFunction,
                           Classification classification, String registrySource,
                           String registryVersion, Instant at) {
        var changed = !java.util.Objects.equals(this.name, name) || !java.util.Objects.equals(this.description, description)
                || !java.util.Objects.equals(this.ownerFunction, ownerFunction) || this.classification != classification
                || !java.util.Objects.equals(this.registrySource, registrySource);
        this.name = name;
        this.description = description;
        this.ownerFunction = ownerFunction;
        this.classification = classification;
        this.registrySource = registrySource;
        this.registryVersion = registryVersion;
        this.updatedAt = at;
        return changed;
    }

    /**
     * Re-registration with a declared class (ADR-068). A null class means the announcer did not say, not that the
     * capability stopped claiming one: most announcements carry no class, and each would otherwise erase it.
     */
    public boolean refresh(String name, String description, String ownerFunction,
                           Classification classification, String registrySource,
                           String registryVersion, String declaredClass, Instant at) {
        var changed = refresh(name, description, ownerFunction, classification, registrySource, registryVersion, at);
        if (declaredClass != null && !declaredClass.equals(this.declaredClass)) {
            this.declaredClass = declaredClass;
            changed = true;
        }
        return changed;
    }

    /** Sets the class declared at first registration. */
    public void declareClass(String declaredClass) {
        this.declaredClass = declaredClass;
    }

    public String getDeclaredClass() {
        return declaredClass;
    }

    public UUID getId() {
        return id;
    }

    public String getPublicId() {
        return publicId;
    }

    public String getRegistryId() {
        return registryId;
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }

    public String getOwnerFunction() {
        return ownerFunction;
    }

    public Classification getClassification() {
        return classification;
    }

    public String getRegistrySource() {
        return registrySource;
    }

    public String getRegistryVersion() {
        return registryVersion;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
