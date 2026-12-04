package com.isc.edrak.episode;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * What happened at one step of one observed run (V046).
 *
 * <p>An episode says how a run ended and, if it did not finish, the one step
 * it got to. This says what became of each step along the way, so residual
 * friction can be located at a step rather than attributed to a whole
 * experience.
 *
 * <p>It is evidence and only evidence. There is no state to advance, no
 * severity, no cause and nothing to confirm: a row states that a named step of
 * a named assembly version turned out a certain way in a named run. What a
 * cluster of such rows means is somebody else's judgement, later, and this
 * class deliberately anticipates none of their vocabulary.
 *
 * <p>The episode is referenced by id rather than by a mapped association. That
 * is not laziness about modelling — the episode aggregate loads through entity
 * graphs that every read path depends on, and hanging a second collection off
 * it would put step rows into every one of those reads whether the caller
 * wanted them or not. Steps are loaded when asked for.
 *
 * <p>Immutable, like the episode and its measurements. Every column is
 * {@code updatable = false}, which instructs Hibernate; the trigger V046
 * installs is what holds for whoever has the connection (ADR-021).
 */
@Entity
@Table(name = "episode_step")
public class EpisodeStep {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "episode_id", nullable = false, updatable = false)
    private UUID episodeId;

    /**
     * Repeated from the episode because it is half of what identifies the
     * step. The composite foreign key keeps it from differing.
     */
    @Column(name = "assembly_version_id", nullable = false, updatable = false)
    private UUID assemblyVersionId;

    /** The step, as {@code assembly_node} keys it within that version. */
    @Column(name = "node_key", nullable = false, length = 64, updatable = false)
    private String nodeKey;

    @Column(name = "attempt", nullable = false, updatable = false)
    private int attempt;

    @Enumerated(EnumType.STRING)
    @Column(name = "outcome", nullable = false, length = 32, updatable = false)
    private EpisodeStepOutcome outcome;

    @Column(name = "entered_at", updatable = false)
    private Instant enteredAt;

    @Column(name = "exited_at", updatable = false)
    private Instant exitedAt;

    @Column(name = "reason_code", length = 64, updatable = false)
    private String reasonCode;

    @Column(name = "detail", updatable = false)
    private String detail;

    @Column(name = "evidence_ref", length = 160, updatable = false)
    private String evidenceRef;

    @Column(name = "recorded_by", nullable = false, length = 160, updatable = false)
    private String recordedBy;

    @Column(name = "recorded_at", nullable = false, updatable = false)
    private Instant recordedAt;

    protected EpisodeStep() {
    }

    EpisodeStep(Episode episode, RecordEpisodeCommand.Step step, String recordedBy,
                Instant recordedAt) {
        this.id = UUID.randomUUID();
        this.episodeId = episode.getId();
        this.assemblyVersionId = episode.getAssemblyVersionId();
        this.nodeKey = step.nodeKey();
        this.attempt = step.attempt();
        this.outcome = step.outcome();
        this.enteredAt = step.enteredAt();
        this.exitedAt = step.exitedAt();
        this.reasonCode = step.reasonCode();
        this.detail = step.detail();
        this.evidenceRef = step.evidenceRef();
        this.recordedBy = recordedBy;
        this.recordedAt = recordedAt;
    }

    /**
     * How long the step took, when both ends of it were reported.
     *
     * <p>Derived rather than stored, so the number and the timestamps it is
     * drawn from cannot come to disagree.
     */
    public Optional<Duration> duration() {
        return enteredAt == null || exitedAt == null
                ? Optional.empty()
                : Optional.of(Duration.between(enteredAt, exitedAt));
    }

    public UUID getId() {
        return id;
    }

    public UUID getEpisodeId() {
        return episodeId;
    }

    public UUID getAssemblyVersionId() {
        return assemblyVersionId;
    }

    public String getNodeKey() {
        return nodeKey;
    }

    public int getAttempt() {
        return attempt;
    }

    public EpisodeStepOutcome getOutcome() {
        return outcome;
    }

    public Instant getEnteredAt() {
        return enteredAt;
    }

    public Instant getExitedAt() {
        return exitedAt;
    }

    public String getReasonCode() {
        return reasonCode;
    }

    public String getDetail() {
        return detail;
    }

    public String getEvidenceRef() {
        return evidenceRef;
    }

    public String getRecordedBy() {
        return recordedBy;
    }

    public Instant getRecordedAt() {
        return recordedAt;
    }
}
