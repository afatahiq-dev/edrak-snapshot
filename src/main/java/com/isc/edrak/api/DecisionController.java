package com.isc.edrak.api;

import com.isc.edrak.api.dto.RecordDecisionRequest;
import com.isc.edrak.api.dto.ValidationRequest;
import com.isc.edrak.decision.DecisionRecord;
import com.isc.edrak.decision.DecisionService;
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
import java.util.Map;

/**
 * Governed decision records (specification section 6.1).
 *
 * <p>Recording is proposing: a decision an agent says was taken is a claim
 * about what the enterprise chose, and only an authority makes it the record.
 */
@RestController
@RequestMapping("/api/v1/decisions")
public class DecisionController {

    private final DecisionService decisionService;
    private final CallerIdentityResolver callerResolver;

    public DecisionController(DecisionService decisionService,
                              CallerIdentityResolver callerResolver) {
        this.decisionService = decisionService;
        this.callerResolver = callerResolver;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public DecisionResponse record(
            @Valid @RequestBody RecordDecisionRequest request) {
        var decision = decisionService.record(request.toCommand(), callerResolver.current());
        return DecisionResponse.from(decision);
    }

    @PostMapping("/{publicId}/confirm")
    public DecisionResponse confirm(@PathVariable String publicId,
                                    @Valid @RequestBody ValidationRequest request) {
        // Forwarded, for the same reason ExperienceController forwards it: the
        // console has always posted acceptUnresolvedEvidence for every object
        // kind, and a method that binds it and drops it turns the gate into a
        // wall with a button that does nothing.
        return DecisionResponse.from(decisionService.confirm(
                publicId, request.reason(), request.acceptsUnresolvedEvidence(),
                callerResolver.current()));
    }

    @PostMapping("/{publicId}/reject")
    public DecisionResponse reject(@PathVariable String publicId,
                                   @Valid @RequestBody ValidationRequest request) {
        return DecisionResponse.from(decisionService.reject(
                publicId, request.reason(), callerResolver.current()));
    }

    @GetMapping("/{publicId}")
    public DecisionResponse get(@PathVariable String publicId) {
        return DecisionResponse.from(decisionService.require(publicId));
    }

    public record DecisionResponse(String canonicalObjectId, String canonicalPublicId,
                                   String title, String context, String decision,
                                   String rationale, List<Map<String, Object>> alternatives,
                                   String consequences, String experienceId,
                                   List<String> knowledgeRefs, List<String> domainCodes,
                                   String state, int authorityLevel, String ownerFunction,
                                   String classification, String decidedOn, String contentHash,
                                   boolean contentIntact, String supersedesDecisionId,
                                   String createdBy, String validatedBy) {

        static DecisionResponse from(DecisionRecord decision) {
            return new DecisionResponse(
                    decision.getId().toString(),
                    decision.getPublicId(),
                    decision.getTitle(),
                    decision.getContext(),
                    decision.getDecision(),
                    decision.getRationale(),
                    decision.getAlternatives(),
                    decision.getConsequences(),
                    decision.getExperienceId() == null
                            ? null : decision.getExperienceId().toString(),
                    decision.getKnowledgeRefs(),
                    decision.getDomainCodes(),
                    decision.getState().name(),
                    decision.getAuthorityLevel(),
                    decision.getOwnerFunction(),
                    decision.getClassification().name(),
                    decision.getDecidedOn() == null ? null : decision.getDecidedOn().toString(),
                    decision.getContentHash(),
                    decision.hasIntactContent(),
                    decision.getSupersedesDecisionId() == null
                            ? null : decision.getSupersedesDecisionId().toString(),
                    decision.getCreatedBy(),
                    decision.getValidatedBy());
        }
    }
}
