package com.isc.edrak.api;

import com.isc.edrak.api.dto.CapabilityResponse;
import com.isc.edrak.api.dto.RegisterCapabilityRequest;
import com.isc.edrak.capabilitycontext.CapabilityReferenceService;
import com.isc.edrak.security.CallerIdentityResolver;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Capability references (specification section 15).
 *
 * <p>Registering here caches an identity the Capability Registry owns; it does
 * not create a capability. Re-registering refreshes the cached metadata rather
 * than creating a second reference, so the memory Edrak has attached to that
 * capability stays attached.
 */
@RestController
@RequestMapping("/api/v1/capabilities")
public class CapabilityController {

    private final CapabilityReferenceService capabilityService;
    private final CallerIdentityResolver callerResolver;

    public CapabilityController(CapabilityReferenceService capabilityService,
                                CallerIdentityResolver callerResolver) {
        this.capabilityService = capabilityService;
        this.callerResolver = callerResolver;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public CapabilityResponse register(
            @Valid @RequestBody RegisterCapabilityRequest request) {
        var capability = capabilityService.register(request.toCommand(), callerResolver.current());
        return CapabilityResponse.from(capability);
    }

    /**
     * Capabilities that look like one thing filed twice, for a person to settle.
     *
     * <p>A detection nobody can read is not a report. ISC's register grew twins
     * when Labeeb renamed its systems and the same tool was announced under a
     * second prefix; this is where that is visible, and the merge stays a
     * person's act (Architecture, 25 September, R3).
     */
    @GetMapping("/twins")
    public java.util.List<CapabilityReferenceService.Twin> twins() {
        callerResolver.current();
        return capabilityService.likelyTwins();
    }

    /** Accepts either the Edrak public id or the registry's own identifier. */
    @GetMapping("/{reference}")
    public CapabilityResponse get(@PathVariable String reference) {
        return CapabilityResponse.from(capabilityService.require(reference));
    }

}
