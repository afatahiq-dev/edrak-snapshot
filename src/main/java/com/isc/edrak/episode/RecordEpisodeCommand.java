package com.isc.edrak.episode;

import com.isc.edrak.common.Classification;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Runtime evidence being recorded (section 16, {@code edrak.record_episode}).
 *
 * <p>{@code experienceVersion} and {@code assemblyVersion} are stated by the
 * caller rather than resolved to whatever is current. The runtime knows which
 * version it ran; Edrak does not, and guessing would silently attribute
 * evidence to a composition that was confirmed after the run happened.
 *
 * <p>{@code externalReference} is the runtime's own identifier. Supplying it
 * makes recording idempotent, which matters because a retry that double-counts
 * is the quietest way to corrupt evidence.
 *
 * <p>{@code steps} carries what happened along the way (V046), and is empty in
 * the ordinary case. It arrives here rather than through a tool of its own
 * because a run reports itself once, and because the 27-tool MCP contract is
 * closed.
 */
public record RecordEpisodeCommand(
        String experienceRef,
        Long experienceVersion,
        Long assemblyVersion,
        EpisodeStatus status,
        String environment,
        String terminalStep,
        Instant startedAt,
        Instant endedAt,
        String externalReference,
        String notes,
        Classification classification,
        List<Measurement> measurements,
        List<Step> steps) {

    /**
     * The shape every caller used before step detail existed.
     *
     * <p>Kept because most runs have no step detail and never will, and
     * because an episode recorded without it is not a lesser episode. A caller
     * that says nothing about steps should not have to say so.
     */
    public RecordEpisodeCommand(String experienceRef, Long experienceVersion,
                                Long assemblyVersion, EpisodeStatus status, String environment,
                                String terminalStep, Instant startedAt, Instant endedAt,
                                String externalReference, String notes,
                                Classification classification, List<Measurement> measurements) {
        this(experienceRef, experienceVersion, assemblyVersion, status, environment, terminalStep,
                startedAt, endedAt, externalReference, notes, classification, measurements,
                List.of());
    }

    public RecordEpisodeCommand {
        measurements = measurements == null ? List.of() : List.copyOf(measurements);
        steps = steps == null ? List.of() : List.copyOf(steps);
        classification = classification == null ? Classification.INTERNAL : classification;
        environment = environment == null || environment.isBlank() ? "unknown" : environment;
        if (status == null) {
            throw new IllegalArgumentException(
                    "An episode needs a status: how the run ended is the evidence.");
        }
        if (startedAt == null) {
            throw new IllegalArgumentException("An episode needs a start time.");
        }
        if (endedAt != null && endedAt.isBefore(startedAt)) {
            throw new IllegalArgumentException("An episode cannot end before it started.");
        }
    }

    /**
     * An observed value for a defined metric.
     *
     * <p>Carries only what the runtime actually observed. Until CC-3 it also
     * carried the unit, the target and the direction, which made the runtime
     * the author of the standard it was being judged against; those now come
     * from the confirmed {@code OutcomeDefinition} the code resolves to.
     *
     * @param metricCode a reference to a confirmed definition, not a label. A
     *                   code naming nothing is refused rather than recorded.
     */
    public record Measurement(
            String metricCode,
            BigDecimal value,
            Instant capturedAt) {

        public Measurement {
            if (metricCode == null || metricCode.isBlank()) {
                throw new IllegalArgumentException("A measurement needs a metric code.");
            }
            if (value == null) {
                throw new IllegalArgumentException(
                        "A measurement needs a value: '%s' has none.".formatted(metricCode));
            }
            metricCode = metricCode.trim().toLowerCase(java.util.Locale.ROOT);
        }
    }

    /**
     * What happened at one step of the run (V046).
     *
     * <p>Optional, and expected to be absent far more often than present. An
     * episode with no steps is a complete observation of a run nobody was
     * watching at that resolution; it is not a half-recorded one.
     *
     * @param nodeKey    the step, as the assembly version that ran names it.
     *                   Checked against that version's steps when recorded, so
     *                   a typo is refused rather than counted as a step of its
     *                   own.
     * @param attempt    which pass through the step; 1 unless the runtime
     *                   retried. Null means the first.
     * @param outcome    what became of it. {@code REACHED} when the runtime
     *                   knows the step was entered and nothing more — a guess
     *                   between success and failure would be worse than the
     *                   gap.
     * @param enteredAt  both times are optional, together or singly. A runtime
     *                   with a clock reports them and the read can then say
     *                   how long a step takes; someone reconstructing a run
     *                   from a ticket would have to invent them.
     * @param reasonCode a stable code for why it went that way, so "eleven
     *                   runs stopped here for the same reason" is answerable.
     *                   Prose belongs in {@code detail}.
     * @param evidenceRef where to look in the system that produced this — a
     *                   trace, a span, a ticket — so a count can be checked
     *                   rather than only believed.
     */
    public record Step(
            String nodeKey,
            Integer attempt,
            EpisodeStepOutcome outcome,
            Instant enteredAt,
            Instant exitedAt,
            String reasonCode,
            String detail,
            String evidenceRef) {

        public Step {
            if (nodeKey == null || nodeKey.isBlank()) {
                throw new IllegalArgumentException(
                        "A step record needs the step it is about: a node key from the "
                                + "assembly version that ran.");
            }
            nodeKey = nodeKey.trim();
            if (outcome == null) {
                throw new IllegalArgumentException(
                        ("Step '%s' needs an outcome. Use REACHED if the run got there and you "
                                + "cannot say how it resolved.").formatted(nodeKey));
            }
            attempt = attempt == null ? 1 : attempt;
            if (attempt < 1) {
                throw new IllegalArgumentException(
                        "Step '%s' has attempt %d; the first pass is 1."
                                .formatted(nodeKey, attempt));
            }
            if (enteredAt != null && exitedAt != null && exitedAt.isBefore(enteredAt)) {
                throw new IllegalArgumentException(
                        "Step '%s' cannot have been left before it was entered."
                                .formatted(nodeKey));
            }
        }

        /** The convenience the two common shapes need: a step that resolved. */
        public static Step of(String nodeKey, EpisodeStepOutcome outcome,
                              Instant enteredAt, Instant exitedAt) {
            return new Step(nodeKey, null, outcome, enteredAt, exitedAt, null, null, null);
        }
    }
}
