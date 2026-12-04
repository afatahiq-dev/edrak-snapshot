package com.isc.edrak.api;

import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.security.CallerIdentityResolver;
import com.isc.edrak.solution.ProposeSolutionCommand;
import com.isc.edrak.solution.SolutionEvidence;
import com.isc.edrak.solution.SolutionKind;
import com.isc.edrak.solution.SolutionRegister;
import com.isc.edrak.solution.SolutionViews;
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
import java.util.Locale;

/**
 * Solutions over HTTP (ADR-071). Anyone holding {@code edrak.propose}
 * proposes; a person with authority over the pain's area decides.
 *
 * <table>
 *   <tr><td>POST /api/v1/solutions</td><td>propose (origin follows the caller)</td></tr>
 *   <tr><td>GET /api/v1/solutions</td><td>read: narrowed by {@code pain}, {@code experience}, {@code q}; or {@code state=PROPOSED}: what the caller could decide</td></tr>
 *   <tr><td>GET /{ref}</td><td>read: the solution and its versions</td></tr>
 *   <tr><td>POST /{ref}/versions/{v}/confirm</td><td>a person with validate authority over the pain's area</td></tr>
 *   <tr><td>POST /{ref}/versions/{v}/reject</td><td>the same, with a reason</td></tr>
 * </table>
 *
 * <p>Thin on purpose: every rule is the register's.
 */
@RestController
@RequestMapping("/api/v1/solutions")
public class SolutionController {

    private final SolutionRegister register;
    private final CallerIdentityResolver callerResolver;

    public SolutionController(SolutionRegister register, CallerIdentityResolver callerResolver) {
        this.register = register;
        this.callerResolver = callerResolver;
    }

    /** A proposal; the origin follows the caller, so it is not in the body. */
    public record ProposeRequest(String painRef, String experienceRef, SolutionKind kind, String title,
                                 String summary, String howItRemovesThePain, List<String> steps,
                                 List<String> capabilityRefs, List<String> serviceRefs,
                                 List<String> transactionPatternRefs, String expectedOutcome, String proposedFor,
                                 List<String> sourceQuotes, List<String> turns, Classification classification,
                                 String sessionId) {
    }

    public record SolutionDetailResponse(SolutionViews.Solution current, List<SolutionViews.Solution> versions) {
    }

    /** @param acceptUnresolvedEvidence the second press: confirm over quotes no sealed statement holds yet */
    public record DecisionRequest(String reason, Boolean acceptUnresolvedEvidence) {
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public SolutionRegister.Proposed propose(@RequestBody ProposeRequest r) {
        return register.propose(new ProposeSolutionCommand(r.painRef(), r.experienceRef(), r.kind(), r.title(),
                r.summary(), r.howItRemovesThePain(), r.steps(), r.capabilityRefs(), r.serviceRefs(),
                r.transactionPatternRefs(), r.expectedOutcome(), r.proposedFor(), r.classification(), null, null,
                r.sessionId(), new SolutionEvidence(r.sourceQuotes(), r.turns())), callerResolver.current());
    }

    @GetMapping
    public List<SolutionViews.Solution> list(@RequestParam(name = "state", required = false) String state,
                                             @RequestParam(name = "pain", required = false) String pain,
                                             @RequestParam(name = "experience", required = false) String experience,
                                             @RequestParam(name = "q", required = false) String q,
                                             @RequestParam(name = "limit", required = false) Integer limit) {
        var caller = callerResolver.current();
        var wanted = state == null || state.isBlank() ? null : switch (state.strip().toUpperCase(Locale.ROOT)) {
            case "CONFIRMED" -> LifecycleState.CONFIRMED;
            case "PROPOSED" -> LifecycleState.PROPOSED;
            default -> throw new IllegalArgumentException("state is CONFIRMED or PROPOSED, not " + state + ".");
        };
        if (wanted == LifecycleState.PROPOSED) {
            return register.listForReview(caller).stream().map(SolutionViews.Solution::from).toList();
        }
        return register.recall(new SolutionRegister.Filter(pain, experience, q, limit), caller).stream()
                .filter(v -> wanted == null || v.getState() == wanted).map(SolutionViews.Solution::from).toList();
    }

    @GetMapping("/{ref}")
    public SolutionDetailResponse get(@PathVariable String ref) {
        var caller = callerResolver.current();
        return new SolutionDetailResponse(SolutionViews.Solution.from(register.require(ref, caller)),
                register.versions(ref, caller).stream().map(SolutionViews.Solution::from).toList());
    }

    @PostMapping("/{ref}/versions/{version}/confirm")
    public SolutionViews.Solution confirm(@PathVariable String ref, @PathVariable long version,
                                          @RequestBody(required = false) DecisionRequest request) {
        return SolutionViews.Solution.from(register.confirm(ref, version, request == null ? null : request.reason(),
                request != null && Boolean.TRUE.equals(request.acceptUnresolvedEvidence()), callerResolver.current()));
    }

    @PostMapping("/{ref}/versions/{version}/reject")
    public SolutionViews.Solution reject(@PathVariable String ref, @PathVariable long version,
                                         @RequestBody(required = false) DecisionRequest request) {
        return SolutionViews.Solution.from(register.reject(ref, version, request == null ? null : request.reason(),
                callerResolver.current()));
    }
}
