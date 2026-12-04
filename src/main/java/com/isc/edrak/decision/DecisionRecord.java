package com.isc.edrak.decision;

import com.isc.edrak.common.Classification;
import com.isc.edrak.common.ContentHash;
import com.isc.edrak.governance.IllegalLifecycleTransitionException;
import com.isc.edrak.governance.LifecycleState;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A governed decision record (specification sections 6.1 and 12).
 *
 * <p>Section 13's "Explain and Preserve Trust" requires that important
 * decisions be understandable and traceable. A record naming only the choice
 * satisfies neither: it keeps what was decided and destroys the evidence of
 * what was weighed, which is exactly what a later reader needs in order to know
 * whether the reasoning still holds. {@code alternatives} is therefore part of
 * the record, not an annotation on it.
 *
 * <p>Unversioned, unlike every other canonical object here, and deliberately. A
 * decision is a historical fact — it was taken, on a date, by someone with a
 * reason. Revising it in place would rewrite history; changing one's mind is a
 * new decision that supersedes this one, which is what
 * {@code supersedesDecisionId} records.
 */
@Entity
@Table(name = "decision_record")
public class DecisionRecord {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "public_id", nullable = false, length = 32, updatable = false)
    private String publicId;

    @Column(name = "title", nullable = false, length = 256, updatable = false)
    private String title;

    /** The situation that made a decision necessary. */
    @Column(name = "context", nullable = false, updatable = false)
    private String context;

    /** What was decided. */
    @Column(name = "decision", nullable = false, updatable = false)
    private String decision;

    /** Why this option and not the others. */
    @Column(name = "rationale", nullable = false, updatable = false)
    private String rationale;

    /**
     * What was considered and not chosen, each with the reason it lost. JSON
     * because "why not" has no fixed shape — cost, risk, a policy that
     * forbade it — and forcing one would flatten the part that matters.
     */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "alternatives", nullable = false, updatable = false)
    private List<Map<String, Object>> alternatives;

    /** What this decision commits the enterprise to living with. */
    @Column(name = "consequences", updatable = false)
    private String consequences;

    /**
     * The experience this decision was taken about, when there is one. Nullable
     * because not every architectural choice belongs to a single experience.
     */
    @Column(name = "experience_id", updatable = false)
    private UUID experienceId;

    /** Public ids of the knowledge that supports this decision (section 10.2). */
    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "knowledge_refs", nullable = false, updatable = false)
    private List<String> knowledgeRefs;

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

    @Column(name = "decided_on", updatable = false)
    private LocalDate decidedOn;

    @Column(name = "content_hash", nullable = false, length = 64, updatable = false)
    private String contentHash;

    @Column(name = "supersedes_decision_id", updatable = false)
    private UUID supersedesDecisionId;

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

    protected DecisionRecord() {
    }

    DecisionRecord(String publicId, RecordDecisionCommand command, UUID experienceId,
                   UUID supersedesDecisionId, String createdBy, Instant createdAt) {
        this.id = UUID.randomUUID();
        this.publicId = publicId;
        this.title = command.title();
        this.context = command.context();
        this.decision = command.decision();
        this.rationale = command.rationale();
        this.alternatives = List.copyOf(command.alternatives());
        this.consequences = command.consequences();
        this.experienceId = experienceId;
        this.knowledgeRefs = List.copyOf(command.knowledgeRefs());
        this.domainCodes = List.copyOf(command.domainCodes());
        this.classification = command.classification();
        this.ownerFunction = command.ownerFunction();
        this.decidedOn = command.decidedOn();
        this.supersedesDecisionId = supersedesDecisionId;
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
                title,
                context,
                decision,
                rationale,
                canonicalAlternatives(),
                consequences == null ? "" : consequences,
                String.join(",", knowledgeRefs),
                String.join(",", domainCodes));
    }

    /**
     * The alternatives, rendered so the same content always hashes the same.
     *
     * <p>{@code String.valueOf(alternatives)} would not do. These arrive as
     * JSON and come back from Hibernate as whatever Map implementation the
     * deserialiser chose, whose iteration order is not guaranteed to match the
     * order they went in — so the hash of an unchanged record could differ
     * between the write and the read, and the integrity check of section 11
     * step 10 would report tampering where none happened.
     *
     * <p>Keys are therefore sorted and the rendering is explicit. Nested values
     * fall back to {@code toString}, which is enough for the scalars an
     * alternative actually holds.
     */
    private String canonicalAlternatives() {
        var rendered = new StringBuilder("[");
        for (var alternative : alternatives) {
            if (rendered.length() > 1) {
                rendered.append(',');
            }
            rendered.append('{');
            var keys = new java.util.ArrayList<>(alternative.keySet());
            java.util.Collections.sort(keys);
            for (var index = 0; index < keys.size(); index++) {
                if (index > 0) {
                    rendered.append(',');
                }
                rendered.append(keys.get(index)).append('=')
                        .append(String.valueOf(alternative.get(keys.get(index))));
            }
            rendered.append('}');
        }
        return rendered.append(']').toString();
    }

    public boolean hasIntactContent() {
        return contentHash.equals(ContentHash.sha256Hex(canonicalContent()));
    }

    void transitionTo(LifecycleState target) {
        if (!state.canTransitionTo(target)) {
            throw new IllegalLifecycleTransitionException(publicId, 1L, state, target);
        }
        this.state = target;
    }

    void recordValidation(String validator, int level, Instant at) {
        this.validatedBy = validator;
        this.authorityLevel = level;
        this.validatedAt = at;
    }

    public UUID getId() {
        return id;
    }

    public String getPublicId() {
        return publicId;
    }

    public String getTitle() {
        return title;
    }

    public String getContext() {
        return context;
    }

    public String getDecision() {
        return decision;
    }

    public String getRationale() {
        return rationale;
    }

    public List<Map<String, Object>> getAlternatives() {
        return alternatives;
    }

    public String getConsequences() {
        return consequences;
    }

    public UUID getExperienceId() {
        return experienceId;
    }

    public List<String> getKnowledgeRefs() {
        return knowledgeRefs;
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

    public LocalDate getDecidedOn() {
        return decidedOn;
    }

    public String getContentHash() {
        return contentHash;
    }

    public UUID getSupersedesDecisionId() {
        return supersedesDecisionId;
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
