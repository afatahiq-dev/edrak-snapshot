package com.isc.edrak.api;

import com.isc.edrak.api.dto.IngestionJobResponse;
import com.isc.edrak.api.dto.ProposalResponse;
import com.isc.edrak.common.Classification;
import com.isc.edrak.ingestion.IngestionMode;
import com.isc.edrak.ingestion.IngestionService;
import com.isc.edrak.security.CallerIdentityResolver;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.io.IOException;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;

/**
 * Ingestion API (specification section 8.3).
 *
 * <p>The upload is multipart because the original file is the point: section 2
 * requires the source document itself to be preserved as evidence, not a
 * caller's transcription of it.
 */
@RestController
@RequestMapping("/api/v1/ingestions")
public class IngestionController {

    private final IngestionService ingestionService;
    private final CallerIdentityResolver callerResolver;
    private final com.isc.edrak.profile.ProductionProfileService profiles;

    public IngestionController(IngestionService ingestionService,
                               CallerIdentityResolver callerResolver,
                               com.isc.edrak.profile.ProductionProfileService profiles) {
        this.profiles = profiles;
        this.ingestionService = ingestionService;
        this.callerResolver = callerResolver;
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ApiResponses({
            @ApiResponse(responseCode = "202",
                    description = "The upload is recorded and queued (edrak.ingestion.mode=async). The "
                            + "body is the job as received; Location points at it, and GET there "
                            + "reports state, stage and attempts until it is COMPLETED, PARTIAL or FAILED."),
            @ApiResponse(responseCode = "201",
                    description = "The upload was processed on the request (edrak.ingestion.mode=sync) "
                            + "and the job is finished."),
            @ApiResponse(responseCode = "200",
                    description = "The upload was quarantined. A completed request that produced a "
                            + "refusal, not a failed one: the caller gets the job record explaining why."),
            @ApiResponse(responseCode = "403",
                    description = "Document ingestion is disabled by this deployment's production profile "
                            + "(P1, ARP-001 v1.2 §0.1). Nothing was recorded; the self-definition at "
                            + "/api/v1/sessions/self lists every faculty's state.",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(ref = "#/components/schemas/ApiError"))),
            @ApiResponse(responseCode = "503",
                    description = "The ingestion queue is full, or a store the upload depends on is "
                            + "unreachable. Nothing was recorded; a Retry-After header, when present, "
                            + "says when to try again.",
                    content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(ref = "#/components/schemas/ApiError")))
    })
    public ResponseEntity<IngestionJobResponse> ingest(
            @RequestParam("file") MultipartFile file,
            @RequestParam("classification") Classification classification,
            @RequestParam("domainCodes") String domainCodes,
            @RequestParam(value = "sourceDepartment", required = false) String sourceDepartment,
            @RequestParam(value = "businessOwner", required = false) String businessOwner,
            @RequestParam(value = "effectiveFrom", required = false) LocalDate effectiveFrom)
            throws IOException {

        // ARP-001 v1.2 §0.1: P1 promises every agent that no document enters here.
        profiles.requireDocumentIngestion();
        var command = new IngestionService.IngestUploadCommand(
                file.getOriginalFilename() == null ? "upload" : file.getOriginalFilename(),
                file.getContentType(),
                file.getBytes(),
                classification,
                sourceDepartment,
                businessOwner,
                splitDomains(domainCodes),
                effectiveFrom);

        var caller = callerResolver.current();
        if (ingestionService.mode() == IngestionMode.ASYNC) {
            var job = ingestionService.submit(command, caller);
            if (job.getState().isUnsuccessful()) {
                return ResponseEntity.ok(IngestionJobResponse.from(job));
            }
            // Accepted, not created: the pipeline runs behind the queue, and
            // the caller follows the job at Location until it is terminal.
            return ResponseEntity.accepted()
                    .location(ServletUriComponentsBuilder.fromCurrentRequest()
                            .path("/{publicId}").buildAndExpand(job.getPublicId()).toUri())
                    .body(IngestionJobResponse.from(job));
        }
        var job = ingestionService.ingest(command, caller);
        // A quarantined upload is a completed request that produced a refusal,
        // not a failed request: the caller gets the job record explaining why.
        var status = job.getState().isUnsuccessful() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status).body(IngestionJobResponse.from(job));
    }

    /** Recent uploads, newest first, filtered by what this caller may read. */
    @GetMapping
    public List<IngestionJobResponse> recent() {
        return ingestionService.recentJobs(callerResolver.current()).stream()
                .map(IngestionJobResponse::from)
                .toList();
    }

    /** The job as it stands: state, stage, attempts and the last error, until it is terminal. */
    @GetMapping("/{publicId}")
    public IngestionJobResponse get(@PathVariable String publicId) {
        return IngestionJobResponse.from(ingestionService.requireJob(publicId));
    }

    @GetMapping("/{publicId}/proposals")
    public List<ProposalResponse> proposals(@PathVariable String publicId) {
        var job = ingestionService.requireJob(publicId);
        return ingestionService.proposalsOf(job).stream()
                .map(ProposalResponse::from)
                .toList();
    }

    private List<String> splitDomains(String raw) {
        return Arrays.stream(raw.split(","))
                .map(String::strip)
                .filter(domain -> !domain.isEmpty())
                .toList();
    }
}
