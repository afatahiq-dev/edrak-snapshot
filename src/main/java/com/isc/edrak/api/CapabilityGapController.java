package com.isc.edrak.api;

import com.isc.edrak.capabilitygap.CapabilityGap;
import com.isc.edrak.capabilitygap.CapabilityGapService;
import com.isc.edrak.security.CallerIdentityResolver;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * Capability gaps as ISC's demand (ADR-086). EdrakQi files one per journey step that no capability serves; a person
 * accepts it with a route and the function that owns it, resolves it with the confirmed capability that now serves
 * the step, or declines it, and the experience has to change. An agent reads them and never decides one.
 */
@RestController
@RequestMapping("/api/v1/capability-gaps")
public class CapabilityGapController {

    private final CapabilityGapService service;
    private final CallerIdentityResolver callerResolver;

    public CapabilityGapController(CapabilityGapService service, CallerIdentityResolver callerResolver) {
        this.service = service;
        this.callerResolver = callerResolver;
    }

    public record GapResponse(String publicId, String experience, String step, String capabilityRef, String missing,
                              String assembly, Long assemblyVersion, String state, String route, String ownerFunction,
                              LocalDate dueOn, String decidedBy, Instant decidedAt, String reason,
                              String resolvedByCapability, String resolvedBy, Instant resolvedAt, String raisedBy,
                              Instant createdAt, Instant updatedAt) {
    }

    /**
     * @param route         ISC_BUILDS, ISC_ACQUIRES or BUILDER_BUILDS
     * @param ownerFunction the function of ISC that owns it; a person of it accepts, or root authority assigns it
     * @param dueOn         optional, the date it is owed by
     */
    public record AcceptRequest(CapabilityGap.Route route, String ownerFunction, LocalDate dueOn, String reason) {
    }

    /** @param capabilityRef the confirmed capability that now serves the step (CAP-…, or its registry id) */
    public record ResolveRequest(@NotBlank String capabilityRef, String reason) {
    }

    public record DeclineRequest(@NotBlank String reason) {
    }

    /**
     * Audit C-11 (ADR-103 K): a capability only a design needs, filed for ISC to own.
     *
     * @param experience    EXP-… or its code
     * @param capabilityRef the capability the design names (a declared gap, or a reference ISC does not hold confirmed)
     * @param missing       what the design needs it to do
     * @param design        the DAL- that needs it; optional
     */
    public record FileForDesignRequest(@NotBlank String experience, @NotBlank String capabilityRef,
                                       @NotBlank String missing, String design) {
    }

    /** Files the gap of a capability a design needs and no journey step declares (C-11); OPEN, for a person to decide. */
    @PostMapping
    @org.springframework.web.bind.annotation.ResponseStatus(org.springframework.http.HttpStatus.CREATED)
    public GapResponse fileForDesign(@Valid @RequestBody FileForDesignRequest request) {
        return view(service.fileForDesign(request.experience(), request.capabilityRef(), request.missing(),
                request.design(), callerResolver.current()));
    }

    /** {@code experience} (EXP-… or its code) narrows to one experience; {@code state} to OPEN, ACCEPTED, … */
    @GetMapping
    public List<GapResponse> list(@RequestParam(required = false) String experience,
                                  @RequestParam(required = false) CapabilityGap.State state) {
        var caller = callerResolver.current();
        return service.list(experience, state, caller).stream().map(this::view).toList();
    }

    @GetMapping("/{gap}")
    public GapResponse get(@PathVariable String gap) {
        return view(service.require(gap, callerResolver.current()));
    }

    @PostMapping("/{gap}/accept")
    public GapResponse accept(@PathVariable String gap, @RequestBody AcceptRequest request) {
        return view(service.accept(gap, request.route(), request.ownerFunction(), request.dueOn(), request.reason(),
                callerResolver.current()));
    }

    @PostMapping("/{gap}/resolve")
    public GapResponse resolve(@PathVariable String gap, @Valid @RequestBody ResolveRequest request) {
        return view(service.resolve(gap, request.capabilityRef(), request.reason(), callerResolver.current()));
    }

    @PostMapping("/{gap}/decline")
    public GapResponse decline(@PathVariable String gap, @Valid @RequestBody DeclineRequest request) {
        return view(service.decline(gap, request.reason(), callerResolver.current()));
    }

    private GapResponse view(CapabilityGap g) {
        return new GapResponse(g.getPublicId(), g.getExperiencePublicId(), g.getStepKey(), g.getCapabilityRef(),
                g.getMissing(), g.getAssemblyPublicId(), g.getAssemblyVersion(), g.getState().name(),
                g.getRoute() == null ? null : g.getRoute().name(), g.getOwnerFunction(), g.getDueOn(),
                g.getDecidedBy(), g.getDecidedAt(), g.getDecisionReason(), service.resolvedBy(g).orElse(null),
                g.getResolvedBy(), g.getResolvedAt(), g.getRaisedBy(), g.getCreatedAt(), g.getUpdatedAt());
    }
}
