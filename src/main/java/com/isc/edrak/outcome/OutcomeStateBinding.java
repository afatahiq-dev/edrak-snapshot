package com.isc.edrak.outcome;

import com.isc.edrak.governance.IllegalLifecycleTransitionException;
import com.isc.edrak.governance.LifecycleState;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.UUID;

/**
 * What one assembly's word means, where the register alone cannot say.
 *
 * <p>Resolution by word is right most of the time and wrong in two directions.
 * Two systems may legitimately use one word for different things — "approved"
 * in lending is not "approved" in procurement — and one outcome may be worded
 * differently in two places. A resolver that quietly picked a side in either
 * case would be rewriting a governed register by heuristic, which is a defect
 * however often it happened to be right.
 *
 * <p>So this is where it is settled, for one composition: in this assembly,
 * that word is this outcome. It overrides resolution by word, and until
 * someone confirms it, it is a proposal like everything else EdrakQi writes.
 *
 * <p>Held against the assembly rather than the assembly version, because the
 * word's meaning belongs to the composition and not to a draft of it: a new
 * version keeping the word keeps what the word was agreed to mean, and a
 * version that means something else says something else.
 */
@Entity
@Table(name = "outcome_state_binding")
public class OutcomeStateBinding {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "assembly_id", nullable = false, updatable = false)
    private UUID assemblyId;

    /** The word exactly as the EAL document writes it. */
    @Column(name = "outcome", nullable = false, length = 160, updatable = false)
    private String outcome;

    @Column(name = "outcome_state_id", nullable = false, updatable = false)
    private UUID outcomeStateId;

    @Enumerated(EnumType.STRING)
    @Column(name = "basis", nullable = false, length = 32, updatable = false)
    private OutcomeBindingBasis basis;

    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 32)
    private LifecycleState state;

    @Column(name = "reason", updatable = false)
    private String reason;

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

    protected OutcomeStateBinding() {
    }

    OutcomeStateBinding(UUID assemblyId, String outcome, UUID outcomeStateId,
                        OutcomeBindingBasis basis, String reason, String createdBy,
                        Instant createdAt) {
        this.id = UUID.randomUUID();
        this.assemblyId = assemblyId;
        this.outcome = outcome;
        this.outcomeStateId = outcomeStateId;
        this.basis = basis;
        this.reason = reason;
        this.createdBy = createdBy;
        this.createdAt = createdAt;
        this.state = LifecycleState.PROPOSED;
    }

    void transitionTo(LifecycleState target) {
        if (!state.canTransitionTo(target)) {
            throw new IllegalLifecycleTransitionException(
                    outcome, 1L, state, target);
        }
        this.state = target;
    }

    void recordValidation(String validator, Instant at) {
        this.validatedBy = validator;
        this.validatedAt = at;
    }

    public UUID getId() {
        return id;
    }

    public UUID getAssemblyId() {
        return assemblyId;
    }

    public String getOutcome() {
        return outcome;
    }

    public UUID getOutcomeStateId() {
        return outcomeStateId;
    }

    public OutcomeBindingBasis getBasis() {
        return basis;
    }

    public LifecycleState getState() {
        return state;
    }

    public String getReason() {
        return reason;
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
}
