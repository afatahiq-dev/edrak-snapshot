package com.isc.edrak.governance;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * An authority decision against one knowledge version. Append-only: a decision
 * is never edited, a later decision supersedes it (section 6.4).
 */
@Entity
@Table(name = "validation_record")
public class ValidationRecord {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "canonical_object_id", nullable = false, updatable = false)
    private UUID canonicalObjectId;

    /**
     * What the id refers to — a knowledge version, an experience version, a
     * pattern, a Constitution principle or a decision.
     *
     * <p>Section 6.1 describes this table as the enterprise's record of
     * approve, reject and supersede decisions, not knowledge's record of them.
     * Every governed object passes the same authority gate, and splitting their
     * decisions across four tables would give four partial answers to "who
     * approved this, and why".
     */
    @Column(name = "object_type", nullable = false, length = 32, updatable = false)
    private String objectType;

    @Enumerated(EnumType.STRING)
    @Column(name = "decision", nullable = false, length = 32, updatable = false)
    private ValidationDecision decision;

    @Column(name = "reason", updatable = false)
    private String reason;

    @Column(name = "decided_by", nullable = false, length = 160, updatable = false)
    private String decidedBy;

    @Column(name = "decided_by_function", length = 64, updatable = false)
    private String decidedByFunction;

    @Column(name = "decided_authority", updatable = false)
    private Integer decidedAuthority;

    @Column(name = "decided_at", nullable = false, updatable = false)
    private Instant decidedAt;

    @Column(name = "correlation_id", length = 64, updatable = false)
    private String correlationId;

    /**
     * The standing rule a confirmation was made under ({@code RUL-######## vN}, ADR-075), the person who confirmed
     * that rule and the day they did. Null when a person decided directly.
     */
    @Column(name = "under_rule_ref", length = 48, updatable = false)
    private String underRuleRef;

    @Column(name = "rule_approved_by", length = 160, updatable = false)
    private String ruleApprovedBy;

    @Column(name = "rule_approved_on", updatable = false)
    private java.time.LocalDate ruleApprovedOn;

    protected ValidationRecord() {
    }

    public ValidationRecord(UUID canonicalObjectId, String objectType,
                            ValidationDecision decision, String reason,
                            String decidedBy, String decidedByFunction, Integer decidedAuthority,
                            Instant decidedAt, String correlationId) {
        this.id = UUID.randomUUID();
        this.canonicalObjectId = canonicalObjectId;
        this.objectType = objectType;
        this.decision = decision;
        this.reason = reason;
        this.decidedBy = decidedBy;
        this.decidedByFunction = decidedByFunction;
        this.decidedAuthority = decidedAuthority;
        this.decidedAt = decidedAt;
        this.correlationId = correlationId;
    }

    /** A decision EdrakQi took under a confirmed standing rule, in the name of the person who confirmed it. */
    public ValidationRecord(UUID canonicalObjectId, String objectType,
                            ValidationDecision decision, String reason,
                            String decidedBy, String decidedByFunction, Integer decidedAuthority,
                            Instant decidedAt, String correlationId,
                            String underRuleRef, String ruleApprovedBy, java.time.LocalDate ruleApprovedOn) {
        this(canonicalObjectId, objectType, decision, reason, decidedBy, decidedByFunction, decidedAuthority,
                decidedAt, correlationId);
        this.underRuleRef = underRuleRef;
        this.ruleApprovedBy = ruleApprovedBy;
        this.ruleApprovedOn = ruleApprovedOn;
    }

    public UUID getId() {
        return id;
    }

    public UUID getCanonicalObjectId() {
        return canonicalObjectId;
    }

    public String getObjectType() {
        return objectType;
    }

    public ValidationDecision getDecision() {
        return decision;
    }

    public String getReason() {
        return reason;
    }

    public String getDecidedBy() {
        return decidedBy;
    }

    public String getDecidedByFunction() {
        return decidedByFunction;
    }

    public Integer getDecidedAuthority() {
        return decidedAuthority;
    }

    public Instant getDecidedAt() {
        return decidedAt;
    }

    public String getCorrelationId() {
        return correlationId;
    }

    public String getUnderRuleRef() {
        return underRuleRef;
    }

    public String getRuleApprovedBy() {
        return ruleApprovedBy;
    }

    public java.time.LocalDate getRuleApprovedOn() {
        return ruleApprovedOn;
    }

    /**
     * ADR-095 §2: a confirm or a reject is announced as it is saved, so its evidence can be recorded once it commits
     * ({@code governance.evidence.DecisionEvidenceRecorder}). Published by Spring Data on {@code save}, in the deciding
     * transaction, and heard only after it commits: a decision that rolled back records nothing. Supersede, archive
     * and withdraw are not decisions on a proposal and announce nothing.
     */
    @org.springframework.data.domain.DomainEvents
    java.util.Collection<DecisionTaken> decisionTaken() {
        if (decision != ValidationDecision.APPROVE && decision != ValidationDecision.REJECT) {
            return java.util.List.of();
        }
        return java.util.List.of(new DecisionTaken(id, canonicalObjectId, objectType, decision, reason, decidedBy,
                decidedAt, correlationId, underRuleRef));
    }
}
