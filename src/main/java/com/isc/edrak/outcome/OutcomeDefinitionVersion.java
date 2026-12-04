package com.isc.edrak.outcome;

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

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * One immutable definition of a metric (CC-3, section 6.1).
 *
 * <p>The target is the field that makes this governed rather than a lookup
 * table. What an experience is committing to is a claim the business makes
 * about itself — section 25 states several of them — and while it travelled in
 * the episode payload it was being asserted by the thing being measured.
 */
@Entity
@Table(name = "outcome_definition_version")
public class OutcomeDefinitionVersion {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "outcome_id", nullable = false, updatable = false)
    private OutcomeDefinition outcome;

    @Column(name = "version", nullable = false, updatable = false)
    private long version;

    @Column(name = "name", nullable = false, length = 256, updatable = false)
    private String name;

    @Column(name = "description", nullable = false, updatable = false)
    private String description;

    @Column(name = "unit", nullable = false, length = 32, updatable = false)
    private String unit;

    @Enumerated(EnumType.STRING)
    @Column(name = "direction", nullable = false, length = 32, updatable = false)
    private OutcomeDirection direction;

    @Column(name = "target_value", precision = 18, scale = 6, updatable = false)
    private BigDecimal targetValue;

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

    @Version
    @Column(name = "record_version", nullable = false)
    private long recordVersion;

    /** V167 (audit C-6): the personas the outcome is for, by code; empty when none is named. */
    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "persona_codes", nullable = false, updatable = false)
    private List<String> personaCodes = List.of();

    /** V167: what is true for those people when it is reached, in words; empty when none is named. */
    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "success_criteria", nullable = false, updatable = false)
    private List<String> successCriteria = List.of();

    /** V167: the situation it holds in; null when none is named. */
    @Column(name = "context", updatable = false)
    private String context;

    protected OutcomeDefinitionVersion() {
    }

    OutcomeDefinitionVersion(OutcomeDefinition outcome, long version, ProposeOutcomeCommand command,
                             Long supersedesVersion, String createdBy, Instant createdAt) {
        this.id = UUID.randomUUID();
        this.outcome = outcome;
        this.version = version;
        this.name = command.name();
        this.description = command.description();
        this.unit = command.unit();
        this.direction = command.direction();
        this.targetValue = command.targetValue();
        this.domainCodes = List.copyOf(command.domainCodes());
        this.classification = command.classification();
        this.ownerFunction = command.ownerFunction();
        this.effectiveFrom = command.effectiveFrom();
        this.personaCodes = List.copyOf(command.personaCodes());
        this.successCriteria = List.copyOf(command.successCriteria());
        this.context = command.context();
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
     * name RS description RS unit RS direction RS target RS domains
     * </pre>
     *
     * <p>Unit, direction and target are all in the basis, and each for the same
     * reason: any of them can be changed to turn a missed target into a met one
     * without touching a single number the runtime reported.
     */
    private String canonicalContent() {
        var base = String.join(FIELD_SEPARATOR,
                name,
                description,
                unit,
                direction.name(),
                // toPlainString, because a target stored as 3E+2 and one stored
                // as 300 are the same commitment and must hash the same.
                targetValue == null ? "" : targetValue.stripTrailingZeros().toPlainString(),
                String.join(",", domainCodes));
        // V167: who it is for, its success criteria and its context are part of what was committed to. Appended only
        // when one is named, so every version written before V167 (and any naming none) hashes exactly as it did.
        var personas = personaCodes == null ? List.<String>of() : personaCodes;
        var criteria = successCriteria == null ? List.<String>of() : successCriteria;
        if (personas.isEmpty() && criteria.isEmpty() && context == null) {
            return base;
        }
        return String.join(FIELD_SEPARATOR, base, String.join(",", personas), String.join("\u001F", criteria),
                context == null ? "" : context);
    }

    public List<String> getPersonaCodes() {
        return personaCodes == null ? List.of() : personaCodes;
    }

    public List<String> getSuccessCriteria() {
        return successCriteria == null ? List.of() : successCriteria;
    }

    public String getContext() {
        return context;
    }

    public boolean hasIntactContent() {
        return contentHash.equals(ContentHash.sha256Hex(canonicalContent()));
    }

    /** Whether a value meets this definition's target, when the question applies. */
    public Optional<Boolean> judge(BigDecimal value) {
        return direction.meetsTarget(value, targetValue);
    }

    void transitionTo(LifecycleState target) {
        if (!state.canTransitionTo(target)) {
            throw new IllegalLifecycleTransitionException(
                    outcome.getPublicId(), version, state, target);
        }
        this.state = target;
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

    public OutcomeDefinition getOutcome() {
        return outcome;
    }

    public long getVersion() {
        return version;
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }

    public String getUnit() {
        return unit;
    }

    public OutcomeDirection getDirection() {
        return direction;
    }

    public BigDecimal getTargetValue() {
        return targetValue;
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
