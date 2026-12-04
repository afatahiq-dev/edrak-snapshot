package com.isc.edrak.api;

import com.isc.edrak.api.dto.DeclareCompatibilityRequest;
import com.isc.edrak.api.dto.ValidationRequest;
import com.isc.edrak.capabilitycontext.CapabilityCompatibility;
import com.isc.edrak.capabilitycontext.CapabilityCompatibilityService;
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

import java.util.List;

/**
 * What the enterprise has learned about composing capabilities (CC-8).
 *
 * <p>{@code GET /api/v1/capabilities/{ref}/compatibility} is the route section
 * 13's "Assemble Before Build" was missing. An author told to prefer proven
 * compositions had no way to ask which compositions had been tried.
 */
@RestController
@RequestMapping("/api/v1/capabilities")
public class CompatibilityController {

    private final CapabilityCompatibilityService compatibilityService;
    private final CallerIdentityResolver callerResolver;

    public CompatibilityController(CapabilityCompatibilityService compatibilityService,
                                   CallerIdentityResolver callerResolver) {
        this.compatibilityService = compatibilityService;
        this.callerResolver = callerResolver;
    }

    @GetMapping("/compatibility")
    public List<CompatibilityResponse> confirmed() {
        return compatibilityService.confirmed().stream().map(CompatibilityResponse::from).toList();
    }

    /** Everything the enterprise holds about composing one capability. */
    @GetMapping("/{reference}/compatibility")
    public List<CompatibilityResponse> forCapability(@PathVariable String reference) {
        return compatibilityService.confirmedFor(reference).stream()
                .map(CompatibilityResponse::from).toList();
    }

    @PostMapping("/compatibility")
    @ResponseStatus(HttpStatus.CREATED)
    public CompatibilityResponse declare(
            @Valid @RequestBody DeclareCompatibilityRequest request) {
        var declaration = compatibilityService.declare(
                request.toCommand(), callerResolver.current());
        return CompatibilityResponse.from(declaration);
    }

    @PostMapping("/compatibility/{publicId}/confirm")
    public CompatibilityResponse confirm(@PathVariable String publicId,
                                         @Valid @RequestBody ValidationRequest request) {
        return CompatibilityResponse.from(compatibilityService.confirm(
                publicId, request.reason(), callerResolver.current()));
    }

    @PostMapping("/compatibility/{publicId}/reject")
    public CompatibilityResponse reject(@PathVariable String publicId,
                                        @Valid @RequestBody ValidationRequest request) {
        return CompatibilityResponse.from(compatibilityService.reject(
                publicId, request.reason(), callerResolver.current()));
    }

    /**
     * @param conditions when the composition holds; empty unless the kind is
     *                   CONDITIONAL
     * @param evidenceRefs episodes this was learned from, when it was learned
     *                     rather than reasoned
     */
    public record CompatibilityResponse(String canonicalPublicId, String firstCapability,
                                        String secondCapability, String kind, String reason,
                                        List<String> conditions, List<String> evidenceRefs,
                                        List<String> domainCodes, String state,
                                        int authorityLevel, String ownerFunction,
                                        String classification, String contentHash,
                                        boolean contentIntact, String createdBy,
                                        String validatedBy) {

        static CompatibilityResponse from(CapabilityCompatibility declaration) {
            return new CompatibilityResponse(
                    declaration.getPublicId(),
                    declaration.getLeft().getRegistryId(),
                    declaration.getRight().getRegistryId(),
                    declaration.getKind().name(),
                    declaration.getReason(),
                    declaration.getConditions(),
                    declaration.getEvidenceRefs(),
                    declaration.getDomainCodes(),
                    declaration.getState().name(),
                    declaration.getAuthorityLevel(),
                    declaration.getOwnerFunction(),
                    declaration.getClassification().name(),
                    declaration.getContentHash(),
                    declaration.hasIntactContent(),
                    declaration.getCreatedBy(),
                    declaration.getValidatedBy());
        }
    }
}
