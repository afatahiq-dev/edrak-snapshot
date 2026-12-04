package com.isc.edrak.api;

import com.isc.edrak.enrichment.EnrichmentKind;
import com.isc.edrak.enrichment.EnrichmentService;
import com.isc.edrak.enrichment.EnrichmentStatus;
import com.isc.edrak.enrichment.EnrichmentTrigger;
import com.isc.edrak.security.CallerIdentityResolver;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

/**
 * External enrichment over HTTP (ADR-053 and its amendment 1): ask an outside
 * advisor about an experience or for a draft, and read how each request went.
 *
 * <p>Asking never waits for the advisor. A POST records the request and
 * answers 202 with it PENDING (or FAILED when the queue was full); the
 * console polls {@code GET /api/v1/enrichments/{publicId}} until it is
 * ANSWERED, FAILED or REFUSED. Thin on purpose: every rule — the propose
 * scope, the ceiling (422, synchronous, recorded REFUSED), "not configured"
 * (409), the answer read as data, proposals at 0.5 from EXTERNAL_AGENT — is
 * the service's, so the conversation's tools keep the same rules.
 */
@RestController
@RequestMapping("/api/v1")
public class EnrichmentController {

    private final EnrichmentService enrichment;
    private final CallerIdentityResolver callerResolver;

    public EnrichmentController(EnrichmentService enrichment, CallerIdentityResolver callerResolver) {
        this.enrichment = enrichment;
        this.callerResolver = callerResolver;
    }

    /** Asks about an experience: similar experiences around the world (the default), related knowledge, or transaction patterns. */
    @PostMapping("/experiences/{reference}/enrichments")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @ApiResponse(responseCode = "202",
            description = "Recorded and queued: PENDING (FAILED with \"queue full\" when there was no room). "
                    + "Poll GET /api/v1/enrichments/{publicId}.")
    @ApiResponse(responseCode = "409",
            description = "Enrichment is not configured on this instance; the message names what is missing.",
            content = @Content(mediaType = "application/json", schema = @Schema(ref = "#/components/schemas/ApiError")))
    @ApiResponse(responseCode = "422",
            description = "The experience is above the enrichment ceiling; kept as a REFUSED request, "
                    + "which the body is (status REFUSED, its ENR- publicId), with the error fields beside it.",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = EnrichmentRefusal.class)))
    public EnrichmentResponse enrich(@PathVariable String reference,
                                     @RequestParam(required = false) String kind) {
        return EnrichmentResponse.from(enrichment.request(reference, EnrichmentKind.parse(kind),
                callerResolver.current()));
    }

    /** A person's rough idea, for Helix to draft into one experience. */
    @PostMapping("/enrichments/manufacture")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @ApiResponse(responseCode = "202", description = "Recorded and queued: PENDING (or FAILED, queue full).")
    @ApiResponse(responseCode = "400", description = "A field is missing or too long.",
            content = @Content(mediaType = "application/json", schema = @Schema(ref = "#/components/schemas/ApiError")))
    @ApiResponse(responseCode = "409", description = "Enrichment is not configured on this instance.",
            content = @Content(mediaType = "application/json", schema = @Schema(ref = "#/components/schemas/ApiError")))
    @ApiResponse(responseCode = "422", description = "The area is not one ISC governs.",
            content = @Content(mediaType = "application/json", schema = @Schema(ref = "#/components/schemas/ApiError")))
    public EnrichmentResponse manufacture(@RequestBody ManufactureRequest body) {
        if (body == null) {
            throw new IllegalArgumentException("A draft needs at least a name and an area.");
        }
        return EnrichmentResponse.from(enrichment.manufacture(
                new EnrichmentService.Idea(body.name(), body.intent(), body.areaCode(), body.notes()),
                callerResolver.current()));
    }

    /**
     * A person with authority asks how experiences elsewhere that failed as this pain says were repaired, with a focus
     * of ISC's own: ISC's question, never the expert's words (EOC-001 Article 11).
     */
    @PostMapping("/pains/{reference}/repairs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @ApiResponse(responseCode = "202", description = "Recorded and queued: PENDING (or FAILED, queue full). "
            + "Poll GET /api/v1/enrichments/{publicId}.")
    @ApiResponse(responseCode = "400", description = "The focus is missing, shorter than 20 or longer than 600 "
            + "characters.", content = @Content(mediaType = "application/json",
            schema = @Schema(ref = "#/components/schemas/ApiError")))
    @ApiResponse(responseCode = "403", description = "Not a person holding edrak.validate.",
            content = @Content(mediaType = "application/json", schema = @Schema(ref = "#/components/schemas/ApiError")))
    @ApiResponse(responseCode = "409", description = "Enrichment is not configured, the pain is above the ceiling, "
            + "or the Article 11 in force does not let its statement go.",
            content = @Content(mediaType = "application/json", schema = @Schema(ref = "#/components/schemas/ApiError")))
    public EnrichmentResponse repairs(@PathVariable String reference, @RequestBody FocusedRepairRequest body) {
        return EnrichmentResponse.from(enrichment.repairs(reference, body == null ? null : body.focus(),
                callerResolver.current()));
    }

    /** ISC's own question about a pain, for Helix's repair cases. */
    public record FocusedRepairRequest(String focus) {
    }

    /** One request, for polling. */
    @GetMapping("/enrichments/{publicId}")
    public EnrichmentResponse one(@PathVariable String publicId) {
        return EnrichmentResponse.from(enrichment.get(publicId, callerResolver.current()));
    }

    /** The most recent requests, newest first; validators only. {@code limit} defaults to 50, at most 200. */
    @GetMapping("/enrichments")
    public List<EnrichmentResponse> recent(@RequestParam(required = false) EnrichmentStatus status,
                                           @RequestParam(required = false) EnrichmentTrigger trigger,
                                           @RequestParam(required = false) Integer limit) {
        return enrichment.recent(status, trigger, limit, callerResolver.current()).stream()
                .map(EnrichmentResponse::from).toList();
    }

    /** Every request made about this experience, newest first. */
    @GetMapping("/experiences/{reference}/enrichments")
    public List<EnrichmentResponse> history(@PathVariable String reference) {
        return enrichment.history(reference, callerResolver.current()).stream()
                .map(EnrichmentResponse::from).toList();
    }

    /**
     * Every weighing of this pain by an outside agent (PAIN_WEIGHT, ADR-053
     * amendment 2), newest first: suggestions on the pain, PROPOSED at 0.5,
     * never its confirmation. EdrakQi asks for them itself when a pain is
     * brought that is not on the list.
     */
    @GetMapping("/pains/{reference}/enrichments")
    public List<EnrichmentResponse> painHistory(@PathVariable String reference) {
        return enrichment.painHistory(reference, callerResolver.current()).stream()
                .map(EnrichmentResponse::from).toList();
    }

    /** Whether enrichment can be asked from here, whether EdrakQi asks on its own, and the queue. */
    @GetMapping("/enrichment/status")
    public EnrichmentService.Status status() {
        return enrichment.status();
    }

    public record ManufactureRequest(String name, String intent, String areaCode, String notes) {
    }

    /** Where the advisor says a suggestion is found: its words, to be shown as plain text. */
    public record SeenInResponse(String organisation, String country) {

        static List<SeenInResponse> of(List<EnrichmentService.Place> places) {
            return places.stream().map(p -> new SeenInResponse(p.organisation(), p.country())).toList();
        }
    }

    public record ProposedExperienceResponse(String ref, String code, String name, long version,
                                             List<SeenInResponse> seenIn) {
    }

    public record ProposedPainResponse(String ref, String statement, long version, List<SeenInResponse> seenIn) {
    }

    public record ProposedKnowledgeResponse(String ref, String title, long version, List<SeenInResponse> seenIn) {
    }

    public record ProposedTransactionPatternResponse(String ref, String name, long version,
                                                     List<SeenInResponse> seenIn) {
    }

    /**
     * One of Helix's suggestions the request filed ({@code SUG-}; owner, 18 October 2026): PAIN, EXPERIENCE,
     * KNOWLEDGE or TRANSACTION_PATTERN, in Helix's words. Never a proposal and never confirmable.
     */
    public record SuggestionResponse(String ref, String kind, String text, List<SeenInResponse> seenIn) {
    }

    /**
     * An outside agent's weighing of a pain: each judgement null when it made
     * none; {@code state} is always PROPOSED and {@code confidence} 0.5 — a
     * suggestion on the pain, never its confirmation.
     */
    public record PainWeightResponse(String painRef, long painVersion, String statement, Boolean reportedWorldwide,
                                     String importance, Boolean real, Boolean core, List<String> similarPains,
                                     String reasoning, String state, java.math.BigDecimal confidence,
                                     List<SeenInResponse> seenIn) {

        static List<PainWeightResponse> of(List<EnrichmentService.PainWeight> weights) {
            return weights.stream().map(w -> new PainWeightResponse(w.painRef(), w.painVersion(), w.statement(),
                    w.reportedWorldwide(), w.importance(), w.real(), w.core(), w.similarPains(), w.reasoning(),
                    w.state(), w.confidence(), SeenInResponse.of(w.seenIn()))).toList();
        }
    }

    /**
     * One request. {@code experienceRef} is null and {@code areaCode} set for
     * a draft (MANUFACTURE) and for a pain's weighing (PAIN_WEIGHT, which names
     * the pain in {@code painRef}); {@code areaCode} is null when an experience
     * is the subject.
     */
    public record EnrichmentResponse(String publicId, String kind, String trigger, String experienceRef,
                                     String areaCode, String endpoint, String tool, String status, String failure,
                                     String requestedBy, Instant requestedAt, Instant startedAt, Instant finishedAt,
                                     String externalThreadId, List<ProposedExperienceResponse> proposedExperiences,
                                     List<ProposedPainResponse> proposedPains,
                                     List<ProposedKnowledgeResponse> proposedKnowledge, int skipped, String painRef,
                                     List<ProposedTransactionPatternResponse> proposedTransactionPatterns,
                                     List<PainWeightResponse> painWeights, List<SuggestionResponse> suggestions) {

        static EnrichmentResponse from(EnrichmentService.Result r) {
            return new EnrichmentResponse(r.publicId(), r.kind(), r.trigger(), r.experienceRef(), r.areaCode(),
                    r.endpoint(), r.tool(), r.status(), r.failure(), r.requestedBy(), r.requestedAt(),
                    r.startedAt(), r.finishedAt(), r.externalThreadId(),
                    r.proposedExperiences().stream().map(e -> new ProposedExperienceResponse(e.ref(), e.code(),
                            e.name(), e.version(), SeenInResponse.of(e.seenIn()))).toList(),
                    r.proposedPains().stream().map(p -> new ProposedPainResponse(p.ref(), p.statement(),
                            p.version(), SeenInResponse.of(p.seenIn()))).toList(),
                    r.proposedKnowledge().stream().map(k -> new ProposedKnowledgeResponse(k.ref(), k.title(),
                            k.version(), SeenInResponse.of(k.seenIn()))).toList(),
                    r.skipped(), r.painRef(),
                    r.proposedTransactionPatterns().stream().map(t -> new ProposedTransactionPatternResponse(t.ref(),
                            t.name(), t.version(), SeenInResponse.of(t.seenIn()))).toList(),
                    PainWeightResponse.of(r.painWeights()),
                    r.suggestions().stream().map(s -> new SuggestionResponse(s.ref(), s.kind(), s.text(),
                            SeenInResponse.of(s.seenIn()))).toList());
        }
    }

    /**
     * A ceiling refusal: the REFUSED request in {@link EnrichmentResponse}'s
     * shape, so a console reads it as it reads any enrichment, with the error
     * fields an API error carries. {@code status} is the request's (REFUSED);
     * {@code httpStatus} is the answer's.
     */
    public record EnrichmentRefusal(String publicId, String kind, String trigger, String experienceRef,
                                    String areaCode, String endpoint, String tool, String status, String failure,
                                    String requestedBy, Instant requestedAt, Instant startedAt, Instant finishedAt,
                                    String externalThreadId, List<ProposedExperienceResponse> proposedExperiences,
                                    List<ProposedPainResponse> proposedPains,
                                    List<ProposedKnowledgeResponse> proposedKnowledge, int skipped,
                                    Instant timestamp, int httpStatus, String error, String message,
                                    String correlationId) {

        static EnrichmentRefusal from(EnrichmentService.Result r, HttpStatus http, String correlationId) {
            return new EnrichmentRefusal(r.publicId(), r.kind(), r.trigger(), r.experienceRef(), r.areaCode(),
                    r.endpoint(), r.tool(), r.status(), r.failure(), r.requestedBy(), r.requestedAt(),
                    r.startedAt(), r.finishedAt(), r.externalThreadId(), List.of(), List.of(), List.of(),
                    r.skipped(), Instant.now(), http.value(), http.getReasonPhrase(),
                    r.publicId() + ": " + r.failure(), correlationId);
        }
    }
}
