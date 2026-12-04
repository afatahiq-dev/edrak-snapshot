package com.isc.edrak.episode;

import com.isc.edrak.outcome.OutcomeDefinition;
import com.isc.edrak.outcome.OutcomeDefinitionVersion;
import com.isc.edrak.outcome.OutcomeDirection;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * One metric from one episode (section 6.1: "metric/result tied to episode").
 *
 * <p>Holds the observation, and a pointer to what it means. Until CC-3 it also
 * carried the metric's unit, direction and target — all supplied by whoever
 * recorded the episode, which made the thing being measured the author of the
 * standard it was judged against, and let two episodes disagree about which way
 * was better for the same metric.
 *
 * <p>What it points at is the definition <em>version</em> in force at the time,
 * pinned exactly as an episode pins the experience version it ran. A target
 * tightened next year does not reclassify last year's evidence as failure, and
 * a learning citing this measurement can still say what meeting the target
 * meant when the run happened.
 *
 * <p>Immutable, like the episode it belongs to. A measurement that could be
 * revised after a learning cited it would let the evidence change under the
 * claim.
 */
@Entity
@Table(name = "outcome_measurement")
public class OutcomeMeasurement {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "episode_id", nullable = false, updatable = false)
    private Episode episode;

    /**
     * Eager, and deliberately: every caller that reads a measurement needs the
     * unit and the direction to say anything about it, and this project has
     * shipped four defects from mapping a response after its transaction
     * closed.
     */
    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "outcome_version_id", nullable = false, updatable = false)
    private OutcomeDefinitionVersion definition;

    /**
     * The identity behind that version. Denormalised for the unique index on
     * (episode, outcome) — Postgres cannot index across a join, and "one
     * measurement per metric per episode" is a rule about the identity, not the
     * version. Set from the same resolved definition, so it cannot diverge.
     */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "outcome_id", nullable = false, updatable = false)
    private OutcomeDefinition outcome;

    @Column(name = "value", nullable = false, precision = 18, scale = 6, updatable = false)
    private BigDecimal value;

    @Column(name = "captured_at", nullable = false, updatable = false)
    private Instant capturedAt;

    protected OutcomeMeasurement() {
    }

    OutcomeMeasurement(Episode episode, RecordEpisodeCommand.Measurement measurement,
                       OutcomeDefinitionVersion definition, Instant capturedAt) {
        this.id = UUID.randomUUID();
        this.episode = episode;
        this.definition = definition;
        this.outcome = definition.getOutcome();
        this.value = measurement.value();
        this.capturedAt = measurement.capturedAt() == null ? capturedAt : measurement.capturedAt();
    }

    /**
     * Whether this met its target, or empty when the question does not apply —
     * no target stated, or an informational metric.
     *
     * <p>Judged against the pinned version, not the current one. That is the
     * whole point of pinning it.
     */
    public Optional<Boolean> meetsTarget() {
        return definition.judge(value);
    }

    public UUID getId() {
        return id;
    }

    public Episode getEpisode() {
        return episode;
    }

    /** The definition version this was judged against. */
    public OutcomeDefinitionVersion getDefinition() {
        return definition;
    }

    public OutcomeDefinition getOutcome() {
        return outcome;
    }

    /** The metric code, which is the definition's identity rather than a copy. */
    public String getMetricCode() {
        return definition.getOutcome().getCode();
    }

    public long getOutcomeDefinitionVersion() {
        return definition.getVersion();
    }

    public String getUnit() {
        return definition.getUnit();
    }

    public OutcomeDirection getDirection() {
        return definition.getDirection();
    }

    public BigDecimal getTargetValue() {
        return definition.getTargetValue();
    }

    public BigDecimal getValue() {
        return value;
    }

    public Instant getCapturedAt() {
        return capturedAt;
    }
}
