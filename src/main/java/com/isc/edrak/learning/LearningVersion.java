package com.isc.edrak.learning;

import com.isc.edrak.common.Classification;
import com.isc.edrak.common.ContentHash;
import com.isc.edrak.episode.Episode;
import com.isc.edrak.governance.IllegalLifecycleTransitionException;
import com.isc.edrak.governance.LifecycleState;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinTable;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * One version of something learned, with the evidence for it (section 6.1:
 * "Proposed/confirmed learned knowledge with evidence").
 *
 * <p>The last two words are the constraint that shapes this class. A learning
 * that does not cite the episodes it rests on cannot be checked, cannot be
 * re-examined when more evidence arrives, and is indistinguishable from an
 * opinion someone typed in — which is precisely what section 22 is guarding
 * against when it says "no automatic truth promotion".
 *
 * <p>{@code observation} is separate from {@code statement} deliberately. The
 * observation is what the evidence shows; the statement is what someone
 * concluded from it. Keeping them apart lets a validator judge the inference
 * rather than only the conclusion — and a learning whose observation does not
 * support its statement is the failure this model exists to make visible.
 *
 * <p>Versioned, because a learning is revised as evidence accumulates.
 * "Merchants abandon at business verification" becomes "…when the register is
 * slow", and both should remain readable with the evidence each was drawn from.
 */
@Entity
@Table(name = "learning_version")
public class LearningVersion {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "learning_id", nullable = false, updatable = false)
    private Learning learning;

    @Column(name = "version", nullable = false, updatable = false)
    private long version;

    /** What was learned, as a statement someone can act on. */
    @Column(name = "statement", nullable = false, updatable = false)
    private String statement;

    /** What in the evidence led to it, so the inference can be judged. */
    @Column(name = "observation", nullable = false, updatable = false)
    private String observation;

    /**
     * What to do differently. Nullable on purpose: an observation can be worth
     * keeping without one, and inventing a recommendation would be putting
     * words in the enterprise's mouth.
     */
    @Column(name = "recommendation", updatable = false)
    private String recommendation;

    @Column(name = "experience_version", nullable = false, updatable = false)
    private long experienceVersion;

    @Column(name = "assembly_version_id", updatable = false)
    private UUID assemblyVersionId;

    @Enumerated(EnumType.STRING)
    @Column(name = "origin", nullable = false, length = 32, updatable = false)
    private LearningOrigin origin;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "domain_codes", nullable = false, updatable = false)
    private List<String> domainCodes;

    /**
     * The episodes this rests on. A many-to-many rather than an array of ids,
     * so the database enforces that the evidence exists: evidence that can
     * dangle is not evidence.
     */
    @ManyToMany(fetch = FetchType.LAZY)
    @JoinTable(name = "learning_evidence",
            joinColumns = @JoinColumn(name = "learning_version_id"),
            inverseJoinColumns = @JoinColumn(name = "episode_id"))
    private Set<Episode> evidence = new LinkedHashSet<>();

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

    protected LearningVersion() {
    }

    LearningVersion(Learning learning, long version, ProposeLearningCommand command,
                    long experienceVersion, UUID assemblyVersionId, Set<Episode> evidence,
                    LearningOrigin origin, Long supersedesVersion, String createdBy,
                    Instant createdAt) {
        this.id = UUID.randomUUID();
        this.learning = learning;
        this.version = version;
        this.statement = command.statement();
        this.observation = command.observation();
        this.recommendation = command.recommendation();
        this.experienceVersion = experienceVersion;
        this.assemblyVersionId = assemblyVersionId;
        this.origin = origin;
        this.domainCodes = List.copyOf(command.domainCodes());
        this.evidence = new LinkedHashSet<>(evidence);
        this.classification = command.classification();
        this.ownerFunction = command.ownerFunction();
        this.effectiveFrom = command.effectiveFrom();
        this.supersedesVersion = supersedesVersion;
        this.createdBy = createdBy;
        this.createdAt = createdAt;
        // A learning is never born authoritative, however strong the evidence
        // (section 22: no automatic truth promotion).
        this.state = LifecycleState.PROPOSED;
        this.authorityLevel = 0;
        this.contentHash = ContentHash.sha256Hex(canonicalContent());
    }

    /** See {@code KnowledgeVersion} for why the separator is what it is. */
    private static final String FIELD_SEPARATOR = "\u001E";

    /**
     * The hash covers the claim, its grounds and the evidence it cites.
     *
     * <p>The episode ids are in the basis, sorted so the order they were
     * supplied in cannot change the hash. Leaving them out would let the
     * evidence behind a confirmed learning be swapped without disturbing the
     * integrity check — which is exactly the substitution the check exists to
     * detect.
     */
    private String canonicalContent() {
        return String.join(FIELD_SEPARATOR,
                statement,
                observation,
                recommendation == null ? "" : recommendation,
                String.valueOf(experienceVersion),
                assemblyVersionId == null ? "" : assemblyVersionId.toString(),
                String.join(",", domainCodes),
                evidence.stream().map(episode -> episode.getId().toString()).sorted()
                        .reduce((a, b) -> a + "," + b).orElse(""));
    }

    public boolean hasIntactContent() {
        return contentHash.equals(ContentHash.sha256Hex(canonicalContent()));
    }

    void transitionTo(LifecycleState target) {
        if (!state.canTransitionTo(target)) {
            throw new IllegalLifecycleTransitionException(
                    learning.getPublicId(), version, state, target);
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

    public Learning getLearning() {
        return learning;
    }

    public long getVersion() {
        return version;
    }

    public String getStatement() {
        return statement;
    }

    public String getObservation() {
        return observation;
    }

    public String getRecommendation() {
        return recommendation;
    }

    public long getExperienceVersion() {
        return experienceVersion;
    }

    public UUID getAssemblyVersionId() {
        return assemblyVersionId;
    }

    public LearningOrigin getOrigin() {
        return origin;
    }

    public List<String> getDomainCodes() {
        return domainCodes;
    }

    /** The episodes cited, ordered so two readings agree. */
    public List<Episode> getEvidence() {
        return evidence.stream()
                .sorted(java.util.Comparator.comparing(Episode::getPublicId))
                .toList();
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
