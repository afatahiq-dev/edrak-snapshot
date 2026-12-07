package com.isc.edrak.ingestion;

import com.isc.edrak.common.ContentHash;
import com.isc.edrak.common.PublicIdSequence;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.ingestion.IngestionService.IngestUploadCommand;
import com.isc.edrak.observability.CorrelationId;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.source.AddSourceFragmentCommand;
import com.isc.edrak.source.RegisterSourceArtifactCommand;
import com.isc.edrak.source.SourceArtifactService;
import com.isc.edrak.source.SourceFragment;
import com.isc.edrak.source.SourceFragmentRepository;
import com.isc.edrak.source.SourceObjectStore;
import org.apache.tika.Tika;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The stages of the section 8 pipeline, each a unit of work that runs in a
 * transaction and marks itself on the job inside that transaction.
 *
 * <pre>
 * receive : UPLOAD -> validate type/security -> SHA-256 + immutable SourceArtifact
 * PARSE   : extract text/structure
 * SEGMENT : segment by semantic boundary -> SourceFragments
 * EXTRACT : cognitive extraction (the {@link CognitiveExtractor} seam)
 * PROPOSE : PROPOSED objects, each citing its evidence
 * SCREEN  : duplicate/contradiction detection
 * ROUTE   : authority routing
 * </pre>
 *
 * <p>The synchronous pipeline calls these in order inside one transaction and
 * behaves exactly as it did when they were one method. The queued pipeline
 * calls them one message at a time, each in its own transaction, which is what
 * makes a stage retryable: a failed attempt rolls back whole, and a finished
 * one is on the record before the next begins.
 *
 * <p>The pipeline stops at PROPOSED and ROUTED. It never confirms anything:
 * validation is a separate, human act (ADR-004), which is why nothing here has
 * a path into {@code KnowledgeLifecycleService.confirm}.
 */
@Service
public class IngestionStages {

    private static final Logger log = LoggerFactory.getLogger(IngestionStages.class);

    static final String ACTION_INGESTION_RECEIVED = "INGESTION_RECEIVED";
    static final String ACTION_INGESTION_QUARANTINED = "INGESTION_QUARANTINED";
    static final String ACTION_INGESTION_COMPLETED = "INGESTION_COMPLETED";
    static final String ACTION_INGESTION_FAILED = "INGESTION_FAILED";
    static final String OBJECT_INGESTION_JOB = "INGESTION_JOB";

    private final IngestionJobRepository jobRepository;
    private final ExtractionProposalRepository proposalRepository;
    private final SourceFragmentRepository fragmentRepository;
    private final SourceArtifactService sourceService;
    private final SourceObjectStore objectStore;
    private final List<DocumentParser> parsers;
    private final SemanticSegmenter segmenter;
    private final CognitiveExtractor extractor;
    private final ProposalScreeningService screeningService;
    private final AuthorityService authorityService;
    private final AuditService auditService;
    private final PublicIdSequence publicIdSequence;
    private final IngestionProperties properties;
    private final IngestionMetrics metrics;
    private final Clock clock;
    private final Tika tika = new Tika();

    public IngestionStages(IngestionJobRepository jobRepository,
                           ExtractionProposalRepository proposalRepository,
                           SourceFragmentRepository fragmentRepository,
                           SourceArtifactService sourceService,
                           SourceObjectStore objectStore,
                           List<DocumentParser> parsers,
                           SemanticSegmenter segmenter,
                           CognitiveExtractor extractor,
                           ProposalScreeningService screeningService,
                           AuthorityService authorityService,
                           AuditService auditService,
                           PublicIdSequence publicIdSequence,
                           IngestionProperties properties,
                           IngestionMetrics metrics,
                           Clock clock) {
        this.jobRepository = jobRepository;
        this.proposalRepository = proposalRepository;
        this.fragmentRepository = fragmentRepository;
        this.sourceService = sourceService;
        this.objectStore = objectStore;
        this.parsers = parsers;
        this.segmenter = segmenter;
        this.extractor = extractor;
        this.screeningService = screeningService;
        this.authorityService = authorityService;
        this.auditService = auditService;
        this.publicIdSequence = publicIdSequence;
        this.properties = properties;
        this.metrics = metrics;
        this.clock = clock;
    }

    /**
     * Stages "validate type/security" and "SHA-256 + immutable SourceArtifact":
     * everything that must be durable before the upload is acknowledged. The
     * job comes back QUARANTINED, or VALIDATED with its artifact recorded.
     */
    @Transactional
    public IngestionJob receive(IngestUploadCommand command, CallerIdentity caller, IngestionMode mode) {
        var now = clock.instant();
        var job = jobRepository.save(new IngestionJob(
                publicIdSequence.nextIngestionPublicId(),
                command.filename(),
                command.declaredMimeType(),
                command.content().length,
                command.classification(),
                command.sourceDepartment(),
                command.businessOwner(),
                command.domainCodes(),
                CorrelationId.current(),
                caller,
                mode,
                now));
        auditService.recordAllowed(caller, ACTION_INGESTION_RECEIVED, OBJECT_INGESTION_JOB,
                job.getId(), job.getPublicId(), null,
                Map.of("filename", command.filename(),
                        "sizeBytes", command.content().length,
                        "classification", command.classification().name(),
                        "mode", mode.name()));

        // Validate type and security before anything reads the bytes.
        String detectedType;
        try {
            detectedType = validate(command);
        } catch (UnsupportedSourceTypeException exception) {
            job.fail(IngestionState.QUARANTINED, exception.getMessage(), clock.instant());
            auditService.recordAllowed(caller, ACTION_INGESTION_QUARANTINED, OBJECT_INGESTION_JOB,
                    job.getId(), job.getPublicId(), null,
                    Map.of("reason", String.valueOf(exception.getMessage())));
            return job;
        }
        job.transitionTo(IngestionState.VALIDATED, clock.instant());

        // Hash, preserve the original, register the artifact.
        //
        // A document Edrak already holds resolves to the existing artifact
        // rather than a second copy: sha256 is the duplicate-detection key
        // (section 7), and the original is already preserved, so re-uploading
        // it must not store the same bytes twice or fork its provenance.
        var sha256 = ContentHash.sha256Hex(command.content());
        var artifact = sourceService.findByChecksum(sha256).orElseGet(() -> {
            var stored = objectStore.put(storageKey(job, command), command.content(), detectedType);
            return sourceService.register(new RegisterSourceArtifactCommand(
                    sha256,
                    stored.objectUri(),
                    detectedType,
                    command.sourceDepartment(),
                    command.businessOwner(),
                    command.classification(),
                    command.effectiveFrom(),
                    null,
                    extractor.method(),
                    extractor.version(),
                    command.filename(),
                    stored.sizeBytes(),
                    stored.versionId()), caller);
        });
        job.recordArtifact(artifact, detectedType, sha256, clock.instant());
        return job;
    }

    /**
     * Where a run picks up: the first stage the job has not finished, or
     * nothing when the job is already terminal.
     */
    @Transactional(readOnly = true)
    public Optional<IngestionStage> resumePoint(UUID jobId) {
        var job = requireJob(jobId);
        if (job.getState().isTerminal()) {
            return Optional.empty();
        }
        for (var stage : IngestionStage.values()) {
            if (!job.hasFinished(stage)) {
                return Optional.of(stage);
            }
        }
        return Optional.empty();
    }

    @Transactional(readOnly = true)
    public IngestionState stateOf(UUID jobId) {
        return requireJob(jobId).getState();
    }

    /**
     * An attempt of a stage begins: on the record before the work, so a
     * rolled-back attempt still counts.
     *
     * @return the attempt number, counting from 1 and across restarts
     */
    @Transactional
    public int beginAttempt(UUID jobId, IngestionStage stage) {
        var job = requireJob(jobId);
        job.stageStarted(stage, clock.instant());
        return job.getAttempts();
    }

    /** The attempt failed and will be tried again; the reason is kept for whoever reads the job. */
    @Transactional
    public void attemptFailed(UUID jobId, IngestionStage stage, String error) {
        requireJob(jobId).stageFailed(stage, error, clock.instant());
    }

    /** The last attempt failed: the job ends FAILED with the reason, and the record says so. */
    @Transactional
    public IngestionJob fail(UUID jobId, IngestionStage stage, String error) {
        var job = requireJob(jobId);
        job.stageFailed(stage, error, clock.instant());
        if (!job.getState().isTerminal()) {
            job.fail(IngestionState.FAILED,
                    "Stage %s failed after %d attempt(s): %s".formatted(stage, job.getAttempts(), error),
                    clock.instant());
        }
        auditService.recordFailed(job.uploader(), ACTION_INGESTION_FAILED, OBJECT_INGESTION_JOB,
                job.getId(), job.getPublicId(), null,
                Map.of("stage", stage.name(), "attempts", job.getAttempts(),
                        "reason", String.valueOf(error)));
        metrics.failed();
        log.warn("Ingestion {} failed in stage {} after {} attempt(s): {}", job.getPublicId(), stage,
                job.getAttempts(), error);
        return job;
    }

    /**
     * Runs one stage, in whatever transaction the caller holds or its own.
     *
     * @return the job's state afterwards; the caller stops at a terminal one
     */
    @Transactional
    public IngestionState run(IngestionStage stage, IngestionRun run) {
        var job = requireJob(run.jobId());
        if (job.getState().isTerminal() || job.hasFinished(stage)) {
            return job.getState();
        }
        var sample = metrics.stageStarted();
        try {
            switch (stage) {
                case PARSE -> parse(job, run);
                case SEGMENT -> segment(job, run);
                case EXTRACT -> extract(job, run);
                case PROPOSE -> propose(job, run);
                case SCREEN -> screen(job);
                case ROUTE -> route(job);
            }
        } finally {
            metrics.stageFinished(sample, stage);
        }
        job.stageFinished(stage, clock.instant());
        return job.getState();
    }

    // -- the stages -------------------------------------------------------

    /** Stage "extract text/structure". */
    private void parse(IngestionJob job, IngestionRun run) {
        run.parsed(parsed(job, run));
        job.transitionTo(IngestionState.EXTRACTED, clock.instant());
    }

    /** Stage "segment by semantic boundary": every span becomes citable evidence. */
    private void segment(IngestionJob job, IngestionRun run) {
        var segments = segments(job, run);
        var uploader = job.uploader();
        var artifact = job.getSourceArtifact();
        var fragments = new ArrayList<SourceFragment>(segments.size());
        for (var segment : segments) {
            fragments.add(sourceService.addFragment(artifact.getPublicId(),
                    new AddSourceFragmentCommand(
                            segment.locatorType(), segment.locator(), segment.text(),
                            run.parsed().parser(), run.parsed().parserVersion()),
                    uploader));
        }
        run.fragments(fragments);
        job.recordExtraction(fragments.size(), run.parsed().parser(), run.parsed().parserVersion(),
                clock.instant());
        job.transitionTo(IngestionState.INTERPRETED, clock.instant());

        if (segments.isEmpty()) {
            // A document that yields no citable span is not a failure of the
            // pipeline: it is a document with nothing in it to cite.
            job.fail(IngestionState.PARTIAL, "No citable segments were found in the document.",
                    clock.instant());
            job.transitionTo(IngestionState.COMPLETED, clock.instant());
        }
    }

    /** Stage "cognitive extraction": the seam, called and nothing more. */
    private void extract(IngestionJob job, IngestionRun run) {
        if (!extractorAdmits(job)) {
            run.candidates(List.of());
            return;
        }
        run.candidates(extractor.extract(segments(job, run)));
    }

    /** The candidates that run outside ISC: what they are sent leaves the boundary. */
    static final java.util.Set<String> OUTSIDE_CANDIDATES = java.util.Set.of("anthropic", "openai");

    private String extractorCandidate = "";
    private com.isc.edrak.common.Classification extractorCeiling = com.isc.edrak.common.Classification.INTERNAL;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setExtractorCeiling(@org.springframework.beans.factory.annotation.Value("${edrak.ingestion.extractor.candidate:}")
                             String candidate,
                             @org.springframework.beans.factory.annotation.Value("${edrak.ingestion.extractor.ceiling:INTERNAL}")
                             com.isc.edrak.common.Classification ceiling) {
        this.extractorCandidate = candidate == null ? "" : candidate.strip().toLowerCase(java.util.Locale.ROOT);
        this.extractorCeiling = ceiling == null ? com.isc.edrak.common.Classification.INTERNAL : ceiling;
    }

    /**
     * Mining checklist C-10: whether this document's text may go to the extractor. Always, to one inside ISC; to a
     * candidate outside it, only within {@code edrak.ingestion.extractor.ceiling}, and an unclassified one never.
     */
    boolean extractorAdmits(IngestionJob job) {
        if (!OUTSIDE_CANDIDATES.contains(extractorCandidate)) {
            return true;
        }
        var c = job.getClassification();
        var admitted = c != null && extractorCeiling.isAtLeastAsSensitiveAs(c);
        if (!admitted) {
            log.info("{} is {}: not sent to the {} extractor outside ISC (ceiling {}); no proposals are extracted.",
                    job.getPublicId(), c, extractorCandidate, extractorCeiling);
        }
        return admitted;
    }

    /** Stage "PROPOSED objects", each citing the fragments it came from. */
    private void propose(IngestionJob job, IngestionRun run) {
        var candidates = run.candidates();
        if (candidates == null) {
            candidates = extractorAdmits(job) ? extractor.extract(segments(job, run)) : List.of();
            run.candidates(candidates);
        }
        var fragments = fragments(job, run);
        var proposals = new ArrayList<ExtractionProposal>();
        for (var candidate : candidates) {
            var proposal = new ExtractionProposal(
                    publicIdSequence.nextProposalPublicId(),
                    job,
                    candidate.extractionClass(),
                    candidate.title(),
                    candidate.content(),
                    candidate.structuredContent(),
                    job.getDomainCodes(),
                    candidate.conceptCodes(),
                    // Section 17: extracted memory inherits the source's
                    // classification. There is no path here that lowers it.
                    job.getClassification(),
                    candidate.confidence(),
                    extractor.method(),
                    extractor.version(),
                    clock.instant());
            for (var segmentIndex : candidate.segmentIndexes()) {
                if (segmentIndex >= 0 && segmentIndex < fragments.size()) {
                    proposal.addSourceRef(fragments.get(segmentIndex));
                }
            }
            proposals.add(proposalRepository.save(proposal));
        }
        job.recordProposals(proposals.size(), clock.instant());
        job.transitionTo(IngestionState.PROPOSED, clock.instant());
    }

    /** Stage "duplicate/contradiction detection", against confirmed memory. */
    private void screen(IngestionJob job) {
        for (var proposal : proposalRepository.findByJobIdOrderByCreatedAtAsc(job.getId())) {
            if (proposal.getState() == ProposalState.PENDING) {
                screeningService.screen(proposal);
            }
        }
    }

    /** Stage "authority routing": every claim goes to the function that owns its domain. */
    private void route(IngestionJob job) {
        var proposals = proposalRepository.findByJobIdOrderByCreatedAtAsc(job.getId());
        var routed = 0;
        for (var proposal : proposals) {
            if (proposal.getState() == ProposalState.DUPLICATE) {
                continue;
            }
            var owner = authorityService.owningFunction(proposal.getDomainCodes());
            if (owner.isPresent()) {
                proposal.assignOwner(owner.get(), "system@edrak", clock.instant());
                routed++;
            }
        }
        job.transitionTo(IngestionState.ROUTED, clock.instant());

        // A claim nobody owns still needs a decision, so the job reports
        // PARTIAL rather than pretending routing was complete.
        var unrouted = proposals.size() - routed;
        if (unrouted > 0) {
            job.fail(IngestionState.PARTIAL,
                    "%d of %d proposals have no owning function and need manual assignment."
                            .formatted(unrouted, proposals.size()),
                    clock.instant());
        }
        job.transitionTo(IngestionState.COMPLETED, clock.instant());

        auditService.recordAllowed(job.uploader(), ACTION_INGESTION_COMPLETED, OBJECT_INGESTION_JOB,
                job.getId(), job.getPublicId(), null,
                auditDetail(job.getFragmentCount(), proposals.size(), routed));
        log.info("Ingestion {} produced {} fragments and {} proposals ({} routed).",
                job.getPublicId(), job.getFragmentCount(), proposals.size(), routed);
    }

    // -- inputs, recomputed from the record when the run does not hold them --

    private byte[] content(IngestionJob job, IngestionRun run) {
        if (run.content() == null) {
            run.content(objectStore.get(job.getSourceArtifact().getObjectUri()));
        }
        return run.content();
    }

    private ParsedDocument parsed(IngestionJob job, IngestionRun run) {
        if (run.parsed() == null) {
            var parser = parserFor(job.getDetectedMimeType());
            run.parsed(parser.parse(content(job, run), job.getDetectedMimeType(),
                    job.getOriginalFilename()));
        }
        return run.parsed();
    }

    private List<SourceSegment> segments(IngestionJob job, IngestionRun run) {
        if (run.segments() == null) {
            run.segments(segmenter.segment(parsed(job, run)));
        }
        return run.segments();
    }

    /**
     * The fragments in segment order, resolved inside the current transaction.
     * A run that did not do the segmenting itself finds them by locator, which
     * is the identity {@code addFragment} gave them.
     */
    private List<SourceFragment> fragments(IngestionJob job, IngestionRun run) {
        var artifact = job.getSourceArtifact();
        if (run.fragments() != null) {
            var byId = fragmentRepository.findAllById(run.fragments().stream()
                            .map(SourceFragment::getId).toList()).stream()
                    .collect(Collectors.toMap(SourceFragment::getId, Function.identity()));
            return run.fragments().stream().map(f -> byId.getOrDefault(f.getId(), f)).toList();
        }
        var resolved = new ArrayList<SourceFragment>();
        for (var segment : segments(job, run)) {
            resolved.add(fragmentRepository.findByArtifactIdAndLocatorTypeAndLocator(
                            artifact.getId(), segment.locatorType(), segment.locator())
                    .orElseThrow(() -> new IllegalStateException(
                            "Fragment %s of %s is missing from the record."
                                    .formatted(segment.locator(), artifact.getPublicId()))));
        }
        run.fragments(resolved);
        return resolved;
    }

    // -- helpers ------------------------------------------------------------

    /**
     * Stage "Validate type/security".
     *
     * <p>Detection decides. The declared type is a claim by the caller and the
     * weakest signal available: HTTP clients routinely send
     * {@code application/octet-stream} for a file part simply because they do
     * not know, and refusing those would reject legitimate uploads while
     * catching nothing — a hostile file is caught by detecting what it
     * actually is, not by reading what its sender said about it.
     *
     * <p>A declaration is honoured in one direction only: a caller explicitly
     * naming a type Edrak does not accept is taken at its word.
     */
    private String validate(IngestUploadCommand command) {
        if (command.content().length == 0) {
            throw new UnsupportedSourceTypeException("The uploaded file is empty.");
        }
        if (command.content().length > properties.maxSize().toBytes()) {
            throw new UnsupportedSourceTypeException(
                    "File is %d bytes, above the %d byte limit."
                            .formatted(command.content().length, properties.maxSize().toBytes()));
        }
        var detected = tika.detect(command.content(), command.filename());
        if (!properties.accepts(detected)) {
            throw new UnsupportedSourceTypeException(
                    "Detected type %s is not an accepted source type.".formatted(detected));
        }
        if (isSpecificDeclaration(command.declaredMimeType())
                && !properties.accepts(command.declaredMimeType())) {
            throw new UnsupportedSourceTypeException(
                    "Declared type %s is not an accepted source type."
                            .formatted(command.declaredMimeType()));
        }
        return detected;
    }

    /** Generic types carry no information and are treated as "unspecified". */
    private boolean isSpecificDeclaration(String declaredMimeType) {
        if (declaredMimeType == null || declaredMimeType.isBlank()) {
            return false;
        }
        var separator = declaredMimeType.indexOf(';');
        var baseType = (separator < 0 ? declaredMimeType : declaredMimeType.substring(0, separator))
                .trim().toLowerCase();
        return !baseType.equals("application/octet-stream")
                && !baseType.equals("binary/octet-stream")
                && !baseType.equals("*/*");
    }

    private DocumentParser parserFor(String mediaType) {
        return parsers.stream()
                .filter(parser -> parser.supports(mediaType))
                .findFirst()
                .orElseThrow(() -> new UnsupportedSourceTypeException(
                        "No parser is configured for " + mediaType));
    }

    private String storageKey(IngestionJob job, IngestUploadCommand command) {
        var safeName = command.filename().replaceAll("[^A-Za-z0-9._-]", "_");
        return "%s/%s-%s".formatted(
                command.classification().name().toLowerCase(), job.getPublicId(), safeName);
    }

    private Map<String, Object> auditDetail(int fragments, int proposals, int routed) {
        var detail = new HashMap<String, Object>();
        detail.put("fragments", fragments);
        detail.put("proposals", proposals);
        detail.put("routed", routed);
        return detail;
    }

    private IngestionJob requireJob(UUID jobId) {
        return jobRepository.findById(jobId)
                .orElseThrow(() -> new IngestionNotFoundException("ingestion " + jobId));
    }
}
