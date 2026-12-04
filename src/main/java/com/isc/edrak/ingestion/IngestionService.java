package com.isc.edrak.ingestion;

import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.ingestion.pipeline.IngestionDispatcher;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

/**
 * Runs the ingestion pipeline of specification section 8:
 *
 * <pre>
 * UPLOAD -> validate type/security -> SHA-256 + immutable SourceArtifact
 *        -> extract text/structure -> segment by semantic boundary
 *        -> cognitive extraction -> duplicate/contradiction detection
 *        -> PROPOSED objects -> authority routing
 * </pre>
 *
 * <p>The pipeline stops at PROPOSED and ROUTED. It never confirms anything:
 * validation is a separate, human act (ADR-004), which is why this service has
 * no path into {@code KnowledgeLifecycleService.confirm}.
 *
 * <p>Every stage transition goes through {@link IngestionJob#transitionTo},
 * so the job's recorded history is always a path the state machine allows.
 *
 * <p>The stages themselves live in {@link IngestionStages}. This service is
 * the two ways of running them: {@link #ingest} on the request, in one
 * transaction; {@link #submit} behind the queue, one transaction per stage
 * (ADR-034: the acquisition pipeline is engineering's to harden now).
 */
@Service
public class IngestionService {

    static final String ACTION_INGESTION_RECEIVED = IngestionStages.ACTION_INGESTION_RECEIVED;
    static final String ACTION_INGESTION_QUARANTINED = IngestionStages.ACTION_INGESTION_QUARANTINED;
    static final String ACTION_INGESTION_COMPLETED = IngestionStages.ACTION_INGESTION_COMPLETED;
    static final String ACTION_INGESTION_FAILED = IngestionStages.ACTION_INGESTION_FAILED;
    static final String OBJECT_INGESTION_JOB = IngestionStages.OBJECT_INGESTION_JOB;

    private final IngestionJobRepository jobRepository;
    private final ExtractionProposalRepository proposalRepository;
    private final IngestionStages stages;
    private final IngestionDispatcher dispatcher;
    private final AuditService auditService;
    private final IngestionProperties properties;
    private final IngestionMetrics metrics;

    public IngestionService(IngestionJobRepository jobRepository,
                            ExtractionProposalRepository proposalRepository,
                            IngestionStages stages,
                            IngestionDispatcher dispatcher,
                            AuditService auditService,
                            IngestionProperties properties,
                            IngestionMetrics metrics) {
        this.jobRepository = jobRepository;
        this.proposalRepository = proposalRepository;
        this.stages = stages;
        this.dispatcher = dispatcher;
        this.auditService = auditService;
        this.properties = properties;
        this.metrics = metrics;
    }

    /** Which pipeline an upload takes: the configured one. */
    public IngestionMode mode() {
        return properties.mode();
    }

    /**
     * The synchronous pipeline: every stage on the calling thread, in one
     * transaction, the finished job as the answer. A stage that fails rolls
     * the whole upload back, exactly as before the stages were separable.
     *
     * <p>Kept as the entry point for the test suite and for the C1 evaluation
     * runner, whose candidate isolation rests on a job being finished when
     * this returns.
     */
    @Transactional
    public IngestionJob ingest(IngestUploadCommand command, CallerIdentity caller) {
        requireProposeScope(caller);
        var job = stages.receive(command, caller, IngestionMode.SYNC);
        if (job.getState().isTerminal()) {
            return job;
        }
        var run = IngestionRun.of(job, command.content());
        for (var stage : IngestionStage.values()) {
            stages.beginAttempt(job.getId(), stage);
            if (stages.run(stage, run).isTerminal()) {
                break;
            }
        }
        return job;
    }

    /**
     * The queued pipeline (threat-model gap 5): the record and the bytes are
     * made durable, the upload is acknowledged, and the stages run behind the
     * routes. A quarantined upload comes back terminal right here — refusing a
     * type is decided before anything is parsed, and the caller should hear
     * it now, not by polling.
     *
     * <p>Capacity is checked before anything is written, so a refused upload
     * leaves nothing on the record and nothing in storage.
     */
    public IngestionJob submit(IngestUploadCommand command, CallerIdentity caller) {
        requireProposeScope(caller);
        if (!dispatcher.hasCapacity()) {
            metrics.rejected();
            throw new IngestionQueueFullException(properties.queue().retryAfter());
        }
        var job = stages.receive(command, caller, IngestionMode.ASYNC);
        if (job.getState().isTerminal()) {
            return job;
        }
        dispatcher.enqueue(job);
        return job;
    }

    private void requireProposeScope(CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            auditService.recordDenied(caller, ACTION_INGESTION_RECEIVED, OBJECT_INGESTION_JOB,
                    null, null, null,
                    Map.of("reason", "missing scope " + CallerIdentity.SCOPE_PROPOSE));
            throw new NotAuthorizedException(
                    "Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE));
        }
    }

    /**
     * Recent uploads the caller is cleared to see.
     *
     * <p>A job record names a filename, a department and a business owner, and
     * carries the classification of the document behind it. That makes the list
     * a read of governed content and not an operational log, so it is filtered
     * by clearance exactly as the proposal queue and every other read path is
     * (section 17). A caller cleared for INTERNAL learns nothing about the
     * existence of a RESTRICTED upload — not even that one happened, because a
     * count is itself a disclosure.
     */
    @Transactional(readOnly = true)
    public List<IngestionJob> recentJobs(CallerIdentity caller) {
        return jobRepository.findTop50ByOrderByCreatedAtDesc().stream()
                .filter(job -> caller.mayRead(job.getClassification()))
                .toList();
    }

    @Transactional(readOnly = true)
    public IngestionJob requireJob(String publicId) {
        return jobRepository.findByPublicId(publicId)
                .orElseThrow(() -> new IngestionNotFoundException("ingestion " + publicId));
    }

    @Transactional(readOnly = true)
    public List<ExtractionProposal> proposalsOf(IngestionJob job) {
        return proposalRepository.findByJobIdOrderByCreatedAtAsc(job.getId());
    }

    /** Classification of an upload, as declared by the caller. */
    public record IngestUploadCommand(
            String filename,
            String declaredMimeType,
            byte[] content,
            Classification classification,
            String sourceDepartment,
            String businessOwner,
            List<String> domainCodes,
            java.time.LocalDate effectiveFrom) {
    }
}
