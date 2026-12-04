package com.isc.edrak.ingestion;

import com.isc.edrak.common.Classification;
import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.source.SourceArtifact;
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
import java.util.Set;
import java.util.UUID;

/**
 * One run of the ingestion pipeline over one uploaded document
 * (specification section 8).
 *
 * <p>The job is the audit surface for ingestion: it records what arrived, what
 * it was found to be, how far the pipeline got and why it stopped. A reviewer
 * looking at a proposal months later reaches the document through this record.
 */
@Entity
@Table(name = "ingestion_job")
public class IngestionJob {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "public_id", nullable = false, length = 32, updatable = false)
    private String publicId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "source_artifact_id")
    private SourceArtifact sourceArtifact;

    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 32)
    private IngestionState state;

    @Column(name = "original_filename", nullable = false, length = 512, updatable = false)
    private String originalFilename;

    @Column(name = "declared_mime_type", length = 160, updatable = false)
    private String declaredMimeType;

    @Column(name = "detected_mime_type", length = 160)
    private String detectedMimeType;

    @Column(name = "size_bytes", nullable = false, updatable = false)
    private long sizeBytes;

    @Column(name = "sha256", length = 64)
    private String sha256;

    @Enumerated(EnumType.STRING)
    @Column(name = "classification", nullable = false, length = 32, updatable = false)
    private Classification classification;

    @Column(name = "source_department", length = 160, updatable = false)
    private String sourceDepartment;

    @Column(name = "business_owner", length = 160, updatable = false)
    private String businessOwner;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "domain_codes", nullable = false, updatable = false)
    private String[] domainCodes = new String[0];

    @Column(name = "extraction_method", length = 160)
    private String extractionMethod;

    @Column(name = "extraction_version", length = 64)
    private String extractionVersion;

    @Column(name = "fragment_count", nullable = false)
    private int fragmentCount;

    @Column(name = "proposal_count", nullable = false)
    private int proposalCount;

    @Column(name = "failure_reason")
    private String failureReason;

    @Column(name = "correlation_id", length = 64, updatable = false)
    private String correlationId;

    @Column(name = "created_by", nullable = false, length = 160, updatable = false)
    private String createdBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Version
    @Column(name = "record_version", nullable = false)
    private long recordVersion;

    // Progress of the queued pipeline (V027). SYNC jobs write the same
    // markers on their way through, so the two paths read alike.

    @Enumerated(EnumType.STRING)
    @Column(name = "mode", nullable = false, length = 8)
    private IngestionMode mode = IngestionMode.SYNC;

    @Enumerated(EnumType.STRING)
    @Column(name = "stage", length = 16)
    private IngestionStage stage;

    @Column(name = "stage_started_at")
    private Instant stageStartedAt;

    @Column(name = "stage_finished_at")
    private Instant stageFinishedAt;

    /** Attempts of the current stage, counting the first. */
    @Column(name = "attempts", nullable = false)
    private int attempts;

    @Column(name = "last_error")
    private String lastError;

    @Enumerated(EnumType.STRING)
    @Column(name = "created_by_actor_type", nullable = false, length = 16, updatable = false)
    private ActorType createdByActorType = ActorType.HUMAN;

    @Column(name = "created_by_agent_id", length = 160, updatable = false)
    private String createdByAgentId;

    @Column(name = "created_by_function", length = 64, updatable = false)
    private String createdByFunction;

    protected IngestionJob() {
    }

    public IngestionJob(String publicId, String originalFilename, String declaredMimeType,
                        long sizeBytes, Classification classification, String sourceDepartment,
                        String businessOwner, List<String> domainCodes, String correlationId,
                        String createdBy, Instant createdAt) {
        this.id = UUID.randomUUID();
        this.publicId = publicId;
        this.originalFilename = originalFilename;
        this.declaredMimeType = declaredMimeType;
        this.sizeBytes = sizeBytes;
        this.classification = classification;
        this.sourceDepartment = sourceDepartment;
        this.businessOwner = businessOwner;
        this.domainCodes = domainCodes == null ? new String[0] : domainCodes.toArray(String[]::new);
        this.correlationId = correlationId;
        this.createdBy = createdBy;
        this.createdAt = createdAt;
        this.updatedAt = createdAt;
        this.state = IngestionState.RECEIVED;
    }

    public IngestionJob(String publicId, String originalFilename, String declaredMimeType,
                        long sizeBytes, Classification classification, String sourceDepartment,
                        String businessOwner, List<String> domainCodes, String correlationId,
                        CallerIdentity createdBy, IngestionMode mode, Instant createdAt) {
        this(publicId, originalFilename, declaredMimeType, sizeBytes, classification,
                sourceDepartment, businessOwner, domainCodes, correlationId, createdBy.subject(),
                createdAt);
        this.mode = mode;
        this.createdByActorType = createdBy.actorType();
        this.createdByAgentId = createdBy.agentId();
        this.createdByFunction = createdBy.function();
    }

    /**
     * The uploader, as the stages that run after the request has gone must
     * name them on their audit rows. Clearance is the document's own: the
     * caller was cleared to upload it, and the pipeline reads nothing else.
     */
    public CallerIdentity uploader() {
        return new CallerIdentity(createdBy, createdByActorType, createdByAgentId,
                createdByFunction, classification, Set.of(CallerIdentity.SCOPE_PROPOSE));
    }

    /** A stage begins, or begins again: attempts count from the first try. */
    public void stageStarted(IngestionStage target, Instant at) {
        if (this.stage != target) {
            this.attempts = 0;
        }
        this.stage = target;
        this.stageStartedAt = at;
        this.stageFinishedAt = null;
        this.attempts++;
        this.updatedAt = at;
    }

    public void stageFinished(IngestionStage target, Instant at) {
        this.stage = target;
        this.stageFinishedAt = at;
        this.lastError = null;
        this.updatedAt = at;
    }

    /** The attempt did not complete; the error is kept for whoever reads the job. */
    public void stageFailed(IngestionStage target, String error, Instant at) {
        this.stage = target;
        this.lastError = error;
        this.updatedAt = at;
    }

    /**
     * Whether {@code target} already ran to completion on this job. A stage
     * starts only after the one before it finished, so any later stage on the
     * record is proof.
     */
    public boolean hasFinished(IngestionStage target) {
        if (stage == null) {
            return false;
        }
        return stage.ordinal() > target.ordinal() || (stage == target && stageFinishedAt != null);
    }

    /**
     * Moves the job forward. Every stage of section 8 goes through here, so an
     * out-of-order pipeline change fails loudly rather than producing a job
     * history that cannot have happened.
     */
    public void transitionTo(IngestionState target, Instant at) {
        if (!state.canTransitionTo(target)) {
            throw new IllegalIngestionTransitionException(publicId, state, target);
        }
        this.state = target;
        this.updatedAt = at;
        if (target.isTerminal()) {
            this.completedAt = at;
        }
    }

    public void fail(IngestionState terminalState, String reason, Instant at) {
        transitionTo(terminalState, at);
        this.failureReason = reason;
    }

    public void recordArtifact(SourceArtifact artifact, String detectedMimeType, String sha256,
                               Instant at) {
        this.sourceArtifact = artifact;
        this.detectedMimeType = detectedMimeType;
        this.sha256 = sha256;
        this.updatedAt = at;
    }

    public void recordExtraction(int fragmentCount, String method, String version, Instant at) {
        this.fragmentCount = fragmentCount;
        this.extractionMethod = method;
        this.extractionVersion = version;
        this.updatedAt = at;
    }

    public void recordProposals(int proposalCount, Instant at) {
        this.proposalCount = proposalCount;
        this.updatedAt = at;
    }

    public UUID getId() {
        return id;
    }

    public String getPublicId() {
        return publicId;
    }

    public SourceArtifact getSourceArtifact() {
        return sourceArtifact;
    }

    public IngestionState getState() {
        return state;
    }

    public String getOriginalFilename() {
        return originalFilename;
    }

    public String getDeclaredMimeType() {
        return declaredMimeType;
    }

    public String getDetectedMimeType() {
        return detectedMimeType;
    }

    public long getSizeBytes() {
        return sizeBytes;
    }

    public String getSha256() {
        return sha256;
    }

    public Classification getClassification() {
        return classification;
    }

    public String getSourceDepartment() {
        return sourceDepartment;
    }

    public String getBusinessOwner() {
        return businessOwner;
    }

    public List<String> getDomainCodes() {
        return List.of(domainCodes);
    }

    public String getExtractionMethod() {
        return extractionMethod;
    }

    public String getExtractionVersion() {
        return extractionVersion;
    }

    public int getFragmentCount() {
        return fragmentCount;
    }

    public int getProposalCount() {
        return proposalCount;
    }

    public String getFailureReason() {
        return failureReason;
    }

    public String getCorrelationId() {
        return correlationId;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public Instant getCompletedAt() {
        return completedAt;
    }

    public IngestionMode getMode() {
        return mode;
    }

    public IngestionStage getStage() {
        return stage;
    }

    public Instant getStageStartedAt() {
        return stageStartedAt;
    }

    public Instant getStageFinishedAt() {
        return stageFinishedAt;
    }

    public int getAttempts() {
        return attempts;
    }

    public String getLastError() {
        return lastError;
    }
}
