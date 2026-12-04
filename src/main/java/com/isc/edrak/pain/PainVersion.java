package com.isc.edrak.pain;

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
import java.util.List;
import java.util.UUID;

/**
 * One immutable wording of a pain, in the person's words (ISC Ontology v1 §3).
 *
 * <p>The governed lifecycle every versioned object has ({@link LifecycleState}):
 * PROPOSED → CONFIRMED / REJECTED; a confirmed wording is SUPERSEDED by the
 * next confirmed one and ARCHIVED when the pain is archived or merged away. One
 * CONFIRMED and at most one PROPOSED version per pain at a time
 * ({@code ux_pain_confirmed}, {@code ux_pain_proposed}).
 *
 * <p>Who decides is the confirmer of {@code areaCode} —
 * {@code AuthorityService.canValidate(caller, List.of(areaCode))} — and never
 * an agent. A version above the caller's clearance is invisible to them, not
 * forbidden: it reads as not found.
 *
 * <p>The content hash covers the identity and the testimony; see
 * {@link #canonicalContent()}.
 */
@Entity
@Table(name = "pain_version")
public class PainVersion {

    /** See {@code KnowledgeVersion} for why the separator is what it is. */
    private static final String FIELD_SEPARATOR = "\u001E";

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "pain_id", nullable = false, updatable = false)
    private Pain pain;

    @Column(name = "version", nullable = false, updatable = false)
    private long version;

    @Column(name = "statement", nullable = false, updatable = false)
    private String statement;

    @Column(name = "statement_language", nullable = false, length = 16, updatable = false)
    private String statementLanguage;

    @Column(name = "area_code", nullable = false, length = 64, updatable = false)
    private String areaCode;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "persona_codes", nullable = false, updatable = false)
    private List<String> personaCodes;

    @Column(name = "felt_by", updatable = false)
    private String feltBy;

    @Enumerated(EnumType.STRING)
    @Column(name = "classification", nullable = false, length = 32, updatable = false)
    private Classification classification;

    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 32)
    private LifecycleState state;

    @Column(name = "supersedes_version", updatable = false)
    private Long supersedesVersion;

    @Column(name = "content_hash", nullable = false, length = 64, updatable = false)
    private String contentHash;

    @Column(name = "proposed_by", nullable = false, length = 160, updatable = false)
    private String proposedBy;

    @Column(name = "proposed_at", nullable = false, updatable = false)
    private Instant proposedAt;

    @Column(name = "validated_by", length = 160)
    private String validatedBy;

    @Column(name = "validated_at")
    private Instant validatedAt;

    @Column(name = "rejection_reason")
    private String rejectionReason;

    @Enumerated(EnumType.STRING)
    @Column(name = "origin", nullable = false, length = 32, updatable = false)
    private PainOrigin origin;

    @Column(name = "origin_ref", length = 128, updatable = false)
    private String originRef;

    /** Null for a person's words; 0.5 for an external suggestion, proposed or adopted. */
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

    protected PainVersion() {
    }

    PainVersion(Pain pain, long version, ProposePainCommand command, Long supersedesVersion,
                String proposedBy, Instant proposedAt) {
        this.id = UUID.randomUUID();
        this.pain = pain;
        this.version = version;
        this.statement = command.statement();
        this.statementLanguage = command.statementLanguage();
        this.areaCode = command.areaCode();
        this.personaCodes = List.copyOf(command.personaCodes());
        this.feltBy = command.feltBy();
        this.classification = command.classification();
        this.origin = command.origin();
        this.originRef = command.originRef();
        this.supersedesVersion = supersedesVersion;
        this.proposedBy = proposedBy;
        this.proposedAt = proposedAt;
        this.state = LifecycleState.PROPOSED;
        this.contentHash = ContentHash.sha256Hex(canonicalContent());
    }

    /**
     * The exact text the content hash covers, in this order:
     *
     * <pre>
     * statement RS statementLanguage RS areaCode RS personaCodes(",") RS feltBy("" when null)
     * </pre>
     *
     * <p>The seed (V910) computes the same string; change one, change both.
     */
    String canonicalContent() {
        return String.join(FIELD_SEPARATOR,
                statement,
                statementLanguage,
                areaCode,
                String.join(",", personaCodes),
                feltBy == null ? "" : feltBy);
    }

    public boolean hasIntactContent() {
        return contentHash.equals(ContentHash.sha256Hex(canonicalContent()));
    }

    /**
     * Marks a wording not yet saved as an external suggestion's: origin
     * EXTERNAL_AGENT, the {@code ENR-} request, its confidence. Used for the
     * suggestion itself and for every rewording of one, which inherits it
     * whoever proposes it. Outside the hash: where words came from is not
     * what they say.
     */
    void suggestedBy(com.isc.edrak.common.ExternalSuggestion suggestion) {
        this.origin = PainOrigin.EXTERNAL_AGENT;
        this.originRef = suggestion.enrichmentRef();
        this.confidence = com.isc.edrak.common.ExternalSuggestion.CONFIDENCE;
    }

    void transitionTo(LifecycleState target) {
        if (!state.canTransitionTo(target)) {
            throw new IllegalLifecycleTransitionException(pain.getPublicId(), version, state, target);
        }
        this.state = target;
    }

    void recordValidation(String validator, Instant at) {
        this.validatedBy = validator;
        this.validatedAt = at;
    }

    void recordRejection(String validator, Instant at, String reason) {
        transitionTo(LifecycleState.REJECTED);
        recordValidation(validator, at);
        this.rejectionReason = reason;
    }

    public UUID getId() {
        return id;
    }

    public Pain getPain() {
        return pain;
    }

    public long getVersion() {
        return version;
    }

    public String getStatement() {
        return statement;
    }

    public String getStatementLanguage() {
        return statementLanguage;
    }

    public String getAreaCode() {
        return areaCode;
    }

    public List<String> getPersonaCodes() {
        return personaCodes;
    }

    public String getFeltBy() {
        return feltBy;
    }

    public Classification getClassification() {
        return classification;
    }

    public LifecycleState getState() {
        return state;
    }

    public Long getSupersedesVersion() {
        return supersedesVersion;
    }

    public String getContentHash() {
        return contentHash;
    }

    public String getProposedBy() {
        return proposedBy;
    }

    public Instant getProposedAt() {
        return proposedAt;
    }

    public String getValidatedBy() {
        return validatedBy;
    }

    public Instant getValidatedAt() {
        return validatedAt;
    }

    public String getRejectionReason() {
        return rejectionReason;
    }

    public PainOrigin getOrigin() {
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
            withdrawal = com.isc.edrak.withdrawal.Withdrawal.of(com.isc.edrak.withdrawal.ProposalKind.PAIN,
                    pain.getPublicId(), version);
        }
        return withdrawal;
    }
}
