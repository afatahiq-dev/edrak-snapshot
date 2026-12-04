package com.isc.edrak.api;

import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.security.CallerIdentityResolver;
import com.isc.edrak.transaction.ProposeServiceCommand;
import com.isc.edrak.transaction.ServiceRegister;
import com.isc.edrak.transaction.TransactionEvidence;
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
 * Services over HTTP (ADR-070). Anyone holding {@code edrak.propose} proposes;
 * a person with authority over its domain decides.
 *
 * <table>
 *   <tr><td>POST /api/v1/services</td><td>propose (origin follows the caller)</td></tr>
 *   <tr><td>GET /api/v1/services</td><td>read: narrowed by {@code domain}, {@code experience}, {@code component}, {@code q}; or {@code state=PROPOSED}: what the caller could decide</td></tr>
 *   <tr><td>GET /{ref}</td><td>read: the service and its versions</td></tr>
 *   <tr><td>POST /{ref}/versions/{v}/confirm</td><td>a person with validate authority over the domain</td></tr>
 *   <tr><td>POST /{ref}/versions/{v}/reject</td><td>the same, with a reason</td></tr>
 * </table>
 */
@RestController
@RequestMapping("/api/v1/services")
public class ServiceController {

    private final ServiceRegister register;
    private final CallerIdentityResolver callerResolver;

    public ServiceController(ServiceRegister register, CallerIdentityResolver callerResolver) {
        this.register = register;
        this.callerResolver = callerResolver;
    }

    public record ProposeRequest(String name, String description, String domainCode, String componentRef,
                                 List<String> experienceRefs, List<String> capabilityRefs, List<String> sourceQuotes,
                                 List<String> turns, Classification classification, String originRef) {
    }

    public record ServiceDetailResponse(TransactionViews.Service current, List<TransactionViews.Service> versions) {
    }

    /** @param acceptUnresolvedEvidence the second press: confirm over quotes no sealed statement holds yet */
    public record DecisionRequest(String reason, Boolean acceptUnresolvedEvidence) {
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ServiceRegister.Proposed propose(@RequestBody ProposeRequest r) {
        return register.propose(new ProposeServiceCommand(r.name(), r.description(), r.domainCode(), r.componentRef(),
                r.experienceRefs(), r.capabilityRefs(), r.classification(), null, r.originRef(), null,
                new TransactionEvidence(r.sourceQuotes(), r.turns())), callerResolver.current());
    }

    @GetMapping
    public List<TransactionViews.Service> list(@RequestParam(name = "state", required = false) String state,
                                               @RequestParam(name = "domain", required = false) String domain,
                                               @RequestParam(name = "experience", required = false) String experience,
                                               @RequestParam(name = "component", required = false) String component,
                                               @RequestParam(name = "q", required = false) String q,
                                               @RequestParam(name = "limit", required = false) Integer limit) {
        var caller = callerResolver.current();
        var wanted = state == null || state.isBlank() ? null : switch (state.strip().toUpperCase(Locale.ROOT)) {
            case "CONFIRMED" -> LifecycleState.CONFIRMED;
            case "PROPOSED" -> LifecycleState.PROPOSED;
            default -> throw new IllegalArgumentException("state is CONFIRMED or PROPOSED, not " + state + ".");
        };
        if (wanted == LifecycleState.PROPOSED) {
            return register.listForReview(caller).stream().map(TransactionViews.Service::from).toList();
        }
        return register.recall(new ServiceRegister.Filter(domain, experience, component, q, limit), caller).stream()
                .filter(v -> wanted == null || v.getState() == wanted).map(TransactionViews.Service::from).toList();
    }

    @GetMapping("/{ref}")
    public ServiceDetailResponse get(@PathVariable String ref) {
        var caller = callerResolver.current();
        return new ServiceDetailResponse(TransactionViews.Service.from(register.require(ref, caller)),
                register.versions(ref, caller).stream().map(TransactionViews.Service::from).toList());
    }

    @PostMapping("/{ref}/versions/{version}/confirm")
    public TransactionViews.Service confirm(@PathVariable String ref, @PathVariable long version,
                                            @RequestBody(required = false) DecisionRequest request) {
        return TransactionViews.Service.from(register.confirm(ref, version, request == null ? null : request.reason(),
                request != null && Boolean.TRUE.equals(request.acceptUnresolvedEvidence()), callerResolver.current()));
    }

    @PostMapping("/{ref}/versions/{version}/reject")
    public TransactionViews.Service reject(@PathVariable String ref, @PathVariable long version,
                                           @RequestBody(required = false) DecisionRequest request) {
        return TransactionViews.Service.from(register.reject(ref, version, request == null ? null : request.reason(),
                callerResolver.current()));
    }
}
