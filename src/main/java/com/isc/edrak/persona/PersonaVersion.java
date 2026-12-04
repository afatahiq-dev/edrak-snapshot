package com.isc.edrak.persona;

import com.isc.edrak.common.Classification;
import com.isc.edrak.common.ContentHash;
import com.isc.edrak.governance.IllegalLifecycleTransitionException;
import com.isc.edrak.governance.LifecycleState;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * One immutable definition of an audience (CC-2, sections 6.1 and 12).
 *
 * <p>{@code constraints} is the field that changes what a critique can say. A
 * persona recorded only by its goals reads as an opportunity; recorded with what
 * limits it, it becomes a design obligation. "Often has no smartphone" turns a
 * step that assumes one from an implementation detail into a failure to serve
 * the audience the experience claims to serve.
 */
@Entity
@Table(name = "persona_version")
public class PersonaVersion {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "persona_id", nullable = false, updatable = false)
    private Persona persona;

    @Column(name = "version", nullable = false, updatable = false)
    private long version;

    @Column(name = "name", nullable = false, length = 256, updatable = false)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(name = "actor_type", nullable = false, length = 32, updatable = false)
    private ActorType actorType;

    @Column(name = "description", nullable = false, updatable = false)
    private String description;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "goals", nullable = false, updatable = false)
    private List<String> goals;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "constraints", nullable = false, updatable = false)
    private List<String> constraints;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "preferred_languages", nullable = false, updatable = false)
    private List<String> preferredLanguages;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "domain_codes", nullable = false, updatable = false)
    private List<String> domainCodes;

    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 32)
    private LifecycleState state;

    @Enumerated(EnumType.STRING)
    @Column(name = "classification", nullable = false, length = 32, updatable = false)
    private Classification classification;

    @Column(name = "authority_level", nullable = false)
    private int authorityLevel;

    @Column(name = "owner_function", length = 64, updatable = false)
    private String ownerFunction;

    @Column(name = "effective_from", updatable = false)
    private LocalDate effectiveFrom;

    @Column(name = "effective_to")
    private LocalDate effectiveTo;

    @Column(name = "content_hash", nullable = false, length = 64, updatable = false)
    private String contentHash;

    @Column(name = "supersedes_version", updatable = false)
    private Long supersedesVersion;

    @Column(name = "created_by", nullable = false, length = 160, updatable = false)
    private String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "validated_by", length = 160)
    private String validatedBy;

    @Column(name = "validated_at")
    private Instant validatedAt;

    /** EXTERNAL_AGENT when an outside agent (Helix) suggested this definition (V169); null is whoever proposed it. */
    @Column(name = "origin", length = 32, updatable = false)
    private String origin;

    /** The {@code ENR-} request the suggestion came from, when {@link #origin} is set. */
    @Column(name = "origin_ref", updatable = false)
    private String originRef;

    @Column(name = "confidence", precision = 5, scale = 4, updatable = false)
    private java.math.BigDecimal confidence;

    /**
     * What Helix kept, corrected, added and left out of the definition it was asked about (V171; ADR-103 amendment 2,
     * P3), as EdrakQi worked it out; null for anything else. Outside the hash, as where words came from is.
     */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "suggested_changes", updatable = false)
    private java.util.Map<String, Object> suggestedChanges;

    @Version
    @Column(name = "record_version", nullable = false)
    private long recordVersion;

    protected PersonaVersion() {
    }

    PersonaVersion(Persona persona, long version, ProposePersonaCommand command,
                   Long supersedesVersion, String createdBy, Instant createdAt) {
        this.id = UUID.randomUUID();
        this.persona = persona;
        this.version = version;
        this.name = command.name();
        this.actorType = command.actorType();
        this.description = command.description();
        this.goals = List.copyOf(command.goals());
        this.constraints = List.copyOf(command.constraints());
        this.preferredLanguages = List.copyOf(command.preferredLanguages());
        this.domainCodes = List.copyOf(command.domainCodes());
        this.classification = command.classification();
        this.ownerFunction = command.ownerFunction();
        this.effectiveFrom = command.effectiveFrom();
        this.supersedesVersion = supersedesVersion;
        this.createdBy = createdBy;
        this.createdAt = createdAt;
        this.state = LifecycleState.PROPOSED;
        this.authorityLevel = 0;
        this.contentHash = ContentHash.sha256Hex(canonicalContent());
    }

    /** See {@code KnowledgeVersion} for why the separator is what it is. */
    private static final String FIELD_SEPARATOR = "\u001E";

    /**
     * The exact text the content hash covers, in this order:
     *
     * <pre>
     * name RS actorType RS description RS goals RS constraints RS languages
     * RS domains
     * </pre>
     *
     * <p>The actor type is in the basis deliberately. Reclassifying a persona
     * from human to agent changes what every principle check concludes about
     * every experience serving it, and doing so without disturbing the hash
     * would let the most consequential edit available here pass unnoticed.
     */
    private String canonicalContent() {
        return String.join(FIELD_SEPARATOR,
                name,
                actorType.name(),
                description,
                String.join(",", goals),
                String.join(",", constraints),
                String.join(",", preferredLanguages),
                String.join(",", domainCodes));
    }

    public boolean hasIntactContent() {
        return contentHash.equals(ContentHash.sha256Hex(canonicalContent()));
    }

    void transitionTo(LifecycleState target) {
        if (!state.canTransitionTo(target)) {
            throw new IllegalLifecycleTransitionException(
                    persona.getPublicId(), version, state, target);
        }
        this.state = target;
    }

    /** The origin an outside agent's suggestion carries: EXTERNAL_AGENT. */
    public static final String EXTERNAL_AGENT = "EXTERNAL_AGENT";

    /**
     * Marks a definition not yet saved as an outside agent's suggestion: origin EXTERNAL_AGENT, the {@code ENR-}
     * request, confidence 0.5 (as pains and experiences, V071). Outside the hash: where words came from is not
     * what they say.
     */
    void suggestedBy(com.isc.edrak.common.ExternalSuggestion suggestion) {
        suggestedBy(suggestion, null);
    }

    /** The same, with what it changed of the definition it was asked about. */
    void suggestedBy(com.isc.edrak.common.ExternalSuggestion suggestion, java.util.Map<String, Object> changes) {
        this.suggestedChanges = changes == null ? null : new java.util.LinkedHashMap<>(changes);
        this.origin = EXTERNAL_AGENT;
        this.originRef = suggestion.enrichmentRef();
        this.confidence = com.isc.edrak.common.ExternalSuggestion.CONFIDENCE;
    }

    /** Whether an outside agent (Helix) suggested this definition. */
    public boolean suggestedByOutsideAgent() {
        return EXTERNAL_AGENT.equals(origin);
    }

    public String getOrigin() {
        return origin;
    }

    public String getOriginRef() {
        return originRef;
    }

    /** What Helix kept, corrected, added and left out; null when it is not Helix's revision-3 suggestion. */
    public java.util.Map<String, Object> getSuggestedChanges() {
        return suggestedChanges;
    }

    public java.math.BigDecimal getConfidence() {
        return confidence;
    }

    void recordValidation(String validator, int level, Instant at) {
        this.validatedBy = validator;
        this.authorityLevel = level;
        this.validatedAt = at;
    }

    void markSuperseded(LocalDate closedOn) {
        transitionTo(LifecycleState.SUPERSEDED);
        this.effectiveTo = closedOn;
    }

    public UUID getId() {
        return id;
    }

    public Persona getPersona() {
        return persona;
    }

    public long getVersion() {
        return version;
    }

    public String getName() {
        return name;
    }

    public ActorType getActorType() {
        return actorType;
    }

    public String getDescription() {
        return description;
    }

    public List<String> getGoals() {
        return goals;
    }

    public List<String> getConstraints() {
        return constraints;
    }

    public List<String> getPreferredLanguages() {
        return preferredLanguages;
    }

    public List<String> getDomainCodes() {
        return domainCodes;
    }

    public LifecycleState getState() {
        return state;
    }

    public Classification getClassification() {
        return classification;
    }

    public int getAuthorityLevel() {
        return authorityLevel;
    }

    public String getOwnerFunction() {
        return ownerFunction;
    }

    public LocalDate getEffectiveFrom() {
        return effectiveFrom;
    }

    public LocalDate getEffectiveTo() {
        return effectiveTo;
    }

    public String getContentHash() {
        return contentHash;
    }

    public Long getSupersedesVersion() {
        return supersedesVersion;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public String getValidatedBy() {
        return validatedBy;
    }

    public Instant getValidatedAt() {
        return validatedAt;
    }
}
