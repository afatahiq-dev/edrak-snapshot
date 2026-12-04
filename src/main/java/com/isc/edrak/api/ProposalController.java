package com.isc.edrak.api;

import com.isc.edrak.api.dto.AssignOwnerRequest;
import com.isc.edrak.api.dto.KnowledgeVersionResponse;
import com.isc.edrak.api.dto.ProposalFindingResponse;
import com.isc.edrak.api.dto.ProposalResponse;
import com.isc.edrak.api.dto.ValidationRequest;
import com.isc.edrak.ingestion.ProposalService;
import com.isc.edrak.ingestion.ProposalState;
import com.isc.edrak.security.CallerIdentityResolver;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * The validation queue and the decisions taken on it (specification
 * section 8.3).
 */
@RestController
@RequestMapping("/api/v1/proposals")
public class ProposalController {

    private final ProposalService proposalService;
    private final CallerIdentityResolver callerResolver;

    public ProposalController(ProposalService proposalService,
                              CallerIdentityResolver callerResolver) {
        this.proposalService = proposalService;
        this.callerResolver = callerResolver;
    }

    /** The queue. Defaults to what is still awaiting a decision. */
    @GetMapping
    public List<ProposalResponse> queue(
            @RequestParam(value = "state", required = false) ProposalState state,
            @RequestParam(value = "ownerFunction", required = false) String ownerFunction) {
        return proposalService.queue(state, ownerFunction, callerResolver.current()).stream()
                .map(ProposalResponse::from)
                .toList();
    }

    @GetMapping("/{publicId}")
    public ProposalResponse get(@PathVariable String publicId) {
        return ProposalResponse.from(proposalService.require(publicId));
    }

    /** What screening noticed about this proposal, for the validator to weigh. */
    @GetMapping("/{publicId}/findings")
    public List<ProposalFindingResponse> findings(@PathVariable String publicId) {
        var proposal = proposalService.require(publicId);
        return proposalService.findingsOf(proposal).stream()
                .map(ProposalFindingResponse::from)
                .toList();
    }

    @PostMapping("/{publicId}/assign-owner")
    public ProposalResponse assignOwner(@PathVariable String publicId,
                                        @Valid @RequestBody AssignOwnerRequest request) {
        return ProposalResponse.from(proposalService.assignOwner(
                publicId, request.ownerFunction(), callerResolver.current()));
    }

    /** Promotes the proposal into canonical memory and returns what it became. */
    @PostMapping("/{publicId}/confirm")
    public KnowledgeVersionResponse confirm(@PathVariable String publicId,
                                            @Valid @RequestBody ValidationRequest request) {
        return KnowledgeVersionResponse.from(
                proposalService.confirm(publicId, request.reason(), callerResolver.current()));
    }

    @PostMapping("/{publicId}/reject")
    public ProposalResponse reject(@PathVariable String publicId,
                                   @Valid @RequestBody ValidationRequest request) {
        return ProposalResponse.from(
                proposalService.reject(publicId, request.reason(), callerResolver.current()));
    }
}
