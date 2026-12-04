package com.isc.edrak.api;

import com.isc.edrak.helixfeedback.FeedbackKind;
import com.isc.edrak.helixfeedback.FeedbackState;
import com.isc.edrak.helixfeedback.HelixFeedbackService;
import com.isc.edrak.helixfeedback.HelixFeedbackStore;
import com.isc.edrak.security.CallerIdentityResolver;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What EdrakQi would tell Helix (owner, 18 October 2026), for the owner: the queue, its export as JSON lines, and a
 * person's hold, release and discard. Validators read; only a person acts. Sending is the owner's decision
 * ({@code edrak.helix.feedback.send-enabled}, off by default), and Helix offers no tool to send to yet, so today every
 * item stays QUEUED until someone holds or discards it.
 */
@RestController
@RequestMapping("/api/v1/helix-feedback")
public class HelixFeedbackController {

    public static final String NDJSON = "application/x-ndjson";

    private final HelixFeedbackService feedback;
    private final CallerIdentityResolver callerResolver;
    private final ObjectMapper json;

    public HelixFeedbackController(HelixFeedbackService feedback, CallerIdentityResolver callerResolver,
                                   ObjectMapper json) {
        this.feedback = feedback;
        this.callerResolver = callerResolver;
        this.json = json;
    }

    /** Newest first; {@code limit} defaults to 100, at most 1000. */
    @GetMapping
    public List<FeedbackResponse> list(@RequestParam(required = false) FeedbackState state,
                                       @RequestParam(required = false) FeedbackKind kind,
                                       @RequestParam(required = false) Integer limit) {
        return feedback.list(state, kind, limit, callerResolver.current()).stream().map(FeedbackResponse::from).toList();
    }

    /** Whether queueing and sending are on, the ceiling, the hourly allowance, where it would go, and the counts. */
    @GetMapping("/status")
    public HelixFeedbackService.Status status() {
        return feedback.status(callerResolver.current());
    }

    /**
     * The items in one state (QUEUED by default), oldest first, one JSON object per line: exactly what would be
     * sent ({@code payload}) with the item's reference and state beside it. Answered as
     * {@code application/x-ndjson} whatever the request accepts, so a console asking for JSON still gets the lines.
     */
    @GetMapping("/export")
    @ApiResponse(responseCode = "200", description = "One JSON object per line.",
            content = @Content(mediaType = NDJSON, schema = @Schema(implementation = ExportLine.class)))
    public ResponseEntity<String> export(@RequestParam(required = false) FeedbackState state) {
        var out = new StringBuilder();
        for (var row : feedback.export(state, callerResolver.current())) {
            out.append(json.writeValueAsString(ExportLine.from(row))).append('\n');
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"helix-feedback-"
                        + (state == null ? FeedbackState.QUEUED : state).name().toLowerCase() + ".jsonl\"")
                .header(HttpHeaders.CONTENT_TYPE, NDJSON)
                .body(out.toString());
    }

    @GetMapping("/{ref}")
    public FeedbackResponse one(@PathVariable String ref) {
        return FeedbackResponse.from(feedback.require(ref, callerResolver.current()));
    }

    /** QUEUED → HELD: not sent until a person releases it. */
    @PostMapping("/{ref}/hold")
    @ApiResponse(responseCode = "403", description = "Not a person with validate authority.",
            content = @Content(mediaType = "application/json", schema = @Schema(ref = "#/components/schemas/ApiError")))
    @ApiResponse(responseCode = "409", description = "The item is not QUEUED.",
            content = @Content(mediaType = "application/json", schema = @Schema(ref = "#/components/schemas/ApiError")))
    public FeedbackResponse hold(@PathVariable String ref, @RequestBody(required = false) ReasonRequest body) {
        return FeedbackResponse.from(feedback.hold(ref, body == null ? null : body.reason(), callerResolver.current()));
    }

    /** HELD → QUEUED. */
    @PostMapping("/{ref}/release")
    public FeedbackResponse release(@PathVariable String ref) {
        return FeedbackResponse.from(feedback.release(ref, callerResolver.current()));
    }

    /** QUEUED or HELD → DISCARDED, with a reason (required): it is never sent. */
    @PostMapping("/{ref}/discard")
    @ApiResponse(responseCode = "400", description = "No reason was given.",
            content = @Content(mediaType = "application/json", schema = @Schema(ref = "#/components/schemas/ApiError")))
    public FeedbackResponse discard(@PathVariable String ref, @RequestBody(required = false) ReasonRequest body) {
        return FeedbackResponse.from(feedback.discard(ref, body == null ? null : body.reason(),
                callerResolver.current()));
    }

    public record ReasonRequest(String reason) {
    }

    /** One item; {@code payload} is exactly what would be sent, and nothing else would be. */
    public record FeedbackResponse(String publicId, String kind, String subjectRef, Long subjectVersion,
                                   String areaCode, String classification, Map<String, Object> payload, String state,
                                   Instant queuedAt, Instant updatedAt, String decidedBy, Instant decidedAt,
                                   String decisionReason, Instant sentAt, String sentVia) {

        static FeedbackResponse from(HelixFeedbackStore.Row r) {
            return new FeedbackResponse(r.publicId(), r.kind().name(), r.subjectRef(), r.subjectVersion(),
                    r.areaCode(), r.classification().name(), r.payload(), r.state().name(), r.queuedAt(),
                    r.updatedAt(), r.decidedBy(), r.decidedAt(), r.decisionReason(), r.sentAt(), r.sentVia());
        }
    }

    /** One line of the export. */
    public record ExportLine(String ref, String kind, String state, Instant queuedAt, Map<String, Object> payload) {

        static ExportLine from(HelixFeedbackStore.Row r) {
            return new ExportLine(r.publicId(), r.kind().name(), r.state().name(), r.queuedAt(),
                    new LinkedHashMap<>(r.payload()));
        }
    }
}
