package com.isc.edrak.api;

import com.isc.edrak.api.dto.CapabilityResponse;
import com.isc.edrak.api.dto.ValidationRequest;
import com.isc.edrak.capabilitycontext.CapabilityKind;
import com.isc.edrak.capabilitycontext.CapabilityState;
import com.isc.edrak.capabilitycontext.IscCapabilityService;
import com.isc.edrak.common.Classification;
import com.isc.edrak.security.CallerIdentityResolver;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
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
 * ISC's capability register (ADR-086): what the enterprise provides, which every experience is built on.
 *
 * <p>Anyone who may propose files an ISC capability as PROPOSED, naming the function that provides it. A person of
 * that function holding {@code edrak.validate}, or the Knowledge Office, confirms or retires it; an agent never does.
 * The same two acts decide a builder block a builder agent announced. {@code /import} files a list as PROPOSED, so
 * ISC's real register can be loaded once and confirmed by its owners.
 */
@RestController
@RequestMapping("/api/v1/isc-capabilities")
public class IscCapabilityController {

    private final IscCapabilityService service;
    private final CallerIdentityResolver callerResolver;

    public IscCapabilityController(IscCapabilityService service, CallerIdentityResolver callerResolver) {
        this.service = service;
        this.callerResolver = callerResolver;
    }

    /**
     * @param provides      what it provides, in the proposer's words
     * @param ownerFunction the function of ISC that provides it and answers for it; required
     */
    public record ProposeIscCapabilityRequest(@NotBlank String name, String description, String provides,
                                              @NotBlank String ownerFunction, Classification classification) {

        IscCapabilityService.ProposeIscCapabilityCommand toCommand() {
            return new IscCapabilityService.ProposeIscCapabilityCommand(name, description, provides, ownerFunction,
                    classification);
        }
    }

    public record ImportRequest(@NotEmpty List<@Valid ProposeIscCapabilityRequest> capabilities) {
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public CapabilityResponse propose(@Valid @RequestBody ProposeIscCapabilityRequest request) {
        return CapabilityResponse.from(service.propose(request.toCommand(), callerResolver.current()));
    }

    /** Files each line as PROPOSED; a line naming one already in the register is reported, not filed twice. */
    @PostMapping("/import")
    public List<IscCapabilityService.Imported> importAll(@Valid @RequestBody ImportRequest request) {
        return service.importAll(request.capabilities().stream().map(ProposeIscCapabilityRequest::toCommand).toList(),
                callerResolver.current());
    }

    /** The register: {@code kind} ISC or BUILDER, {@code state} PROPOSED, ANNOUNCED, CONFIRMED or RETIRED. */
    @GetMapping
    public List<CapabilityResponse> list(@RequestParam(required = false) CapabilityKind kind,
                                         @RequestParam(required = false) CapabilityState state) {
        return service.list(kind, state, callerResolver.current()).stream().map(CapabilityResponse::from).toList();
    }

    @GetMapping("/{reference}")
    public CapabilityResponse get(@PathVariable String reference) {
        callerResolver.current();
        return CapabilityResponse.from(service.require(reference));
    }

    @PostMapping("/{reference}/confirm")
    public CapabilityResponse confirm(@PathVariable String reference, @Valid @RequestBody ValidationRequest request) {
        return CapabilityResponse.from(service.confirm(reference, request.reason(), callerResolver.current()));
    }

    /** C-05: accept the change a re-announcement proposed for a confirmed capability. */
    @PostMapping("/{reference}/held-change/accept")
    public CapabilityResponse acceptHeldChange(@PathVariable String reference,
                                               @Valid @RequestBody ValidationRequest request) {
        return CapabilityResponse.from(service.acceptHeldChange(reference, request.reason(),
                callerResolver.current()));
    }

    /** C-05: decline it; the capability keeps what was confirmed. */
    @PostMapping("/{reference}/held-change/decline")
    public CapabilityResponse declineHeldChange(@PathVariable String reference,
                                                @Valid @RequestBody ValidationRequest request) {
        return CapabilityResponse.from(service.declineHeldChange(reference, request.reason(),
                callerResolver.current()));
    }

    @PostMapping("/{reference}/retire")
    public CapabilityResponse retire(@PathVariable String reference, @Valid @RequestBody ValidationRequest request) {
        return CapabilityResponse.from(service.retire(reference, request.reason(), callerResolver.current()));
    }
}
