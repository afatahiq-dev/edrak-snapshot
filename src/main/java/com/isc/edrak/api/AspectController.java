package com.isc.edrak.api;

import com.isc.edrak.aspectauthority.AspectConfirmationService;
import com.isc.edrak.security.CallerIdentityResolver;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * ADR-068: a capability confirms or refuses the readiness aspect in its own field, with its own credential and no
 * relationship session; where no capability of the class is bound, the map's fallback function does. Holds no rule
 * of its own — {@link AspectConfirmationService} decides, so this surface and MCP enforce the same one.
 */
@RestController
@RequestMapping("/api/v1/aspects")
public class AspectController {

    private final AspectConfirmationService service;
    private final CallerIdentityResolver callerResolver;

    public AspectController(AspectConfirmationService service, CallerIdentityResolver callerResolver) {
        this.service = service;
        this.callerResolver = callerResolver;
    }

    /**
     * @param knowledgeRef  the knowledge public id, e.g. KN-00000012
     * @param version       the PROPOSED version
     * @param facet         the ECD-001 facet code, e.g. money-flow
     * @param experienceRef the experience whose aspect it is, e.g. EXP-00000010
     * @param note          why; required to refuse
     */
    public record AspectRequest(@NotBlank String knowledgeRef, @NotNull Long version, @NotBlank String facet,
                                @NotBlank String experienceRef, String note) {
        AspectConfirmationService.AspectDecisionCommand toCommand() {
            return new AspectConfirmationService.AspectDecisionCommand(knowledgeRef, version, facet, experienceRef, note);
        }
    }

    @PostMapping("/confirm")
    public AspectConfirmationService.AspectDecision confirm(@Valid @RequestBody AspectRequest request) {
        return service.confirm(request.toCommand(), callerResolver.current());
    }

    @PostMapping("/reject")
    public AspectConfirmationService.AspectDecision reject(@Valid @RequestBody AspectRequest request) {
        return service.reject(request.toCommand(), callerResolver.current());
    }
}
