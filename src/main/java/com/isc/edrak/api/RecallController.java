package com.isc.edrak.api;

import com.isc.edrak.api.dto.RecallRequest;
import com.isc.edrak.limits.RecallRateLimiter;
import com.isc.edrak.recall.RecallEngine;
import com.isc.edrak.recall.RecallResponse;
import com.isc.edrak.security.CallerIdentityResolver;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Governed hybrid recall (specification section 11).
 *
 * <p>POST rather than GET: a recall request carries a natural-language question
 * and a filter set, and questions are not URLs. It is also the shape the
 * {@code edrak.recall} MCP tool of section 16 will wrap at M5, so the contract
 * agents eventually see is the one being exercised now.
 */
@RestController
@RequestMapping("/api/v1/recall")
public class RecallController {

    private final RecallEngine recallEngine;
    private final RecallRateLimiter rateLimiter;
    private final CallerIdentityResolver callerResolver;

    public RecallController(RecallEngine recallEngine, RecallRateLimiter rateLimiter,
                            CallerIdentityResolver callerResolver) {
        this.recallEngine = recallEngine;
        this.rateLimiter = rateLimiter;
        this.callerResolver = callerResolver;
    }

    @PostMapping
    @ApiResponse(responseCode = "200", description = "The governed recall: canonical objects the caller "
            + "is cleared to read, with conflicts and warnings.")
    @ApiResponse(responseCode = "429",
            description = "The caller recalled faster than their credential allows (edrak.limits.recall). "
                    + "Retry-After says when a permit exists; the refusal is audited as RECALL_RATE_LIMITED.",
            content = @Content(mediaType = "application/json",
                    schema = @Schema(ref = "#/components/schemas/ApiError")))
    public RecallResponse recall(@Valid @RequestBody RecallRequest request) {
        var caller = callerResolver.current();
        // Threat-model gap 6: a permit per credential before the engine runs;
        // what the engine answers is untouched.
        rateLimiter.acquire(caller, "rest:recall");
        return recallEngine.recall(request.toQuery(), caller);
    }
}
