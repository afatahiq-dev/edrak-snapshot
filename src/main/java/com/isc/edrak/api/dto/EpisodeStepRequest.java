package com.isc.edrak.api.dto;

import com.isc.edrak.episode.EpisodeStepOutcome;
import com.isc.edrak.episode.RecordEpisodeCommand;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.time.Instant;

/**
 * What happened at one step of a run (V046).
 *
 * <p>Sent with the episode, or appended to one already recorded. There is no
 * MCP tool for this and deliberately so: the 27-tool contract is closed, and a
 * run reports itself through the path it already uses.
 *
 * @param nodeKey   the step, as the assembly version that ran names it. A key
 *                  that version does not have is refused, along with the rest
 *                  of the report — a step record naming nothing would be
 *                  counted as a step of its own, which is exactly what makes
 *                  the free-text terminal step uncountable.
 * @param attempt   which pass through the step. Omit for the first.
 * @param outcome   REACHED, SUCCEEDED, FAILED, ABANDONED or SKIPPED. Use
 *                  REACHED when the run got there and you cannot say how it
 *                  resolved; a guess is worse than the gap.
 * @param enteredAt optional, as is {@code exitedAt}. Supply both and the read
 *                  can say how long this step takes; supply neither and the
 *                  counts still locate the problem.
 * @param reasonCode a stable code for why it went that way, so runs that
 *                  stopped for the same reason can be counted together.
 * @param evidenceRef where to look in your own system — a trace, a span, a
 *                  ticket — so the count can be checked and not merely
 *                  believed.
 */
public record EpisodeStepRequest(
        @NotBlank String nodeKey,
        Integer attempt,
        @NotNull EpisodeStepOutcome outcome,
        Instant enteredAt,
        Instant exitedAt,
        String reasonCode,
        String detail,
        String evidenceRef) {

    public RecordEpisodeCommand.Step toStep() {
        return new RecordEpisodeCommand.Step(nodeKey, attempt, outcome, enteredAt, exitedAt,
                reasonCode, detail, evidenceRef);
    }
}
