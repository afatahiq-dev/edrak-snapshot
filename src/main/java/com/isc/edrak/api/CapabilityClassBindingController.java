package com.isc.edrak.api;

import com.isc.edrak.api.dto.ValidationRequest;
import com.isc.edrak.aspectauthority.CapabilityClassBinding;
import com.isc.edrak.aspectauthority.CapabilityClassBindingService;
import com.isc.edrak.security.CallerIdentityResolver;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

/**
 * Which capability class a capability speaks for (ADR-068). The capability declares it when it registers; that opens
 * a PROPOSED binding, which a person of the class's fallback function (or root authority) confirms or revokes.
 */
@RestController
@RequestMapping("/api/v1/capabilities/{reference}/class-binding")
public class CapabilityClassBindingController {

    private final CapabilityClassBindingService service;
    private final CallerIdentityResolver callerResolver;

    public CapabilityClassBindingController(CapabilityClassBindingService service,
                                            CallerIdentityResolver callerResolver) {
        this.service = service;
        this.callerResolver = callerResolver;
    }

    /** The declared class, the live binding (null when none) and every binding the capability has had. */
    @GetMapping
    public ClassBindingView view(@PathVariable String reference) {
        callerResolver.current();
        var view = service.view(reference);
        return new ClassBindingView(view.capability().getPublicId(), view.capability().getRegistryId(),
                view.declaredClass(), view.live().map(BindingResponse::from).orElse(null),
                view.history().stream().map(BindingResponse::from).toList());
    }

    @PostMapping("/confirm")
    public BindingResponse confirm(@PathVariable String reference, @Valid @RequestBody ConfirmBindingRequest request) {
        return BindingResponse.from(service.confirm(reference, request.capabilityClass(), request.reason(),
                callerResolver.current()));
    }

    /**
     * @param capabilityClass the class the person reviewed; refused (409) if the proposed binding has since been
     *                        re-declared to another class
     */
    public record ConfirmBindingRequest(@NotBlank String reason, @NotBlank String capabilityClass) {
    }

    @PostMapping("/revoke")
    public BindingResponse revoke(@PathVariable String reference, @Valid @RequestBody ValidationRequest request) {
        return BindingResponse.from(service.revoke(reference, request.reason(), callerResolver.current()));
    }

    public record BindingResponse(String registryId, String capabilityClass, String state, String proposedBy,
                                  Instant proposedAt, String confirmedBy, Instant confirmedAt, String revokedBy,
                                  Instant revokedAt, String note) {

        static BindingResponse from(CapabilityClassBinding binding) {
            return new BindingResponse(binding.getRegistryId(), binding.getCapabilityClass(), binding.getState().name(),
                    binding.getProposedBy(), binding.getProposedAt(), binding.getConfirmedBy(),
                    binding.getConfirmedAt(), binding.getRevokedBy(), binding.getRevokedAt(), binding.getNote());
        }
    }

    public record ClassBindingView(String capabilityPublicId, String registryId, String declaredClass,
                                   BindingResponse live, List<BindingResponse> history) {
    }
}
