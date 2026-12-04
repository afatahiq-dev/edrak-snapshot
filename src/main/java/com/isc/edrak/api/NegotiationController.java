package com.isc.edrak.api;

import com.isc.edrak.negotiation.CandidateDraft;
import com.isc.edrak.negotiation.NegotiationService;
import com.isc.edrak.negotiation.NegotiationStore;
import com.isc.edrak.security.CallerIdentityResolver;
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
 * Negotiations over HTTP (fix 4, ADR-074). The parties — Labeeb and Nawaar —
 * move over MCP; a person reads, opens one on a draft, and withdraws one.
 * What the parties agree is decided as an experience version, on its own
 * routes and "What needs you", never here.
 *
 * <table>
 *   <tr><td>GET /api/v1/negotiations</td><td>read: narrowed by {@code state} and {@code pain}; each with the
 *       pain's words, the round limit and every party's position on the current round</td></tr>
 *   <tr><td>GET /{ref}</td><td>read: rounds, moves and notices, and the same positions</td></tr>
 *   <tr><td>POST /api/v1/negotiations</td><td>a person opens one on a draft (never an agent)</td></tr>
 *   <tr><td>POST /{ref}/withdraw</td><td>a person, with a reason (never an agent)</td></tr>
 * </table>
 */
@RestController
@RequestMapping("/api/v1/negotiations")
public class NegotiationController {

    private final NegotiationService service;
    private final CallerIdentityResolver callerResolver;

    public NegotiationController(NegotiationService service, CallerIdentityResolver callerResolver) {
        this.service = service;
        this.callerResolver = callerResolver;
    }

    /** @param opportunityRef the opportunity it is about, if any (OPP-) */
    public record OpenRequest(CandidateDraft draft, String opportunityRef) {
    }

    public record WithdrawRequest(String reason) {
    }

    @GetMapping
    public List<NegotiationService.Summary> list(@RequestParam(name = "state", required = false) String state,
                                                 @RequestParam(name = "pain", required = false) String pain,
                                                 @RequestParam(name = "limit", required = false) Integer limit,
                                                 @RequestParam(name = "offset", required = false) Long offset) {
        if (offset != null && offset < 0) {
            throw new IllegalArgumentException("offset must be 0 or more.");
        }
        return service.summaries(state, pain, limit, offset == null ? 0 : offset, callerResolver.current());
    }

    /** How many negotiations the same filter holds in all, as the caller may read them. */
    @GetMapping("/count")
    public java.util.Map<String, Long> count(@RequestParam(name = "state", required = false) String state,
                                             @RequestParam(name = "pain", required = false) String pain) {
        return java.util.Map.of("total", service.count(state, pain, callerResolver.current()));
    }

    @GetMapping("/{ref}")
    public NegotiationService.Detail get(@PathVariable String ref) {
        return service.detail(ref, callerResolver.current());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public NegotiationService.Detail open(@RequestBody OpenRequest request) {
        var caller = callerResolver.current();
        var row = service.open(request.draft(), request.opportunityRef(), caller);
        return service.detail(row.publicId(), caller);
    }

    @PostMapping("/{ref}/withdraw")
    public NegotiationStore.Row withdraw(@PathVariable String ref,
                                         @RequestBody(required = false) WithdrawRequest request) {
        return service.withdraw(ref, request == null ? null : request.reason(), callerResolver.current());
    }
}
