package com.isc.edrak.api;

import com.isc.edrak.api.dto.KnowledgeVersionResponse;
import com.isc.edrak.consolidation.ConsolidationService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The consolidation review (ADR-040): what is ready, what is noise, what was never learned from. */
@RestController
@RequestMapping("/api/v1/consolidation")
public class ConsolidationController {

    private final ConsolidationService consolidation;
    private final CallerIdentityResolver callerResolver;

    public ConsolidationController(ConsolidationService consolidation, CallerIdentityResolver callerResolver) {
        this.consolidation = consolidation;
        this.callerResolver = callerResolver;
    }

    @GetMapping
    public ConsolidationService.Report review() {
        var caller = callerResolver.current();
        if (!caller.mayReadProposals()) {
            throw new NotAuthorizedException("The consolidation review reads proposals; it needs the propose or validate scope.");
        }
        return consolidation.review(caller);
    }

    /** Proposes knowledge from a ready learning; the proposal, not the truth. */
    @PostMapping("/learnings/{publicId}/promote")
    public KnowledgeVersionResponse promote(@PathVariable String publicId) {
        return KnowledgeVersionResponse.from(consolidation.promote(publicId, callerResolver.current()));
    }
}
