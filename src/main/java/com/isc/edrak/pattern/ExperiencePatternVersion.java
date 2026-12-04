package com.isc.edrak.pattern;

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
 * One immutable version of a reusable experience pattern (section 12).
 *
 * <p>A pattern is the shape an experience takes once it has been seen often
 * enough to be worth naming — "progressive trust onboarding" — together with
 * the conditions under which reaching for it is right. It exists as its own
 * object because section 13's "Assemble Before Build" is otherwise
 * unanswerable: an agent asked to prefer proven compositions needs somewhere to
 * look them up.
 *
 * <p>{@code applicability} is what keeps a pattern honest. A pattern recorded
 * without the conditions it suits becomes a default that gets applied where it
 * does not fit, which is worse than having no pattern at all.
 */
@Entity
@Table(name = "experience_pattern_version")
public class ExperiencePatternVersion {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "pattern_id", nullable = false, updatable = false)
    private ExperiencePattern pattern;

    @Column(name = "version", nullable = false, updatable = false)
    private long version;

    @Column(name = "name", nullable = false, length = 256, updatable = false)
    private String name;

    @Column(name = "summary", nullable = false, updatable = false)
    private String summary;

    /** When this pattern is the right one to reach for, and when it is not. */
    @Column(name = "applicability", updatable = false)
    private String applicability;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "capability_refs", nullable = false, updatable = false)
    private List<String> capabilityRefs;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "principle_codes", nullable = false, updatable = false)
    private List<String> principleCodes;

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

    protected ExperiencePatternVersion() {
    }

    ExperiencePatternVersion(ExperiencePattern pattern, long version,
                             ProposePatternCommand command, Long supersedesVersion,
                             String createdBy, Instant createdAt) {
        this.id = UUID.randomUUID();
        this.pattern = pattern;
        this.version = version;
        this.name = command.name();
        this.summary = command.summary();
        this.applicability = command.applicability();
        this.capabilityRefs = List.copyOf(command.capabilityRefs());
        this.principleCodes = List.copyOf(command.principleCodes());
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

    private String canonicalContent() {
        return String.join(FIELD_SEPARATOR,
                name,
                summary,
                applicability == null ? "" : applicability,
                String.join(",", capabilityRefs),
                String.join(",", principleCodes),
                String.join(",", domainCodes));
    }

    public boolean hasIntactContent() {
        return contentHash.equals(ContentHash.sha256Hex(canonicalContent()));
    }

    void transitionTo(LifecycleState target) {
        if (!state.canTransitionTo(target)) {
            throw new IllegalLifecycleTransitionException(
                    pattern.getPublicId(), version, state, target);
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

    public ExperiencePattern getPattern() {
        return pattern;
    }

    public long getVersion() {
        return version;
    }

    public String getName() {
        return name;
    }

    public String getSummary() {
        return summary;
    }

    public String getApplicability() {
        return applicability;
    }

    public List<String> getCapabilityRefs() {
        return capabilityRefs;
    }

    public List<String> getPrincipleCodes() {
        return principleCodes;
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
