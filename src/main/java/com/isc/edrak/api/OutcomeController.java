package com.isc.edrak.api;

import com.isc.edrak.api.dto.ProposeOutcomeRequest;
import com.isc.edrak.api.dto.ValidationRequest;
import com.isc.edrak.outcome.OutcomeDefinitionService;
import com.isc.edrak.outcome.OutcomeDefinitionVersion;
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

import java.math.BigDecimal;
import java.util.List;

/**
 * What the enterprise measures, and what it commits to (CC-3, sections 6.1 and
 * 25).
 *
 * <p>{@code GET /api/v1/outcomes/{code}/versions} is the route worth knowing
 * about. A pass rate that improves the month after a target moved is not an
 * improvement, and this is where that becomes visible instead of implicit.
 */
@RestController
@RequestMapping("/api/v1/outcomes")
public class OutcomeController {

    private final OutcomeDefinitionService outcomeService;
    private final CallerIdentityResolver callerResolver;

    public OutcomeController(OutcomeDefinitionService outcomeService,
                             CallerIdentityResolver callerResolver) {
        this.outcomeService = outcomeService;
        this.callerResolver = callerResolver;
    }

    @GetMapping
    public List<OutcomeResponse> confirmed() {
        return outcomeService.confirmedOutcomes().stream().map(OutcomeResponse::from).toList();
    }

    @GetMapping("/{reference}")
    public OutcomeResponse current(@PathVariable String reference) {
        return OutcomeResponse.from(outcomeService.requireConfirmed(reference));
    }

    /** Every version, newest first: this is where a moved target is readable. */
    @GetMapping("/{reference}/versions")
    public List<OutcomeResponse> history(@PathVariable String reference) {
        return outcomeService.history(reference).stream().map(OutcomeResponse::from).toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public OutcomeResponse propose(
            @Valid @RequestBody ProposeOutcomeRequest request) {
        var version = outcomeService.propose(request.toCommand(), callerResolver.current());
        return OutcomeResponse.from(version);
    }

    @PostMapping("/{reference}/versions/{version}/confirm")
    public OutcomeResponse confirm(@PathVariable String reference,
                                   @PathVariable long version,
                                   @Valid @RequestBody ValidationRequest request) {
        return OutcomeResponse.from(outcomeService.confirm(
                reference, version, request.reason(), callerResolver.current()));
    }

    @PostMapping("/{reference}/versions/{version}/reject")
    public OutcomeResponse reject(@PathVariable String reference,
                                  @PathVariable long version,
                                  @Valid @RequestBody ValidationRequest request) {
        return OutcomeResponse.from(outcomeService.reject(
                reference, version, request.reason(), callerResolver.current()));
    }

    public record OutcomeResponse(String canonicalPublicId, String code, long version, String name,
                                  String description, String unit, String direction,
                                  BigDecimal targetValue, List<String> domainCodes, String state,
                                  int authorityLevel, String ownerFunction, String classification,
                                  String effectiveFrom, String effectiveTo, String contentHash,
                                  boolean contentIntact, String createdBy, String validatedBy,
                                  List<String> personaCodes, List<String> successCriteria, String context) {

        static OutcomeResponse from(OutcomeDefinitionVersion version) {
            return new OutcomeResponse(
                    version.getOutcome().getPublicId(),
                    version.getOutcome().getCode(),
                    version.getVersion(),
                    version.getName(),
                    version.getDescription(),
                    version.getUnit(),
                    version.getDirection().name(),
                    version.getTargetValue(),
                    version.getDomainCodes(),
                    version.getState().name(),
                    version.getAuthorityLevel(),
                    version.getOwnerFunction(),
                    version.getClassification().name(),
                    version.getEffectiveFrom() == null
                            ? null : version.getEffectiveFrom().toString(),
                    version.getEffectiveTo() == null ? null : version.getEffectiveTo().toString(),
                    version.getContentHash(),
                    version.hasIntactContent(),
                    version.getCreatedBy(),
                    version.getValidatedBy(),
                    version.getPersonaCodes(),
                    version.getSuccessCriteria(),
                    version.getContext());
        }
    }
}
