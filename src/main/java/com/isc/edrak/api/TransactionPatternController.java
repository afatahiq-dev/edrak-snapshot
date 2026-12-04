package com.isc.edrak.api;

import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.security.CallerIdentityResolver;
import com.isc.edrak.transaction.ProposeTransactionPatternCommand;
import com.isc.edrak.transaction.TransactionEvidence;
import com.isc.edrak.transaction.TransactionPatternRegister;
import com.isc.edrak.transaction.TransactionShape;
import com.isc.edrak.transaction.TransactionViews;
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
 * Transaction patterns over HTTP (ADR-070). Anyone holding {@code edrak.propose}
 * proposes; a person with authority over every one of its domains decides.
 *
 * <table>
 *   <tr><td>POST /api/v1/transaction-patterns</td><td>propose (origin follows the caller)</td></tr>
 *   <tr><td>GET /api/v1/transaction-patterns</td><td>read: narrowed by {@code domain}, {@code experience}, {@code service}, {@code q}; or {@code state=PROPOSED}: what the caller could decide</td></tr>
 *   <tr><td>GET /{ref}</td><td>read: the pattern and its versions</td></tr>
 *   <tr><td>POST /{ref}/versions/{v}/confirm</td><td>a person with validate authority over every domain</td></tr>
 *   <tr><td>POST /{ref}/versions/{v}/reject</td><td>the same, with a reason</td></tr>
 * </table>
 *
 * <p>Thin on purpose: every rule is the register's.
 */
@RestController
@RequestMapping("/api/v1/transaction-patterns")
public class TransactionPatternController {

    private final TransactionPatternRegister register;
    private final CallerIdentityResolver callerResolver;

    public TransactionPatternController(TransactionPatternRegister register, CallerIdentityResolver callerResolver) {
        this.register = register;
        this.callerResolver = callerResolver;
    }

    /** A proposal; the origin follows the caller, so it is not in the body. */
    public record ProposeRequest(String name, String summary, List<String> domainCodes,
                                 List<TransactionShape.Party> parties, List<TransactionShape.Exchange> exchanges,
                                 List<TransactionShape.Step> steps, String moneyFlow, String settlement,
                                 List<String> trustRules, List<String> disputeRules,
                                 List<TransactionShape.RiskCarrier> riskCarriers, List<String> seenIn,
                                 List<String> experienceRefs, List<String> serviceRefs, List<String> sourceQuotes,
                                 List<String> turns, Classification classification, String originRef) {
    }

    public record PatternDetailResponse(TransactionViews.Pattern current, List<TransactionViews.Pattern> versions) {
    }

    /** @param acceptUnresolvedEvidence the second press: confirm over quotes no sealed statement holds yet */
    public record DecisionRequest(String reason, Boolean acceptUnresolvedEvidence) {
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public TransactionPatternRegister.Proposed propose(@RequestBody ProposeRequest r) {
        return register.propose(new ProposeTransactionPatternCommand(r.name(), r.summary(), r.domainCodes(),
                r.parties(), r.exchanges(), r.steps(), r.moneyFlow(), r.settlement(), r.trustRules(),
                r.disputeRules(), r.riskCarriers(), r.seenIn(), r.experienceRefs(), r.serviceRefs(),
                r.classification(), null, r.originRef(), null, new TransactionEvidence(r.sourceQuotes(), r.turns())),
                callerResolver.current());
    }

    @GetMapping
    public List<TransactionViews.Pattern> list(@RequestParam(name = "state", required = false) String state,
                                               @RequestParam(name = "domain", required = false) String domain,
                                               @RequestParam(name = "experience", required = false) String experience,
                                               @RequestParam(name = "service", required = false) String service,
                                               @RequestParam(name = "q", required = false) String q,
                                               @RequestParam(name = "limit", required = false) Integer limit) {
        var caller = callerResolver.current();
        var wanted = state == null || state.isBlank() ? null : switch (state.strip().toUpperCase(Locale.ROOT)) {
            case "CONFIRMED" -> LifecycleState.CONFIRMED;
            case "PROPOSED" -> LifecycleState.PROPOSED;
            default -> throw new IllegalArgumentException("state is CONFIRMED or PROPOSED, not " + state + ".");
        };
        if (wanted == LifecycleState.PROPOSED) {
            return register.listForReview(caller).stream().map(TransactionViews.Pattern::from).toList();
        }
        return register.recall(new TransactionPatternRegister.Filter(domain, experience, service, q, limit), caller)
                .stream().filter(v -> wanted == null || v.getState() == wanted)
                .map(TransactionViews.Pattern::from).toList();
    }

    @GetMapping("/{ref}")
    public PatternDetailResponse get(@PathVariable String ref) {
        var caller = callerResolver.current();
        return new PatternDetailResponse(TransactionViews.Pattern.from(register.require(ref, caller)),
                register.versions(ref, caller).stream().map(TransactionViews.Pattern::from).toList());
    }

    @PostMapping("/{ref}/versions/{version}/confirm")
    public TransactionViews.Pattern confirm(@PathVariable String ref, @PathVariable long version,
                                            @RequestBody(required = false) DecisionRequest request) {
        return TransactionViews.Pattern.from(register.confirm(ref, version, request == null ? null : request.reason(),
                request != null && Boolean.TRUE.equals(request.acceptUnresolvedEvidence()), callerResolver.current()));
    }

    @PostMapping("/{ref}/versions/{version}/reject")
    public TransactionViews.Pattern reject(@PathVariable String ref, @PathVariable long version,
                                           @RequestBody(required = false) DecisionRequest request) {
        return TransactionViews.Pattern.from(register.reject(ref, version, request == null ? null : request.reason(),
                callerResolver.current()));
    }
}
