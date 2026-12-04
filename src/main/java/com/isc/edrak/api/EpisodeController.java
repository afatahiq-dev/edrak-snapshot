package com.isc.edrak.api;

import com.isc.edrak.api.dto.AppendEpisodeStepsRequest;
import com.isc.edrak.api.dto.RecordEpisodeRequest;
import com.isc.edrak.episode.Episode;
import com.isc.edrak.episode.EpisodeService;
import com.isc.edrak.episode.EpisodeStep;
import com.isc.edrak.episode.EpisodeStepService;
import com.isc.edrak.learning.EvidenceAggregator;
import com.isc.edrak.security.CallerIdentityResolver;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;

/**
 * Runtime evidence over HTTP (specification sections 6.1 and 16).
 *
 * <p>An episode is recorded rather than proposed. It is an observation of
 * something that already happened, and asking a validator to confirm it would
 * be asking them to attest to a fact they were not present for — so what
 * replaces approval here is attribution and immutability.
 */
@RestController
@RequestMapping("/api/v1/episodes")
public class EpisodeController {

    private final EpisodeService episodeService;
    private final EpisodeStepService stepService;
    private final EvidenceAggregator aggregator;
    private final CallerIdentityResolver callerResolver;

    public EpisodeController(EpisodeService episodeService,
                             EpisodeStepService stepService,
                             EvidenceAggregator aggregator,
                             CallerIdentityResolver callerResolver) {
        this.episodeService = episodeService;
        this.stepService = stepService;
        this.aggregator = aggregator;
        this.callerResolver = callerResolver;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public EpisodeResponse record(@Valid @RequestBody RecordEpisodeRequest request) {
        var episode = episodeService.record(request.toCommand(), callerResolver.current());
        return EpisodeResponse.from(episode, stepService.stepsOf(episode.getId()));
    }

    @GetMapping("/{publicId}")
    public EpisodeResponse get(@PathVariable String publicId) {
        var episode = episodeService.require(publicId);
        return EpisodeResponse.from(episode, stepService.stepsOf(episode.getId()));
    }

    /**
     * Step detail for a run already recorded (V046).
     *
     * <p>The second door in, and the reason there is no new MCP tool: a
     * runtime that knows what happened at each step reports it on the episode
     * it is already recording, or appends it here as the run goes on. The
     * 27-tool contract does not move for this.
     *
     * <p>Appends; never revises. A step already reported is refused rather
     * than replaced, for the reason the episode itself cannot be edited.
     */
    @PostMapping("/{publicId}/steps")
    @ResponseStatus(HttpStatus.CREATED)
    public List<StepResponse> appendSteps(@PathVariable String publicId,
                                          @Valid @RequestBody AppendEpisodeStepsRequest request) {
        return stepService.append(publicId, request.toSteps(), callerResolver.current())
                .stream().map(StepResponse::from).toList();
    }

    /**
     * Where runs of this experience actually fail or stop.
     *
     * <p>The question step detail exists to answer. Counts per step of one
     * assembly version — the confirmed one unless another is named — so
     * residual friction has a location before anyone argues about a cause.
     *
     * <p>Counts and no more. Nothing here ranks the steps, names a cause or
     * says what should be done: that is a judgement with governance weight,
     * and this is the evidence someone brings to it.
     */
    @GetMapping("/steps/tally")
    public EpisodeStepService.StepTallyReport stepTally(
            @RequestParam String experience,
            @RequestParam(required = false) Long assemblyVersion) {
        return stepService.tally(experience, assemblyVersion, callerResolver.current());
    }

    /**
     * What the episodes of one assembly version add up to.
     *
     * <p>Counts, not conclusions. The inference is left to whoever proposes a
     * learning, and this is what they cite when they do.
     */
    @GetMapping("/evidence/{assemblyVersionId}")
    public EvidenceAggregator.EvidenceSummary evidence(@PathVariable String assemblyVersionId) {
        return aggregator.summarise(java.util.UUID.fromString(assemblyVersionId));
    }

    public record EpisodeResponse(String canonicalObjectId, String canonicalPublicId,
                                  String experienceId, long experienceVersion,
                                  Long assemblyVersion, String status, String environment,
                                  String terminalStep, String startedAt, String endedAt,
                                  Long durationMillis, String externalReference, String notes,
                                  String classification, String recordedBy, String recordedAt,
                                  List<MeasurementResponse> measurements,
                                  List<StepResponse> steps) {

        static EpisodeResponse from(Episode episode, List<EpisodeStep> steps) {
            return new EpisodeResponse(
                    episode.getId().toString(),
                    episode.getPublicId(),
                    episode.getExperienceId().toString(),
                    episode.getExperienceVersion(),
                    episode.getAssemblyVersion(),
                    episode.getStatus().name(),
                    episode.getEnvironment(),
                    episode.getTerminalStep(),
                    episode.getStartedAt().toString(),
                    episode.getEndedAt() == null ? null : episode.getEndedAt().toString(),
                    episode.duration().map(java.time.Duration::toMillis).orElse(null),
                    episode.getExternalReference(),
                    episode.getNotes(),
                    episode.getClassification().name(),
                    episode.getRecordedBy(),
                    episode.getRecordedAt().toString(),
                    episode.getMeasurements().stream()
                            .map(measurement -> new MeasurementResponse(
                                    measurement.getMetricCode(),
                                    measurement.getOutcomeDefinitionVersion(),
                                    measurement.getValue(),
                                    measurement.getUnit(),
                                    measurement.getTargetValue(),
                                    measurement.getDirection().name(),
                                    measurement.meetsTarget().orElse(null),
                                    measurement.getCapturedAt().toString()))
                            .toList(),
                    steps.stream().map(StepResponse::from).toList());
        }
    }

    /**
     * One step of one run.
     *
     * <p>Empty for almost every episode, and that is not a defect: most runs
     * were never instrumented at this resolution and never will be.
     *
     * @param durationMillis null unless both ends of the step were timed
     */
    public record StepResponse(String nodeKey, int attempt, String outcome,
                               String enteredAt, String exitedAt, Long durationMillis,
                               String reasonCode, String detail, String evidenceRef,
                               String recordedBy, String recordedAt) {

        static StepResponse from(EpisodeStep step) {
            return new StepResponse(
                    step.getNodeKey(),
                    step.getAttempt(),
                    step.getOutcome().name(),
                    step.getEnteredAt() == null ? null : step.getEnteredAt().toString(),
                    step.getExitedAt() == null ? null : step.getExitedAt().toString(),
                    step.duration().map(java.time.Duration::toMillis).orElse(null),
                    step.getReasonCode(),
                    step.getDetail(),
                    step.getEvidenceRef(),
                    step.getRecordedBy(),
                    step.getRecordedAt().toString());
        }
    }

    /**
     * @param outcomeDefinitionVersion the version of the metric's definition
     *                                 this was judged against, not the one
     *                                 current now. A target tightened later
     *                                 must not reclassify this evidence.
     * @param metTarget                null when there is no target, or the
     *                                 metric is informational
     */
    public record MeasurementResponse(String metricCode, long outcomeDefinitionVersion,
                                      BigDecimal value, String unit,
                                      BigDecimal targetValue, String direction,
                                      Boolean metTarget, String capturedAt) {
    }
}
