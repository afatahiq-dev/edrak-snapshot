package com.isc.edrak.api;

import com.isc.edrak.api.dto.ProposeLearningRequest;
import com.isc.edrak.api.dto.ValidationRequest;
import com.isc.edrak.learning.LearningOrigin;
import com.isc.edrak.learning.LearningService;
import com.isc.edrak.learning.LearningVersion;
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
 * Governed learning over HTTP (sections 6.1, 16 and 22).
 *
 * <p>There is no route here that creates a confirmed learning. Section 22's
 * "no automatic truth promotion" is enforced by the shape of the API as much as
 * by the service: proposing and confirming are separate calls, and the second
 * one needs an authority the first does not.
 */
@RestController
@RequestMapping("/api/v1/learnings")
public class LearningController {

    private final LearningService learningService;
    private final CallerIdentityResolver callerResolver;

    public LearningController(LearningService learningService,
                              CallerIdentityResolver callerResolver) {
        this.learningService = learningService;
        this.callerResolver = callerResolver;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public LearningResponse propose(
            @Valid @RequestBody ProposeLearningRequest request) {
        var caller = callerResolver.current();
        // The origin is observed, not declared. A caller that could label its
        // own proposal EVIDENCE_AGGREGATED would be dressing an inference up as
        // a measurement.
        var origin = caller.isAgent() ? LearningOrigin.AGENT_PROPOSED
                : LearningOrigin.HUMAN_PROPOSED;
        var version = learningService.propose(request.toCommand(), origin, caller);
        return LearningResponse.from(version);
    }

    @PostMapping("/{reference}/versions/{version}/confirm")
    public LearningResponse confirm(@PathVariable String reference,
                                    @PathVariable long version,
                                    @Valid @RequestBody ValidationRequest request) {
        return LearningResponse.from(learningService.confirm(
                reference, version, request.reason(), callerResolver.current()));
    }

    @PostMapping("/{reference}/versions/{version}/reject")
    public LearningResponse reject(@PathVariable String reference,
                                   @PathVariable long version,
                                   @Valid @RequestBody ValidationRequest request) {
        return LearningResponse.from(learningService.reject(
                reference, version, request.reason(), callerResolver.current()));
    }

    @GetMapping("/{reference}/versions/{version}")
    public LearningResponse get(@PathVariable String reference, @PathVariable long version) {
        return LearningResponse.from(learningService.requireVersion(reference, version));
    }

    public record LearningResponse(String canonicalObjectId, String canonicalPublicId,
                                   long version, String statement, String observation,
                                   String recommendation, String origin, long experienceVersion,
                                   List<String> evidenceEpisodes, List<String> domainCodes,
                                   String state, int authorityLevel, String classification,
                                   String contentHash, boolean contentIntact,
                                   String createdBy, String validatedBy) {

        static LearningResponse from(LearningVersion version) {
            return new LearningResponse(
                    version.getId().toString(),
                    version.getLearning().getPublicId(),
                    version.getVersion(),
                    version.getStatement(),
                    version.getObservation(),
                    version.getRecommendation(),
                    version.getOrigin().name(),
                    version.getExperienceVersion(),
                    version.getEvidence().stream()
                            .map(com.isc.edrak.episode.Episode::getPublicId).toList(),
                    version.getDomainCodes(),
                    version.getState().name(),
                    version.getAuthorityLevel(),
                    version.getClassification().name(),
                    version.getContentHash(),
                    version.hasIntactContent(),
                    version.getCreatedBy(),
                    version.getValidatedBy());
        }
    }
}
