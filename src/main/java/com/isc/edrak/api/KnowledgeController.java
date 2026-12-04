package com.isc.edrak.api;

import com.isc.edrak.api.dto.KnowledgeListItemResponse;
import com.isc.edrak.api.dto.KnowledgeVersionResponse;
import com.isc.edrak.api.dto.ProposeKnowledgeRequest;
import com.isc.edrak.api.dto.ValidationRequest;
import com.isc.edrak.knowledge.KnowledgeLifecycleService;
import com.isc.edrak.knowledge.KnowledgeQueryService;
import com.isc.edrak.provenance.ProvenanceReference;
import com.isc.edrak.provenance.ProvenanceService;
import com.isc.edrak.security.CallerIdentityResolver;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Admin API for governed knowledge (Sprint 1 item 10).
 *
 * <p>The controller holds no governance rule of its own: it resolves the
 * caller, delegates, and maps the result. Every authority decision lives in
 * {@link com.isc.edrak.governance.AuthorityService} so that the later MCP
 * server (M5) enforces exactly the same rules over a different transport.
 */
@RestController
@RequestMapping("/api/v1/knowledge")
public class KnowledgeController {

    private final KnowledgeLifecycleService lifecycleService;
    private final KnowledgeQueryService queryService;
    private final ProvenanceService provenanceService;
    private final CallerIdentityResolver callerResolver;
    private final com.isc.edrak.standing.StandingService standingService;

    public KnowledgeController(KnowledgeLifecycleService lifecycleService,
                               KnowledgeQueryService queryService,
                               ProvenanceService provenanceService,
                               com.isc.edrak.standing.StandingService standingService,
                               CallerIdentityResolver callerResolver) {
        this.standingService = standingService;
        this.lifecycleService = lifecycleService;
        this.queryService = queryService;
        this.provenanceService = provenanceService;
        this.callerResolver = callerResolver;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public KnowledgeVersionResponse propose(
            @Valid @RequestBody ProposeKnowledgeRequest request) {
        var proposed = lifecycleService.propose(request.toCommand(), callerResolver.current());
        return KnowledgeVersionResponse.from(proposed);
    }

    @PostMapping("/{publicId}/versions")
    @ResponseStatus(HttpStatus.CREATED)
    public KnowledgeVersionResponse proposeNewVersion(
            @PathVariable String publicId,
            @Valid @RequestBody ProposeKnowledgeRequest request) {
        var proposed = lifecycleService.proposeNewVersion(
                publicId, request.toCommand(), callerResolver.current());
        return KnowledgeVersionResponse.from(proposed);
    }

    @PostMapping("/{publicId}/versions/{version}/confirm")
    public KnowledgeVersionResponse confirm(@PathVariable String publicId,
                                            @PathVariable long version,
                                            @Valid @RequestBody ValidationRequest request) {
        return KnowledgeVersionResponse.from(lifecycleService.confirm(publicId, version,
                request.reason(), request.acceptsUnresolvedEvidence(), callerResolver.current()));
    }

    @PostMapping("/{publicId}/versions/{version}/reject")
    public KnowledgeVersionResponse reject(@PathVariable String publicId,
                                           @PathVariable long version,
                                           @Valid @RequestBody ValidationRequest request) {
        return KnowledgeVersionResponse.from(
                lifecycleService.reject(publicId, version, request.reason(), callerResolver.current()));
    }

    @PostMapping("/{publicId}/versions/{version}/archive")
    public KnowledgeVersionResponse archive(@PathVariable String publicId,
                                            @PathVariable long version,
                                            @Valid @RequestBody ValidationRequest request) {
        return KnowledgeVersionResponse.from(
                lifecycleService.archive(publicId, version, request.reason(), callerResolver.current()));
    }

    /**
     * What the enterprise holds, newest first.
     *
     * <p>The counterpart to the ingestion list: one shows what went in, this
     * shows what survived governance and became institutional truth. With no
     * {@code state} it is exactly that, CONFIRMED only, as it always was.
     *
     * <p>{@code state} (CONFIRMED, PROPOSED, SUPERSEDED, REJECTED, ARCHIVED or
     * ALL) widens it to every state the caller may see: proposed, rejected and
     * archived versions only for a caller who may read proposals, and nothing
     * above the caller's clearance. {@code q} matches title, content or id as
     * a reader reads them (ADR-062): every word must be found, in any order,
     * regardless of case, Arabic vowel marks, alef/ya/ta-marbuta forms,
     * Arabic-Indic digits and Latin accents; {@code domain} and
     * {@code proposedBy} narrow it;
     * {@code limit} (at most 500) and {@code offset} page it.
     */
    @GetMapping
    public List<KnowledgeListItemResponse> confirmed(
            @RequestParam(value = "limit", defaultValue = "50") int limit,
            @RequestParam(value = "offset", defaultValue = "0") long offset,
            @RequestParam(value = "state", required = false) String state,
            @RequestParam(value = "q", required = false) String q,
            @RequestParam(value = "domain", required = false) String domain,
            @RequestParam(value = "proposedBy", required = false) String proposedBy) {
        var filter = new KnowledgeQueryService.BrowseFilter(state, q, domain, proposedBy);
        return queryService.browse(callerResolver.current(), filter, limit, offset).stream()
                .map(KnowledgeListItemResponse::from)
                .toList();
    }

    /**
     * How many versions per state the list above would page through, for the
     * same caller and the same {@code q}, {@code domain} and {@code proposedBy};
     * and who proposed what the caller may see. A state the caller may not see
     * is absent, not zero.
     */
    @GetMapping("/counts")
    public KnowledgeQueryService.StateCounts counts(
            @RequestParam(value = "q", required = false) String q,
            @RequestParam(value = "domain", required = false) String domain,
            @RequestParam(value = "proposedBy", required = false) String proposedBy) {
        return queryService.counts(callerResolver.current(),
                new KnowledgeQueryService.BrowseFilter(null, q, domain, proposedBy));
    }

    @GetMapping("/{publicId}")
    public KnowledgeVersionResponse current(@PathVariable String publicId) {
        return KnowledgeVersionResponse.from(
                queryService.currentConfirmed(publicId, callerResolver.current()));
    }

    @GetMapping("/{publicId}/versions/{version}")
    public KnowledgeVersionResponse exactVersion(@PathVariable String publicId,
                                                 @PathVariable long version) {
        return KnowledgeVersionResponse.from(
                queryService.exactVersion(publicId, version, callerResolver.current()));
    }

    /** How this belief stands today (ADR-039): authority, currency, reliance, challenge, corroboration, verdict. */
    @GetMapping("/{publicId}/standing")
    public com.isc.edrak.standing.StandingService.Standing standing(@PathVariable String publicId) {
        // The read is gated by the version's clearance, exactly as the direct
        // read is; what the standing names besides it is gated inside, per object.
        var caller = callerResolver.current();
        queryService.currentConfirmed(publicId, caller);
        return standingService.of(publicId, caller);
    }

    @GetMapping("/{publicId}/history")
    public List<KnowledgeVersionResponse> history(@PathVariable String publicId) {
        return queryService.history(publicId, callerResolver.current()).stream()
                .map(KnowledgeVersionResponse::from)
                .toList();
    }

    @GetMapping("/{publicId}/versions/{version}/provenance")
    public List<ProvenanceReference> provenance(@PathVariable String publicId,
                                                @PathVariable long version) {
        var knowledgeVersion = queryService.exactVersion(publicId, version, callerResolver.current());
        return provenanceService.traceEvidence(knowledgeVersion);
    }

}
