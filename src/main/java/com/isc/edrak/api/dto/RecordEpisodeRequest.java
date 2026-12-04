package com.isc.edrak.api.dto;

import com.isc.edrak.common.Classification;
import com.isc.edrak.episode.EpisodeStatus;
import com.isc.edrak.episode.RecordEpisodeCommand;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Runtime evidence being recorded (section 16, {@code edrak.record_episode}).
 *
 * <p>{@code externalReference} is the runtime's own identifier for the
 * execution. Supplying it makes recording idempotent, and a retry after a
 * timeout is the normal case: recording the same run twice doubles every count
 * drawn from it, which is the quietest way evidence gets corrupted.
 *
 * <p>{@code steps} says what happened along the way rather than only where the
 * run stopped (V046). Optional, and absent in the ordinary case: an episode
 * with no step detail is a complete observation of a run nobody was watching
 * at that resolution. A runtime that has the detail but cannot send it all at
 * once appends the rest to {@code POST /api/v1/episodes/{publicId}/steps}.
 */
public record RecordEpisodeRequest(
        @NotBlank String experienceRef,
        Long experienceVersion,
        Long assemblyVersion,
        @NotNull EpisodeStatus status,
        String environment,
        String terminalStep,
        @NotNull Instant startedAt,
        Instant endedAt,
        String externalReference,
        String notes,
        Classification classification,
        List<MeasurementRequest> measurements,
        @jakarta.validation.Valid List<EpisodeStepRequest> steps) {

    public RecordEpisodeCommand toCommand() {
        return new RecordEpisodeCommand(experienceRef, experienceVersion, assemblyVersion,
                status, environment, terminalStep, startedAt, endedAt, externalReference,
                notes, classification,
                measurements == null ? List.of() : measurements.stream()
                        .map(MeasurementRequest::toMeasurement).toList(),
                steps == null ? List.of() : steps.stream()
                        .map(EpisodeStepRequest::toStep).toList());
    }

    /**
     * An observed value for a defined metric.
     *
     * <p>The unit, target and direction used to be here. They moved to the
     * confirmed {@code OutcomeDefinition} in CC-3, because a runtime supplying
     * them was asserting the standard it was about to be judged against — and
     * because two runtimes could disagree about which way was better for the
     * same metric with nothing to notice.
     *
     * @param metricCode a reference to a confirmed definition. A code that
     *                   names nothing is refused rather than recorded.
     */
    public record MeasurementRequest(
            @NotBlank String metricCode,
            @NotNull BigDecimal value,
            Instant capturedAt) {

        RecordEpisodeCommand.Measurement toMeasurement() {
            return new RecordEpisodeCommand.Measurement(metricCode, value, capturedAt);
        }
    }
}
