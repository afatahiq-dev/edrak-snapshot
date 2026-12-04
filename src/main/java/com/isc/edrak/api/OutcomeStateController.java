package com.isc.edrak.api;

import com.isc.edrak.api.dto.ValidationRequest;
import com.isc.edrak.outcome.OutcomeCompositionService;
import com.isc.edrak.outcome.OutcomeState;
import com.isc.edrak.outcome.OutcomeStateService;
import com.isc.edrak.outcome.RegisterOutcomeStateCommand;
import com.isc.edrak.security.CallerIdentityResolver;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * The register of outcomes two experiences can both point at.
 *
 * <p>Not {@code /api/v1/outcomes}, which is the metric register: a code, a
 * unit, a direction and a target. These are states — {@code identity_verified}
 * — and the two are different objects on purpose.
 *
 * <p>{@code GET /unsettled} is the route worth knowing about. It is where the
 * words nobody has placed are visible, and where a word two areas are using
 * for two different things shows up before it quietly joins two unrelated
 * experiences together.
 */
@RestController
@RequestMapping("/api/v1/outcome-states")
public class OutcomeStateController {

    private final OutcomeStateService outcomeStates;
    private final OutcomeCompositionService composition;
    private final CallerIdentityResolver callerResolver;

    public OutcomeStateController(OutcomeStateService outcomeStates,
                                  OutcomeCompositionService composition,
                                  CallerIdentityResolver callerResolver) {
        this.outcomeStates = outcomeStates;
        this.composition = composition;
        this.callerResolver = callerResolver;
    }

    @GetMapping
    public List<OutcomeStateResponse> registered() {
        return outcomeStates.registered().stream()
                .map(state -> OutcomeStateResponse.from(state, outcomeStates.aliasesOf(state)))
                .toList();
    }

    /** By ISC's identity, by the agreed word, or by any word settled as an alias of it. */
    @GetMapping("/{reference}")
    public OutcomeStateResponse get(@PathVariable String reference) {
        var state = outcomeStates.require(reference);
        return OutcomeStateResponse.from(state, outcomeStates.aliasesOf(state));
    }

    /**
     * Words in use that the register cannot place, for a person to settle.
     *
     * <p>A detection nobody can read is not a report.
     */
    @GetMapping("/unsettled")
    public List<OutcomeCompositionService.UnsettledWord> unsettled() {
        callerResolver.current();
        return composition.unsettled();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public OutcomeStateResponse register(@Valid @RequestBody RegisterOutcomeStateRequest request) {
        var state = outcomeStates.register(request.toCommand(), callerResolver.current());
        return OutcomeStateResponse.from(state, outcomeStates.aliasesOf(state));
    }

    @PostMapping("/{reference}/confirm")
    public OutcomeStateResponse confirm(@PathVariable String reference,
                                        @Valid @RequestBody ValidationRequest request) {
        var state = outcomeStates.confirm(reference, request.reason(), callerResolver.current());
        return OutcomeStateResponse.from(state, outcomeStates.aliasesOf(state));
    }

    @PostMapping("/{reference}/reject")
    public OutcomeStateResponse reject(@PathVariable String reference,
                                       @Valid @RequestBody ValidationRequest request) {
        var state = outcomeStates.reject(reference, request.reason(), callerResolver.current());
        return OutcomeStateResponse.from(state, outcomeStates.aliasesOf(state));
    }

    /** Records that another word names this same outcome. */
    @PostMapping("/{reference}/aliases")
    @ResponseStatus(HttpStatus.CREATED)
    public OutcomeStateResponse alias(@PathVariable String reference,
                                      @Valid @RequestBody AliasRequest request) {
        outcomeStates.alias(reference, request.alias(), request.reason(),
                callerResolver.current());
        var state = outcomeStates.require(reference);
        return OutcomeStateResponse.from(state, outcomeStates.aliasesOf(state));
    }

    /**
     * Proposes what one assembly's word means, where the register alone cannot
     * say: two areas using one word differently, or one outcome worded two
     * ways.
     */
    @PostMapping("/{reference}/bindings")
    @ResponseStatus(HttpStatus.CREATED)
    public BindingResponse bind(@PathVariable String reference,
                                @Valid @RequestBody BindRequest request) {
        var binding = outcomeStates.bind(request.assemblyId(), request.outcome(), reference,
                request.reason(), callerResolver.current());
        return new BindingResponse(binding.getId(), binding.getAssemblyId(),
                binding.getOutcome(), reference, binding.getBasis().name(),
                binding.getState().name(), binding.getCreatedBy(), binding.getValidatedBy());
    }

    @PostMapping("/bindings/{bindingId}/confirm")
    public BindingResponse confirmBinding(@PathVariable UUID bindingId,
                                          @Valid @RequestBody ValidationRequest request) {
        var binding = outcomeStates.confirmBinding(bindingId, request.reason(),
                callerResolver.current());
        return BindingResponse.from(binding);
    }

    @PostMapping("/bindings/{bindingId}/reject")
    public BindingResponse rejectBinding(@PathVariable UUID bindingId,
                                         @Valid @RequestBody ValidationRequest request) {
        var binding = outcomeStates.rejectBinding(bindingId, request.reason(),
                callerResolver.current());
        return BindingResponse.from(binding);
    }

    public record RegisterOutcomeStateRequest(@NotBlank String code, @NotBlank String name,
                                              @NotBlank String description,
                                              List<String> domainCodes) {

        RegisterOutcomeStateCommand toCommand() {
            return new RegisterOutcomeStateCommand(code, name, description,
                    domainCodes == null ? List.of() : domainCodes);
        }
    }

    public record AliasRequest(@NotBlank String alias, String reason) {
    }

    public record BindRequest(UUID assemblyId, @NotBlank String outcome, String reason) {
    }

    public record BindingResponse(UUID id, UUID assemblyId, String outcome,
                                  String outcomeReference, String basis, String state,
                                  String createdBy, String validatedBy) {

        static BindingResponse from(com.isc.edrak.outcome.OutcomeStateBinding binding) {
            return new BindingResponse(binding.getId(), binding.getAssemblyId(),
                    binding.getOutcome(), binding.getOutcomeStateId().toString(),
                    binding.getBasis().name(), binding.getState().name(),
                    binding.getCreatedBy(), binding.getValidatedBy());
        }
    }

    public record OutcomeStateResponse(String canonicalPublicId, String code, String name,
                                       String description, List<String> domainCodes,
                                       String state, List<String> aliases, String createdBy,
                                       String validatedBy) {

        static OutcomeStateResponse from(OutcomeState state, List<String> aliases) {
            return new OutcomeStateResponse(state.getPublicId(), state.getCode(), state.getName(),
                    state.getDescription(), state.getDomainCodes(), state.getState().name(),
                    aliases, state.getCreatedBy(), state.getValidatedBy());
        }
    }
}
