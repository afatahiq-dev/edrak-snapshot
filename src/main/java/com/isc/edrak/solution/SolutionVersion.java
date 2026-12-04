package com.isc.edrak.solution;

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
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One immutable wording of a solution (ADR-071).
 *
 * <p>The governed lifecycle every versioned object has ({@link LifecycleState}):
 * PROPOSED → CONFIRMED / REJECTED; a confirmed wording is SUPERSEDED by the
 * next confirmed one. One CONFIRMED and at most one PROPOSED version per
 * solution at a time. Who decides is a person holding validate authority over
 * the pain's area, never an agent.
 */
@Entity
@Table(name = "solution_version")
public class SolutionVersion {

    /** See {@code KnowledgeVersion} for why the separator is what it is. */
    private static final String FIELD_SEPARATOR = "\u001E";

    /**
     * What the register resolved before writing: the pain and experience as
     * public ids, the pain's area, and the classification (the pain's unless
     * raised).
     */
    record Resolved(String painRef, String experienceRef, String domainCode, Classification classification) {
    }

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "solution_id", nullable = false, updatable = false)
    private Solution solution;

    @Column(name = "version", nullable = false, updatable = false)
    private long version;

    @Column(name = "pain_ref", nullable = false, length = 32, updatable = false)
    private String painRef;

    @Column(name = "experience_ref", length = 32, updatable = false)
    private String experienceRef;

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, length = 32, updatable = false)
    private SolutionKind kind;

    @Column(name = "title", nullable = false, updatable = false)
    private String title;

    @Column(name = "summary", nullable = false, updatable = false)
    private String summary;

    @Column(name = "how_it_removes_the_pain", nullable = false, updatable = false)
    private String howItRemovesThePain;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "steps", nullable = false, updatable = false)
    private List<String> steps;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "capability_refs", nullable = false, updatable = false)
    private List<String> capabilityRefs;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "service_refs", nullable = false, updatable = false)
    private List<String> serviceRefs;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "transaction_pattern_refs", nullable = false, updatable = false)
    private List<String> transactionPatternRefs;

    @Column(name = "expected_outcome", updatable = false)
    private String expectedOutcome;

    @Column(name = "proposed_for", updatable = false)
    private String proposedFor;

    @Column(name = "domain_code", nullable = false, length = 64, updatable = false)
    private String domainCode;

    @Column(name = "session_ref", length = 32, updatable = false)
    private String sessionRef;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "evidence", nullable = false, updatable = false)
    private Map<String, Object> evidence;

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
    private SolutionOrigin origin;

    @Column(name = "confidence", updatable = false)
    private BigDecimal confidence;

    @Column(name = "external_ref", length = 32, updatable = false)
    private String externalRef;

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

    protected SolutionVersion() {
    }

    SolutionVersion(Solution solution, long version, Long supersedesVersion, ProposeSolutionCommand c,
                    Resolved resolved, SolutionOrigin origin, BigDecimal confidence, String proposedBy,
                    Instant proposedAt) {
        this.id = UUID.randomUUID();
        this.solution = solution;
        this.version = version;
        this.supersedesVersion = supersedesVersion;
        this.painRef = resolved.painRef();
        this.experienceRef = resolved.experienceRef();
        this.kind = c.kind();
        this.title = c.title();
        this.summary = c.summary();
        this.howItRemovesThePain = c.howItRemovesThePain();
        this.steps = List.copyOf(c.steps());
        this.capabilityRefs = List.copyOf(c.capabilityRefs());
        this.serviceRefs = List.copyOf(c.serviceRefs());
        this.transactionPatternRefs = List.copyOf(c.transactionPatternRefs());
        this.expectedOutcome = c.expectedOutcome();
        this.proposedFor = c.proposedFor();
        this.domainCode = resolved.domainCode();
        this.sessionRef = c.sessionId();
        this.evidence = c.evidence().json();
        this.classification = resolved.classification();
        this.origin = origin;
        this.externalRef = origin == SolutionOrigin.EXTERNAL_AGENT ? c.externalRef() : null;
        this.confidence = confidence;
        this.proposedBy = proposedBy;
        this.proposedAt = proposedAt;
        this.state = LifecycleState.PROPOSED;
        this.contentHash = ContentHash.sha256Hex(canonicalContent());
    }

    /**
     * The exact text the content hash covers: every content field in
     * declaration order, lists joined by {@code ","}. Evidence, session and
     * origin are not content: the same solution said twice is one solution.
     */
    String canonicalContent() {
        return canonicalContent(painRef, experienceRef, kind, title, summary, howItRemovesThePain, steps,
                capabilityRefs, serviceRefs, transactionPatternRefs, expectedOutcome, proposedFor);
    }

    static String canonicalContent(ProposeSolutionCommand c, Resolved r) {
        return canonicalContent(r.painRef(), r.experienceRef(), c.kind(), c.title(), c.summary(),
                c.howItRemovesThePain(), c.steps(), c.capabilityRefs(), c.serviceRefs(), c.transactionPatternRefs(),
                c.expectedOutcome(), c.proposedFor());
    }

    private static String canonicalContent(String painRef, String experienceRef, SolutionKind kind, String title,
                                           String summary, String how, List<String> steps,
                                           List<String> capabilityRefs, List<String> serviceRefs,
                                           List<String> transactionPatternRefs, String expectedOutcome,
                                           String proposedFor) {
        return String.join(FIELD_SEPARATOR, painRef, experienceRef == null ? "" : experienceRef, kind.name(), title,
                summary, how, String.join(",", steps), String.join(",", capabilityRefs),
                String.join(",", serviceRefs), String.join(",", transactionPatternRefs),
                expectedOutcome == null ? "" : expectedOutcome, proposedFor == null ? "" : proposedFor);
    }

    void transitionTo(LifecycleState target) {
        if (!state.canTransitionTo(target)) {
            throw new IllegalLifecycleTransitionException(solution.getPublicId(), version, state, target);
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

    public Solution getSolution() {
        return solution;
    }

    public long getVersion() {
        return version;
    }

    public String getPainRef() {
        return painRef;
    }

    public String getExperienceRef() {
        return experienceRef;
    }

    public SolutionKind getKind() {
        return kind;
    }

    public String getTitle() {
        return title;
    }

    public String getSummary() {
        return summary;
    }

    public String getHowItRemovesThePain() {
        return howItRemovesThePain;
    }

    public List<String> getSteps() {
        return steps;
    }

    public List<String> getCapabilityRefs() {
        return capabilityRefs;
    }

    public List<String> getServiceRefs() {
        return serviceRefs;
    }

    public List<String> getTransactionPatternRefs() {
        return transactionPatternRefs;
    }

    public String getExpectedOutcome() {
        return expectedOutcome;
    }

    public String getProposedFor() {
        return proposedFor;
    }

    public String getDomainCode() {
        return domainCode;
    }

    public String getSessionRef() {
        return sessionRef;
    }

    public SolutionEvidence getEvidence() {
        return SolutionEvidence.from(evidence);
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

    public SolutionOrigin getOrigin() {
        return origin;
    }

    public BigDecimal getConfidence() {
        return confidence;
    }

    public String getExternalRef() {
        return externalRef;
    }

    /** Who withdrew this version and on what words (ADR-081); null unless it is WITHDRAWN. */
    public com.isc.edrak.withdrawal.Withdrawal getWithdrawal() {
        if (state != LifecycleState.WITHDRAWN) {
            return null;
        }
        if (withdrawal == null) {
            withdrawal = com.isc.edrak.withdrawal.Withdrawal.of(com.isc.edrak.withdrawal.ProposalKind.SOLUTION,
                    solution.getPublicId(), version);
        }
        return withdrawal;
    }
}
