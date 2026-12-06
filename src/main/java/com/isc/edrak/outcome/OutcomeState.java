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
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A state an experience can bring about, named once for the whole enterprise.
 *
 * <p>This is the identity {@code assembly_node.requires_outcomes} and
 * {@code produces_outcomes} have never had. Inside one assembly those strings
 * already carry the dependency graph — the validator derives the ordering and
 * the cycles from matching them — and across two assemblies they carry nothing,
 * because nothing says that merchant onboarding's {@code identity_verified} and
 * pension enrolment's are one outcome. With an identity behind both, "some
 * experiences are ingredients for others" is computed the same way the step
 * graph is, instead of being drawn by hand and left to drift.
 *
 * <p><b>Not {@link OutcomeDefinition}.</b> That is a metric: a code a runtime
 * reports, with a unit, a direction and a target the enterprise commits to, and
 * a measurement per episode. This is a state: {@code identity_verified} is true
 * or it is not, it has no unit, and a higher one is not better. One answers how
 * well a run went; the other answers what a run leaves behind for the next
 * experience to build on.
 *
 * <p>Governed because it is a claim about the enterprise's own vocabulary. Two
 * teams agreeing their words name one outcome is the agreement that lets a pain
 * met inside a shared ingredient be recorded once rather than five times, and
 * an agreement of that weight is made by a person, not found by comparing
 * strings.
 */
@Entity
@Table(name = "outcome_state")
public class OutcomeState {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "public_id", nullable = false, length = 32, updatable = false)
    private String publicId;

    @Column(name = "code", nullable = false, length = 160, updatable = false)
    private String code;

    @Column(name = "name", nullable = false, updatable = false, length = 256)
    private String name;

    /**
     * What has to be true for this outcome to hold. Required: an outcome named
     * but not described is the one two teams read differently while believing
     * they agree, which is the failure this register exists to prevent.
     */
    @Column(name = "description", nullable = false, updatable = false)
    private String description;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "domain_codes", nullable = false, updatable = false)
    private List<String> domainCodes;

    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 32)
    private LifecycleState state;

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

    protected OutcomeState() {
    }

    OutcomeState(String publicId, RegisterOutcomeStateCommand command, String createdBy,
                 Instant createdAt) {
        this.id = UUID.randomUUID();
        this.publicId = publicId;
        this.code = command.code();
        this.name = command.name();
        this.description = command.description();
        this.domainCodes = List.copyOf(command.domainCodes());
        this.createdBy = createdBy;
        this.createdAt = createdAt;
        this.state = LifecycleState.PROPOSED;
    }

    void transitionTo(LifecycleState target) {
        if (!state.canTransitionTo(target)) {
            throw new IllegalLifecycleTransitionException(publicId, 1L, state, target);
        }
        this.state = target;
    }

    void recordValidation(String validator, Instant at) {
        this.validatedBy = validator;
        this.validatedAt = at;
    }

    /** The word with its spelling taken out; see {@link OutcomeWord}. */
    public String word() {
        return OutcomeWord.normalise(code);
    }

    public UUID getId() {
        return id;
    }

    public String getPublicId() {
        return publicId;
    }

    public String getCode() {
        return code;
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }

    public List<String> getDomainCodes() {
        return domainCodes;
    }

    public LifecycleState getState() {
        return state;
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
