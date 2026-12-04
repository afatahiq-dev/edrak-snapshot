package com.isc.edrak.experience;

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
 * One immutable version of an experience (specification section 12).
 *
 * <p>The fields are section 12's table. They are columns rather than a
 * free-text description because each one is a question an agent has to be able
 * to ask: what is this experience for, who is it for, what starts it, what must
 * already be true, what should the person walk away with, what does the
 * business get, which Constitution principles apply, how much deliberate effort
 * is it allowed to cost, which capabilities compose it, and which policies
 * govern it. A prose paragraph holds all of that and answers none of it.
 *
 * <p>Two of section 12's fields are deliberately absent. The assembly graph is
 * the EAL of section 14 and arrives at M8; modelling it here as a loose column
 * would create a second, weaker representation of the object that milestone
 * exists to make canonical. Episodes, outcomes and learnings are observed
 * reality rather than intent, and arrive at M10.
 */
@Entity
@Table(name = "experience_version")
public class ExperienceVersion {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "experience_id", nullable = false, updatable = false)
    private Experience experience;

    @Column(name = "version", nullable = false, updatable = false)
    private long version;

    @Column(name = "name", nullable = false, length = 256, updatable = false)
    private String name;

    /** Section 12: the outcome-oriented purpose. Not a feature list. */
    @Column(name = "intent", nullable = false, updatable = false)
    private String intent;

    @Column(name = "trigger_description", updatable = false)
    private String trigger;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "preconditions", nullable = false, updatable = false)
    private List<String> preconditions;

    /**
     * Section 12's "actors/personas". Held as codes, and projected as Persona
     * nodes: the specification lists Persona among the graph's node labels
     * (section 10.1) but gives it no canonical table (section 6.1), so a persona
     * is identified by the code an experience uses for it, exactly as a domain
     * is.
     */
    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "persona_codes", nullable = false, updatable = false)
    private List<String> personaCodes;

    /** What the person should achieve, understand or feel. */
    @Column(name = "desired_human_outcome", nullable = false, updatable = false)
    private String desiredHumanOutcome;

    @Column(name = "desired_business_outcome", nullable = false, updatable = false)
    private String desiredBusinessOutcome;

    /** Constitution principle codes, e.g. {@code identity-first} (section 13). */
    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "principle_codes", nullable = false, updatable = false)
    private List<String> principleCodes;

    /**
     * Section 12: "expected deliberate actions for dominant intent". The number
     * that turns "Every Click Must Earn Its Existence" from a slogan into
     * something the M9 critic can measure an assembly against. Null means not
     * yet budgeted, which is a different statement from a budget of zero.
     */
    @Column(name = "interaction_budget", updatable = false)
    private Integer interactionBudget;

    /** Capability registry ids (section 15), not Edrak's cached public ids. */
    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "capability_refs", nullable = false, updatable = false)
    private List<String> capabilityRefs;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "pattern_codes", nullable = false, updatable = false)
    private List<String> patternCodes;

    /** Public ids of the governing knowledge: the policies this must honour. */
    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "knowledge_refs", nullable = false, updatable = false)
    private List<String> knowledgeRefs;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "domain_codes", nullable = false, updatable = false)
    private List<String> domainCodes;

    /**
     * What a negotiated version was composed from (V106): the PAIN-, SOL-,
     * SVC- and TXP- behind EdrakQi's draft. References only — readiness reads
     * each record as it stands, so a facet is covered by what a person
     * confirmed, never by what the draft said about it. Empty for a person's
     * version.
     */
    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "record_refs", nullable = false, updatable = false)
    private List<String> recordRefs = List.of();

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

    /**
     * Null for a person's version. Fixed at proposal and never touched by a
     * decision: an adopted suggestion is still an outside agent's suggestion.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "origin", length = 32, updatable = false)
    private ExperienceOrigin origin;

    /** The {@code ENR-} request an external suggestion came from; null for a person's version. */
    @Column(name = "origin_ref", updatable = false)
    private String originRef;

    /** Null for a person's version; 0.5 for an external suggestion, proposed or adopted. */
    @Column(name = "confidence", precision = 5, scale = 4, updatable = false)
    private java.math.BigDecimal confidence;

    @Version
    @Column(name = "record_version", nullable = false)
    private long recordVersion;

    /**
     * Who withdrew this version and on what words (ADR-081), read from
     * {@code proposal_withdrawal} the first time it is asked, and only of a
     * WITHDRAWN version.
     */
    @jakarta.persistence.Transient
    private com.isc.edrak.withdrawal.Withdrawal withdrawal;

    protected ExperienceVersion() {
    }

    ExperienceVersion(Experience experience, long version, ProposeExperienceCommand command,
                      Long supersedesVersion, String createdBy, Instant createdAt) {
        this.id = UUID.randomUUID();
        this.experience = experience;
        this.version = version;
        this.name = command.name();
        this.intent = command.intent();
        this.trigger = command.trigger();
        this.preconditions = List.copyOf(command.preconditions());
        this.personaCodes = List.copyOf(command.personaCodes());
        this.desiredHumanOutcome = command.desiredHumanOutcome();
        this.desiredBusinessOutcome = command.desiredBusinessOutcome();
        this.principleCodes = List.copyOf(command.principleCodes());
        this.interactionBudget = command.interactionBudget();
        this.capabilityRefs = List.copyOf(command.capabilityRefs());
        this.patternCodes = List.copyOf(command.patternCodes());
        this.knowledgeRefs = List.copyOf(command.knowledgeRefs());
        this.domainCodes = List.copyOf(command.domainCodes());
        this.classification = command.classification();
        this.ownerFunction = command.ownerFunction();
        this.effectiveFrom = command.effectiveFrom();
        this.effectiveTo = command.effectiveTo();
        this.supersedesVersion = supersedesVersion;
        this.createdBy = createdBy;
        this.createdAt = createdAt;
        // A proposal is never born authoritative (section 2).
        this.state = LifecycleState.PROPOSED;
        this.authorityLevel = 0;
        this.contentHash = ContentHash.sha256Hex(canonicalContent());
    }

    /**
     * Field separator for the content hash basis: ASCII RECORD SEPARATOR,
     * written as an escape so the basis stays readable in source. See
     * {@code KnowledgeVersion} for why an empty delimiter would make a shift
     * across a field boundary invisible to the check meant to detect it.
     */
    private static final String FIELD_SEPARATOR = "\u001E";

    /**
     * The exact text the content hash covers, in this order:
     *
     * <pre>
     * name RS intent RS trigger RS preconditions RS personas RS humanOutcome
     * RS businessOutcome RS principles RS interactionBudget RS capabilities
     * RS patterns RS knowledgeRefs RS domains [RS recordRefs]
     * </pre>
     *
     * <p>Every field a validator saw when they confirmed the version is in the
     * basis. A field left out could be changed afterwards without disturbing
     * the hash, which would make the integrity check attest to less than it
     * appears to — and the interaction budget is exactly the kind of number
     * someone would be tempted to adjust quietly.
     */
    private String canonicalContent() {
        return String.join(FIELD_SEPARATOR,
                name,
                intent,
                trigger == null ? "" : trigger,
                String.join(",", preconditions),
                String.join(",", personaCodes),
                desiredHumanOutcome,
                desiredBusinessOutcome,
                String.join(",", principleCodes),
                interactionBudget == null ? "" : String.valueOf(interactionBudget),
                String.join(",", capabilityRefs),
                String.join(",", patternCodes),
                String.join(",", knowledgeRefs),
                String.join(",", domainCodes))
                // Only when there are any, so every version hashed before V106 keeps its hash.
                + (recordRefs == null || recordRefs.isEmpty() ? "" : FIELD_SEPARATOR + String.join(",", recordRefs));
    }

    /** Verifies stored content against its recorded hash (section 11, step 10). */
    public boolean hasIntactContent() {
        return contentHash.equals(ContentHash.sha256Hex(canonicalContent()));
    }

    /**
     * Marks a version not yet saved as an external agent's suggestion. Not in
     * the content hash: where a version came from is not what it says, and a
     * hash that moved with it would make an adopted suggestion look altered.
     */
    void suggestedBy(com.isc.edrak.common.ExternalSuggestion suggestion) {
        this.origin = ExperienceOrigin.EXTERNAL_AGENT;
        this.originRef = suggestion.enrichmentRef();
        this.confidence = com.isc.edrak.common.ExternalSuggestion.CONFIDENCE;
    }

    /**
     * Marks a version not yet saved as EdrakQi's composition, agreed in the
     * negotiation named (fix 4, ADR-074). Not in the content hash, as
     * {@link #suggestedBy} is not. No confidence: it is not an outside agent's.
     */
    void negotiatedIn(String negotiationRef) {
        this.origin = ExperienceOrigin.SYSTEM;
        this.originRef = negotiationRef;
        this.confidence = null;
    }

    /**
     * Marks a version not yet saved as EdrakQi's composition from its kernels (ADR-107), with the {@code CPS-} that
     * says what it was made from. Not in the content hash, as {@link #negotiatedIn} is not. No confidence.
     */
    void composedIn(String compositionRef) {
        this.origin = ExperienceOrigin.COMPOSED;
        this.originRef = compositionRef;
        this.confidence = null;
    }

    /**
     * Records, on a version not yet saved, the governed records EdrakQi's
     * draft was composed from (gap 1 of the line's rehearsal). In the content
     * hash: they decide what its readiness reads, and a validator confirms the
     * version with them in view.
     */
    void composedFrom(List<String> refs) {
        this.recordRefs = refs == null ? List.of() : List.copyOf(refs);
        this.contentHash = ContentHash.sha256Hex(canonicalContent());
    }

    void transitionTo(LifecycleState target) {
        if (!state.canTransitionTo(target)) {
            throw new IllegalLifecycleTransitionException(
                    experience.getPublicId(), version, state, target);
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

    /** Whether this version is in force on the given date (section 6.2). */
    public boolean isEffectiveOn(LocalDate date) {
        var startsBy = effectiveFrom == null || !effectiveFrom.isAfter(date);
        var endsAfter = effectiveTo == null || !effectiveTo.isBefore(date);
        return startsBy && endsAfter;
    }

    public UUID getId() {
        return id;
    }

    public Experience getExperience() {
        return experience;
    }

    public long getVersion() {
        return version;
    }

    public String getName() {
        return name;
    }

    public String getIntent() {
        return intent;
    }

    public String getTrigger() {
        return trigger;
    }

    public List<String> getPreconditions() {
        return preconditions;
    }

    public List<String> getPersonaCodes() {
        return personaCodes;
    }

    public String getDesiredHumanOutcome() {
        return desiredHumanOutcome;
    }

    public String getDesiredBusinessOutcome() {
        return desiredBusinessOutcome;
    }

    public List<String> getPrincipleCodes() {
        return principleCodes;
    }

    public Integer getInteractionBudget() {
        return interactionBudget;
    }

    public List<String> getCapabilityRefs() {
        return capabilityRefs;
    }

    public List<String> getPatternCodes() {
        return patternCodes;
    }

    public List<String> getKnowledgeRefs() {
        return knowledgeRefs;
    }

    public List<String> getRecordRefs() {
        return recordRefs == null ? List.of() : recordRefs;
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

    public ExperienceOrigin getOrigin() {
        return origin;
    }

    public String getOriginRef() {
        return originRef;
    }

    public java.math.BigDecimal getConfidence() {
        return confidence;
    }

    /** Who withdrew this version and on what words (ADR-081); null unless it is WITHDRAWN. */
    public com.isc.edrak.withdrawal.Withdrawal getWithdrawal() {
        if (state != LifecycleState.WITHDRAWN) {
            return null;
        }
        if (withdrawal == null) {
            withdrawal = com.isc.edrak.withdrawal.Withdrawal.of(com.isc.edrak.withdrawal.ProposalKind.EXPERIENCE,
                    experience.getPublicId(), version);
        }
        return withdrawal;
    }
}
