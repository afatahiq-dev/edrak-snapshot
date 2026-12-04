package com.isc.edrak.critic;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.Map;
import java.util.UUID;

/**
 * One thing the critic noticed, with the evidence for it (section 22, M9).
 *
 * <p>M9's acceptance is that violations are flagged "with evidence". A finding
 * naming a principle and nothing else is an accusation; one carrying the step,
 * the outcomes and the numbers is something an author can check, act on, or
 * demonstrate to be wrong — and being refutable is what separates a critic from
 * an oracle.
 */
@Entity
@Table(name = "critique_finding")
public class CritiqueFinding {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "critique_id", nullable = false, updatable = false)
    private Critique critique;

    /** The section 13 principle at issue, by its stable code. */
    @Column(name = "principle_code", nullable = false, length = 64, updatable = false)
    private String principleCode;

    @Column(name = "code", nullable = false, length = 64, updatable = false)
    private String code;

    @Column(name = "severity", nullable = false, length = 16, updatable = false)
    private String severity;

    @Column(name = "step_key", length = 64, updatable = false)
    private String stepKey;

    @Column(name = "message", nullable = false, updatable = false)
    private String message;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "evidence", nullable = false, updatable = false)
    private Map<String, Object> evidence;

    /**
     * Position within the critique, so the order a reader sees is the order the
     * checks produced rather than whatever the database returns.
     */
    @Transient
    private int ordinal;

    protected CritiqueFinding() {
    }

    CritiqueFinding(Critique critique, CritiqueFindingDraft draft, int ordinal) {
        this.id = UUID.randomUUID();
        this.critique = critique;
        this.principleCode = draft.principleCode();
        this.code = draft.code();
        this.severity = draft.severity().name();
        this.stepKey = draft.stepKey();
        this.message = draft.message();
        this.evidence = draft.evidence();
        this.ordinal = ordinal;
    }

    public UUID getId() {
        return id;
    }

    public String getPrincipleCode() {
        return principleCode;
    }

    public String getCode() {
        return code;
    }

    public String getSeverity() {
        return severity;
    }

    public String getStepKey() {
        return stepKey;
    }

    public String getMessage() {
        return message;
    }

    public Map<String, Object> getEvidence() {
        return evidence;
    }

    int getOrdinal() {
        return ordinal;
    }
}
