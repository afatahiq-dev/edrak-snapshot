package com.isc.edrak.api.dto;

import com.isc.edrak.episode.RecordEpisodeCommand;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;

import java.util.List;

/**
 * Step detail for a run already recorded (V046).
 *
 * <p>Appending exists because runs report themselves in more than one message:
 * a long experience is instrumented as it goes, and a trace is often
 * reconciled after the run has ended. The alternative — holding the episode
 * back until everything is known — loses the runs nobody gets round to
 * recording.
 *
 * <p>It appends and never revises. A step already reported is refused rather
 * than replaced.
 */
public record AppendEpisodeStepsRequest(@NotEmpty @Valid List<EpisodeStepRequest> steps) {

    public List<RecordEpisodeCommand.Step> toSteps() {
        return steps.stream().map(EpisodeStepRequest::toStep).toList();
    }
}
