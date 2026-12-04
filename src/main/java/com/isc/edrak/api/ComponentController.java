package com.isc.edrak.api;

import com.isc.edrak.component.ComponentComposition;
import com.isc.edrak.component.ComponentRegister;
import com.isc.edrak.component.ComponentVersion;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.security.CallerIdentityResolver;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Components over HTTP (BAIP-001 §5.1; D-2, decided by Architecture on
 * 14 October 2026; ADR-059). A component is proposed by EdrakQi on the record
 * of a directed session; a person decides it here.
 *
 * <table>
 *   <tr><td>GET /api/v1/components</td><td>read: confirmed (default), or {@code state=PROPOSED}: what the caller could decide; optionally {@code domain}</td></tr>
 *   <tr><td>GET /{ref}</td><td>read: the component, its versions and its COMPOSES edges</td></tr>
 *   <tr><td>POST /{ref}/versions/{v}/confirm</td><td>a person with validate authority over the domain</td></tr>
 *   <tr><td>POST /{ref}/versions/{v}/reject</td><td>the same, with a reason</td></tr>
 *   <tr><td>POST /{ref}/compositions/{EXP-…}/confirm</td><td>a person with authority over the component's and the experience's domains, once the component is confirmed</td></tr>
 *   <tr><td>POST /{ref}/compositions/{EXP-…}/reject</td><td>the same, with a reason</td></tr>
 * </table>
 *
 * <p>Thin on purpose: every rule is the register's.
 */
@RestController
@RequestMapping("/api/v1/components")
public class ComponentController {

    private final ComponentRegister register;
    private final CallerIdentityResolver callerResolver;

    public ComponentController(ComponentRegister register, CallerIdentityResolver callerResolver) {
        this.register = register;
        this.callerResolver = callerResolver;
    }

    /**
     * One wording of a component.
     *
     * @param ref      {@code COMP-…}
     * @param domain   the domain it is PART_OF
     * @param state    the version's lifecycle state
     * @param origin   where it was proposed (DIRECTED_SESSION) and {@code originRef}, the session
     */
    public record ComponentResponse(String ref, long version, String state, String domain, String name,
                                    String boundary, String ownerFunction, List<String> people,
                                    String classification, String origin, String originRef, String proposedBy,
                                    Instant proposedAt, String validatedBy, Instant validatedAt,
                                    String rejectionReason, String contentHash, boolean retired) {

        static ComponentResponse from(ComponentVersion v) {
            var c = v.getComponent();
            return new ComponentResponse(c.getPublicId(), v.getVersion(), v.getState().name(), c.getDomainCode(),
                    v.getName(), v.getBoundary(), v.getOwnerFunction(), v.getPeople(), v.getClassification().name(),
                    v.getOrigin().name(), v.getOriginRef(), v.getProposedBy(), v.getProposedAt(), v.getValidatedBy(),
                    v.getValidatedAt(), v.getRejectionReason(), v.getContentHash(), c.isArchived());
        }
    }

    /** A COMPOSES edge: the experience is lived in the component. */
    public record CompositionResponse(String component, String experience, String state, List<String> affectedAreas,
                                      Map<String, Object> evidence, String originRef, String proposedBy,
                                      Instant proposedAt, String decidedBy, Instant decidedAt, String decisionReason) {

        static CompositionResponse from(ComponentComposition x) {
            return new CompositionResponse(x.getComponent().getPublicId(), x.getExperiencePublicId(),
                    x.getState().name(), x.getAffectedAreaCodes(), x.getEvidence(), x.getOriginRef(),
                    x.getProposedBy(), x.getProposedAt(), x.getDecidedBy(), x.getDecidedAt(), x.getDecisionReason());
        }
    }

    public record ComponentDetailResponse(ComponentResponse current, List<ComponentResponse> versions,
                                          List<CompositionResponse> compositions) {
    }

    /** @param acceptUnresolvedEvidence the second press: confirm over quotes no sealed statement holds yet */
    public record DecisionRequest(String reason, Boolean acceptUnresolvedEvidence) {
    }

    @GetMapping
    public List<ComponentResponse> list(@RequestParam(name = "state", required = false) String state,
                                        @RequestParam(name = "domain", required = false) String domain) {
        var wanted = state == null || state.isBlank() ? LifecycleState.CONFIRMED
                : switch (state.strip().toUpperCase(Locale.ROOT)) {
                    case "CONFIRMED" -> LifecycleState.CONFIRMED;
                    case "PROPOSED" -> LifecycleState.PROPOSED;
                    default -> throw new IllegalArgumentException("state is CONFIRMED or PROPOSED, not " + state + ".");
                };
        return register.list(wanted, domain, callerResolver.current()).stream().map(ComponentResponse::from).toList();
    }

    /** Proposed COMPOSES edges of confirmed components the caller could decide. */
    @GetMapping("/compositions")
    public List<CompositionResponse> compositionsForReview() {
        return register.compositionsForReview(callerResolver.current()).stream()
                .map(CompositionResponse::from).toList();
    }

    @GetMapping("/{ref}")
    public ComponentDetailResponse get(@PathVariable String ref) {
        var caller = callerResolver.current();
        var current = ComponentResponse.from(register.require(ref, caller));
        var versions = register.versions(ref, caller).stream().map(ComponentResponse::from).toList();
        var compositions = register.compositions(ref, caller).stream().map(CompositionResponse::from).toList();
        return new ComponentDetailResponse(current, versions, compositions);
    }

    @PostMapping("/{ref}/versions/{version}/confirm")
    public ComponentResponse confirm(@PathVariable String ref, @PathVariable long version,
                                     @RequestBody(required = false) DecisionRequest request) {
        return ComponentResponse.from(register.confirm(ref, version, request == null ? null : request.reason(),
                request != null && Boolean.TRUE.equals(request.acceptUnresolvedEvidence()), callerResolver.current()));
    }

    @PostMapping("/{ref}/versions/{version}/reject")
    public ComponentResponse reject(@PathVariable String ref, @PathVariable long version,
                                    @RequestBody(required = false) DecisionRequest request) {
        return ComponentResponse.from(register.reject(ref, version, request == null ? null : request.reason(),
                callerResolver.current()));
    }

    @PostMapping("/{ref}/compositions/{experience}/confirm")
    public CompositionResponse confirmComposition(@PathVariable String ref, @PathVariable String experience,
                                                  @RequestBody(required = false) DecisionRequest request) {
        return CompositionResponse.from(register.confirmComposition(ref, experience,
                request == null ? null : request.reason(),
                request != null && Boolean.TRUE.equals(request.acceptUnresolvedEvidence()), callerResolver.current()));
    }

    @PostMapping("/{ref}/compositions/{experience}/reject")
    public CompositionResponse rejectComposition(@PathVariable String ref, @PathVariable String experience,
                                                 @RequestBody(required = false) DecisionRequest request) {
        return CompositionResponse.from(register.rejectComposition(ref, experience,
                request == null ? null : request.reason(), callerResolver.current()));
    }
}
