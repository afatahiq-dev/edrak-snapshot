package com.isc.edrak.transaction;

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
 * One immutable wording of a transaction pattern (ADR-070).
 *
 * <p>The governed lifecycle every versioned object has ({@link LifecycleState}):
 * PROPOSED → CONFIRMED / REJECTED; a confirmed wording is SUPERSEDED by the
 * next confirmed one. One CONFIRMED and at most one PROPOSED version per
 * pattern at a time. Who decides is a person holding validate authority over
 * every one of its domains, never an agent.
 */
@Entity
@Table(name = "transaction_pattern_version")
public class TransactionPatternVersion {

    /** See {@code KnowledgeVersion} for why the separator is what it is. */
    private static final String FIELD_SEPARATOR = "\u001E";

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "pattern_id", nullable = false, updatable = false)
    private TransactionPattern pattern;

    @Column(name = "version", nullable = false, updatable = false)
    private long version;

    @Column(name = "name", nullable = false, updatable = false)
    private String name;

    @Column(name = "summary", nullable = false, updatable = false)
    private String summary;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "domain_codes", nullable = false, updatable = false)
    private List<String> domainCodes;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "parties", nullable = false, updatable = false)
    private List<Map<String, Object>> parties;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "exchanges", nullable = false, updatable = false)
    private List<Map<String, Object>> exchanges;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "steps", nullable = false, updatable = false)
    private List<Map<String, Object>> steps;

    @Column(name = "money_flow", updatable = false)
    private String moneyFlow;

    @Column(name = "settlement", updatable = false)
    private String settlement;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "trust_rules", nullable = false, updatable = false)
    private List<String> trustRules;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "dispute_rules", nullable = false, updatable = false)
    private List<String> disputeRules;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "risk_carriers", nullable = false, updatable = false)
    private List<Map<String, Object>> riskCarriers;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "seen_in", nullable = false, updatable = false)
    private List<String> seenIn;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "experience_refs", nullable = false, updatable = false)
    private List<String> experienceRefs;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "service_refs", nullable = false, updatable = false)
    private List<String> serviceRefs;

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
    private TransactionOrigin origin;

    @Column(name = "origin_ref", length = 128, updatable = false)
    private String originRef;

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

    protected TransactionPatternVersion() {
    }

    TransactionPatternVersion(TransactionPattern pattern, long version, Long supersedesVersion,
                              ProposeTransactionPatternCommand c, TransactionOrigin origin, BigDecimal confidence,
                              String proposedBy, Instant proposedAt) {
        this.id = UUID.randomUUID();
        this.pattern = pattern;
        this.version = version;
        this.supersedesVersion = supersedesVersion;
        this.name = c.name();
        this.summary = c.summary();
        this.domainCodes = List.copyOf(c.domainCodes());
        this.parties = c.parties().stream().map(TransactionShape::json).toList();
        this.exchanges = c.exchanges().stream().map(TransactionShape::json).toList();
        this.steps = c.steps().stream().map(TransactionShape::json).toList();
        this.moneyFlow = c.moneyFlow();
        this.settlement = c.settlement();
        this.trustRules = List.copyOf(c.trustRules());
        this.disputeRules = List.copyOf(c.disputeRules());
        this.riskCarriers = c.riskCarriers().stream().map(TransactionShape::json).toList();
        this.seenIn = List.copyOf(c.seenIn());
        this.experienceRefs = List.copyOf(c.experienceRefs());
        this.serviceRefs = List.copyOf(c.serviceRefs());
        this.evidence = c.evidence().json();
        this.classification = c.classification();
        this.origin = origin;
        this.originRef = c.originRef();
        this.externalRef = origin == TransactionOrigin.EXTERNAL_AGENT ? c.externalRef() : null;
        this.confidence = confidence;
        this.proposedBy = proposedBy;
        this.proposedAt = proposedAt;
        this.state = LifecycleState.PROPOSED;
        this.contentHash = ContentHash.sha256Hex(canonicalContent());
    }

    /**
     * The exact text the content hash covers: the identity's domain, then every
     * content field in declaration order, lists joined by {@code ","} and the
     * structured parts in their stored JSON shape. Evidence and origin are not
     * content: the same pattern said twice is one pattern.
     */
    String canonicalContent() {
        return canonicalContent(pattern.getDomainCode(), name, summary, domainCodes, parties, exchanges, steps,
                moneyFlow, settlement, trustRules, disputeRules, riskCarriers, seenIn, experienceRefs, serviceRefs);
    }

    static String canonicalContent(String domain, ProposeTransactionPatternCommand c) {
        return canonicalContent(domain, c.name(), c.summary(), c.domainCodes(),
                c.parties().stream().map(TransactionShape::json).toList(),
                c.exchanges().stream().map(TransactionShape::json).toList(),
                c.steps().stream().map(TransactionShape::json).toList(), c.moneyFlow(), c.settlement(),
                c.trustRules(), c.disputeRules(), c.riskCarriers().stream().map(TransactionShape::json).toList(),
                c.seenIn(), c.experienceRefs(), c.serviceRefs());
    }

    private static String canonicalContent(String domain, String name, String summary, List<String> domainCodes,
                                           List<Map<String, Object>> parties, List<Map<String, Object>> exchanges,
                                           List<Map<String, Object>> steps, String moneyFlow, String settlement,
                                           List<String> trustRules, List<String> disputeRules,
                                           List<Map<String, Object>> riskCarriers, List<String> seenIn,
                                           List<String> experienceRefs, List<String> serviceRefs) {
        return String.join(FIELD_SEPARATOR, domain, name, summary, String.join(",", domainCodes),
                String.valueOf(parties), String.valueOf(exchanges), String.valueOf(steps),
                moneyFlow == null ? "" : moneyFlow, settlement == null ? "" : settlement,
                String.join(",", trustRules), String.join(",", disputeRules), String.valueOf(riskCarriers),
                String.join(",", seenIn), String.join(",", experienceRefs), String.join(",", serviceRefs));
    }

    void transitionTo(LifecycleState target) {
        if (!state.canTransitionTo(target)) {
            throw new IllegalLifecycleTransitionException(pattern.getPublicId(), version, state, target);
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

    public TransactionPattern getPattern() {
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

    public List<String> getDomainCodes() {
        return domainCodes;
    }

    public List<TransactionShape.Party> getParties() {
        return TransactionShape.parties(parties);
    }

    public List<TransactionShape.Exchange> getExchanges() {
        return TransactionShape.exchanges(exchanges);
    }

    public List<TransactionShape.Step> getSteps() {
        return TransactionShape.steps(steps);
    }

    public String getMoneyFlow() {
        return moneyFlow;
    }

    public String getSettlement() {
        return settlement;
    }

    public List<String> getTrustRules() {
        return trustRules;
    }

    public List<String> getDisputeRules() {
        return disputeRules;
    }

    public List<TransactionShape.RiskCarrier> getRiskCarriers() {
        return TransactionShape.riskCarriers(riskCarriers);
    }

    public List<String> getSeenIn() {
        return seenIn;
    }

    public List<String> getExperienceRefs() {
        return experienceRefs;
    }

    public List<String> getServiceRefs() {
        return serviceRefs;
    }

    public TransactionEvidence getEvidence() {
        return TransactionEvidence.from(evidence);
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

    public TransactionOrigin getOrigin() {
        return origin;
    }

    public String getOriginRef() {
        return originRef;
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
            withdrawal = com.isc.edrak.withdrawal.Withdrawal.of(com.isc.edrak.withdrawal.ProposalKind.TRANSACTION_PATTERN,
                    pattern.getPublicId(), version);
        }
        return withdrawal;
    }
}
