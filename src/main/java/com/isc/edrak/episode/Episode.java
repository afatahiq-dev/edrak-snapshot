package com.isc.edrak.episode;

import com.isc.edrak.common.Classification;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * One observed execution of one exact version (specification section 6.1:
 * "Observed deployment/execution against exact experience/assembly version").
 *
 * <p>An episode is governed differently from everything else here, and the
 * difference is deliberate. Knowledge, experiences, assemblies and learnings
 * are claims about the enterprise, so they are proposed and confirmed. An
 * episode is an observation — it happened, at a time, to someone — and asking a
 * validator to confirm it would be asking them to attest to a fact they were
 * not present for. So it is recorded as stated, attributed to whoever stated
 * it, and immutable afterwards.
 *
 * <p>That places the weight on attribution rather than approval. Every field is
 * {@code updatable = false}: an episode that could be edited after a learning
 * cited it would let the evidence change under the claim.
 *
 * <p>{@code updatable = false} is an instruction to Hibernate, not a property of
 * the data — it says nothing to a bulk JPQL update, a native query or a psql
 * session. Migration V015 puts the guarantee in the database, where it holds for
 * whoever has the connection rather than for whoever remembered to come through
 * this class (CC-7, ADR-021).
 *
 * <p>Both versions are recorded rather than the identities. An episode against
 * "merchant onboarding" would be worthless the moment the experience was
 * redesigned — the evidence would appear to describe a composition that never
 * ran.
 */
@Entity
@Table(name = "episode")
public class Episode {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "public_id", nullable = false, length = 32, updatable = false)
    private String publicId;

    @Column(name = "experience_id", nullable = false, updatable = false)
    private UUID experienceId;

    @Column(name = "experience_version", nullable = false, updatable = false)
    private long experienceVersion;

    @Column(name = "assembly_version_id", updatable = false)
    private UUID assemblyVersionId;

    @Column(name = "assembly_version", updatable = false)
    private Long assemblyVersion;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32, updatable = false)
    private EpisodeStatus status;

    @Column(name = "environment", nullable = false, length = 64, updatable = false)
    private String environment;

    /**
     * The step the run reached when it did not finish. This is what turns
     * "people abandon onboarding" into "people abandon it at business
     * verification" — the difference between a complaint and a lead.
     */
    @Column(name = "terminal_step", length = 64, updatable = false)
    private String terminalStep;

    @Column(name = "started_at", nullable = false, updatable = false)
    private Instant startedAt;

    @Column(name = "ended_at", updatable = false)
    private Instant endedAt;

    /** The runtime's own id, so an episode can be reconciled with its logs. */
    @Column(name = "external_reference", length = 160, updatable = false)
    private String externalReference;

    @Column(name = "notes", updatable = false)
    private String notes;

    @Enumerated(EnumType.STRING)
    @Column(name = "classification", nullable = false, length = 32, updatable = false)
    private Classification classification;

    @Column(name = "correlation_id", length = 64, updatable = false)
    private String correlationId;

    @Column(name = "recorded_by", nullable = false, length = 160, updatable = false)
    private String recordedBy;

    @Column(name = "recorded_at", nullable = false, updatable = false)
    private Instant recordedAt;

    /**
     * Persist and merge, but no {@code REMOVE} and no {@code orphanRemoval}
     * (CC-7).
     *
     * <p>It was {@code CascadeType.ALL} with {@code orphanRemoval = true},
     * which gave the aggregate a delete path for its own evidence: dropping a
     * measurement from this collection issued a DELETE, and a learning citing
     * the episode would have found the numbers behind it changed. The database
     * refuses that now (V015), but an object model that offers an operation the
     * database will reject is a model that misdescribes itself.
     *
     * <p>Merge has to stay. The id is assigned in the constructor rather than
     * generated, so Spring Data sees a non-null id, treats the episode as
     * detached and calls {@code merge} rather than {@code persist} — and
     * without the cascade the measurements are never written at all. It opens
     * no mutation path: every column is {@code updatable = false}, so a merge
     * of an unchanged episode emits nothing, and V015 refuses an UPDATE in any
     * case.
     */
    @OneToMany(mappedBy = "episode",
            cascade = {CascadeType.PERSIST, CascadeType.MERGE}, fetch = FetchType.LAZY)
    private Set<OutcomeMeasurement> measurements = new LinkedHashSet<>();

    protected Episode() {
    }

    Episode(String publicId, UUID experienceId, long experienceVersion, UUID assemblyVersionId,
            Long assemblyVersion, RecordEpisodeCommand command, String recordedBy,
            String correlationId, Instant recordedAt) {
        this.id = UUID.randomUUID();
        this.publicId = publicId;
        this.experienceId = experienceId;
        this.experienceVersion = experienceVersion;
        this.assemblyVersionId = assemblyVersionId;
        this.assemblyVersion = assemblyVersion;
        this.status = command.status();
        this.environment = command.environment();
        this.terminalStep = command.terminalStep();
        this.startedAt = command.startedAt();
        this.endedAt = command.endedAt();
        this.externalReference = command.externalReference();
        this.notes = command.notes();
        this.classification = command.classification();
        this.correlationId = correlationId;
        this.recordedBy = recordedBy;
        this.recordedAt = recordedAt;
    }

    void addMeasurement(OutcomeMeasurement measurement) {
        measurements.add(measurement);
    }

    /** How long the run took, when it ended. */
    public java.util.Optional<java.time.Duration> duration() {
        return endedAt == null
                ? java.util.Optional.empty()
                : java.util.Optional.of(java.time.Duration.between(startedAt, endedAt));
    }

    public UUID getId() {
        return id;
    }

    public String getPublicId() {
        return publicId;
    }

    public UUID getExperienceId() {
        return experienceId;
    }

    public long getExperienceVersion() {
        return experienceVersion;
    }

    public UUID getAssemblyVersionId() {
        return assemblyVersionId;
    }

    public Long getAssemblyVersion() {
        return assemblyVersion;
    }

    public EpisodeStatus getStatus() {
        return status;
    }

    public String getEnvironment() {
        return environment;
    }

    public String getTerminalStep() {
        return terminalStep;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public Instant getEndedAt() {
        return endedAt;
    }

    public String getExternalReference() {
        return externalReference;
    }

    public String getNotes() {
        return notes;
    }

    public Classification getClassification() {
        return classification;
    }

    public String getCorrelationId() {
        return correlationId;
    }

    public String getRecordedBy() {
        return recordedBy;
    }

    public Instant getRecordedAt() {
        return recordedAt;
    }

    /** Ordered by metric so two episodes read the same way side by side. */
    public List<OutcomeMeasurement> getMeasurements() {
        return measurements.stream()
                .sorted(java.util.Comparator.comparing(OutcomeMeasurement::getMetricCode))
                .toList();
    }
}
