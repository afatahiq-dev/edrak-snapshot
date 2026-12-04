package com.isc.edrak.episode;

import com.isc.edrak.assembly.AssemblyNodeRepository;
import com.isc.edrak.assembly.AssemblyService;
import com.isc.edrak.common.Classification;
import com.isc.edrak.experience.ExperienceLifecycleService;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Step-level runtime evidence: what happened along the way, not only where a
 * run stopped (V046).
 *
 * <p>An episode already says how a run ended and, when it did not finish, the
 * single step it reached. That is enough to say an experience has a problem
 * and not enough to say where. This service records the rest — which steps a
 * run reached, how each turned out, how long it took, what it said when it
 * failed — and reads it back as counts per step.
 *
 * <p>Governed exactly as an episode is, and for the same reason: a step record
 * is an observation, so it is recorded rather than proposed, attributed to
 * whoever recorded it, and immutable afterwards. Recording remains an agent's
 * act; nothing here confirms anything, and nothing here is confirmable.
 *
 * <p>The read counts and stops. It says eleven runs of this version stopped at
 * business verification; it does not say why, does not rank steps by
 * seriousness, and does not name what it found. Deciding what a cluster means
 * is a judgement with governance weight, and it belongs to a layer that is not
 * built and a gate that is not open.
 */
@Service
public class EpisodeStepService {

    static final String ACTION_RECORD_STEPS = "EPISODE_STEPS_RECORDED";
    static final String ACTION_READ_TALLY = "EPISODE_STEP_TALLY_READ";
    static final String OBJECT_EPISODE = "EPISODE";

    private final EpisodeStepRepository stepRepository;
    private final EpisodeRepository episodeRepository;
    private final AssemblyNodeRepository assemblyNodeRepository;
    private final AssemblyService assemblyService;
    private final ExperienceLifecycleService experienceService;
    private final AuditService auditService;
    private final Clock clock;

    public EpisodeStepService(EpisodeStepRepository stepRepository,
                              EpisodeRepository episodeRepository,
                              AssemblyNodeRepository assemblyNodeRepository,
                              AssemblyService assemblyService,
                              ExperienceLifecycleService experienceService,
                              AuditService auditService,
                              Clock clock) {
        this.stepRepository = stepRepository;
        this.episodeRepository = episodeRepository;
        this.assemblyNodeRepository = assemblyNodeRepository;
        this.assemblyService = assemblyService;
        this.experienceService = experienceService;
        this.auditService = auditService;
        this.clock = clock;
    }

    /**
     * Records step detail for an episode being recorded now.
     *
     * <p>Called inside {@link EpisodeService#record}, so the run and its steps
     * commit together or not at all. That is what makes the episode's
     * idempotency cover the steps too: a retried call that finds the episode
     * already there finds its steps already there, because the first call
     * could not have written one without the other.
     */
    List<EpisodeStep> recordWith(Episode episode, List<RecordEpisodeCommand.Step> steps,
                                 CallerIdentity caller) {
        if (steps.isEmpty()) {
            return List.of();
        }
        return write(episode, steps, caller);
    }

    /**
     * Appends step detail to an episode already recorded.
     *
     * <p>Runs report themselves in more than one message more often than not:
     * a long experience is instrumented as it goes, and a trace is often
     * reconciled after the run has ended. Requiring every step to arrive with
     * the episode would mean holding the episode back until the run finished,
     * and an unrecorded run is the one nobody ever gets round to recording.
     *
     * <p>Appending adds; it never revises. A step already reported is refused
     * rather than replaced — the record of a run is not a document that gets
     * corrected.
     */
    @Transactional
    public List<EpisodeStep> append(String episodePublicId,
                                    List<RecordEpisodeCommand.Step> steps,
                                    CallerIdentity caller) {
        var episode = episodeRepository.findByPublicId(episodePublicId)
                .orElseThrow(() -> new EpisodeNotFoundException(episodePublicId));
        if (steps == null || steps.isEmpty()) {
            throw new IllegalArgumentException(
                    "No steps to append to %s.".formatted(episodePublicId));
        }
        return write(episode, steps, caller);
    }

    /** The steps of one run, as reported. */
    @Transactional(readOnly = true)
    public List<EpisodeStep> stepsOf(UUID episodeId) {
        return stepRepository.findByEpisodeIdOrderByNodeKeyAscAttemptAsc(episodeId);
    }

    /**
     * Where runs of an experience actually fail or stop.
     *
     * <p>Scoped to one assembly version, as {@code EvidenceAggregator} is and
     * for the same reason: a step key means something only inside the
     * composition that declares it, and pooling two compositions' steps
     * because they happen to share a name would produce a count about nothing
     * in particular. With no version stated, the confirmed one is read — the
     * composition the enterprise is actually running.
     */
    @Transactional(readOnly = true)
    public StepTallyReport tally(String experienceRef, Long assemblyVersion,
                                 CallerIdentity caller) {
        var experience = experienceService.require(experienceRef);
        var version = assemblyVersion == null
                ? assemblyService.requireConfirmed(experienceRef)
                : assemblyService.requireVersion(experienceRef, assemblyVersion);
        var readable = readableClassifications(caller);

        var coverage = stepRepository.episodeCoverage(version.getId(), readable);
        var counts = coverage.isEmpty() ? new Object[] {0L, 0L} : coverage.getFirst();
        var episodes = toInt(counts[0]);
        var instrumented = toInt(counts[1]);

        var steps = new ArrayList<StepTally>();
        for (var row : stepRepository.tallyByStep(version.getId(), readable)) {
            steps.add(new StepTally(
                    (String) row[0],
                    toInt(row[1]),
                    (String) row[2],
                    (Boolean) row[3],
                    toInt(row[4]),
                    toInt(row[5]),
                    toInt(row[6]),
                    toInt(row[7]),
                    toInt(row[8]),
                    toInt(row[9]),
                    toInt(row[10]),
                    toInt(row[11]),
                    toLong(row[12]),
                    toLong(row[13])));
        }

        var unplaceable = new LinkedHashMap<String, Integer>();
        for (var row : stepRepository.unplaceableSteps(version.getId(), readable)) {
            unplaceable.put((String) row[0], toInt(row[1]));
        }

        auditService.recordRead(caller, ACTION_READ_TALLY, OBJECT_EPISODE,
                version.getId(), version.getAssembly().getPublicId(), version.getVersion(),
                Map.of("experience", experience.getCode(),
                        "episodes", episodes,
                        "withStepDetail", instrumented));

        return new StepTallyReport(experience.getCode(), version.getAssembly().getPublicId(),
                version.getVersion(), episodes, instrumented, List.copyOf(steps),
                Map.copyOf(unplaceable));
    }

    /**
     * The one write path, shared by both doors in.
     *
     * <p>Everything is resolved and refused before anything is written, in the
     * discipline {@link EpisodeService} already applies to metric codes: a run
     * half-recorded because its fourth step named nothing is worse than one
     * not recorded at all, because nobody goes back to finish it.
     */
    private List<EpisodeStep> write(Episode episode, List<RecordEpisodeCommand.Step> steps,
                                    CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            auditService.recordDenied(caller, ACTION_RECORD_STEPS, OBJECT_EPISODE,
                    episode.getId(), episode.getPublicId(), null,
                    Map.of("reason", "missing scope " + CallerIdentity.SCOPE_PROPOSE));
            throw new NotAuthorizedException(
                    "Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE));
        }

        // Without an assembly version there is no vocabulary of steps to point
        // at. The episode is still perfectly valid — it can name a terminal
        // step as free text, as episodes always could — but step-level
        // evidence would be a set of strings nothing could check, which is the
        // thing this table exists to stop being.
        if (episode.getAssemblyVersionId() == null) {
            throw new IllegalArgumentException(
                    ("Episode %s recorded no assembly version, so there are no steps to "
                            + "report against. State the assembly version that ran, or record "
                            + "the run without step detail.").formatted(episode.getPublicId()));
        }

        var known = new LinkedHashSet<>(
                assemblyNodeRepository.findNodeKeys(episode.getAssemblyVersionId()));
        var unknown = steps.stream()
                .map(RecordEpisodeCommand.Step::nodeKey)
                .filter(key -> !known.contains(key))
                .distinct()
                .toList();
        if (!unknown.isEmpty()) {
            throw new IllegalArgumentException(
                    ("Assembly version %d of this experience has no step %s. Its steps are %s. "
                            + "A step record that names nothing would be counted as a step of "
                            + "its own, which is what makes a free-text terminal step "
                            + "uncountable.")
                            .formatted(episode.getAssemblyVersion(), unknown, known));
        }

        var seen = new LinkedHashSet<String>();
        for (var step : steps) {
            var key = step.nodeKey() + "#" + step.attempt();
            if (!seen.add(key)) {
                throw new IllegalArgumentException(
                        ("Step '%s' attempt %d appears twice in one report. Counting it twice "
                                + "would overstate what happened; a second pass through a step "
                                + "is attempt %d.")
                                .formatted(step.nodeKey(), step.attempt(), step.attempt() + 1));
            }
        }

        var already = stepRepository.findByEpisodeIdAndNodeKeyIn(episode.getId(),
                steps.stream().map(RecordEpisodeCommand.Step::nodeKey).distinct().toList());
        for (var existing : already) {
            for (var step : steps) {
                if (existing.getNodeKey().equals(step.nodeKey())
                        && existing.getAttempt() == step.attempt()) {
                    throw new IllegalArgumentException(
                            ("Episode %s already reports step '%s' attempt %d. A step record is "
                                    + "an observation and is never revised: report a further "
                                    + "attempt, or record a new episode.")
                                    .formatted(episode.getPublicId(), step.nodeKey(),
                                            step.attempt()));
                }
            }
        }

        var now = clock.instant();
        var written = new ArrayList<EpisodeStep>();
        for (var step : steps) {
            written.add(new EpisodeStep(episode, step, caller.subject(), now));
        }
        var saved = stepRepository.saveAll(written);

        auditService.recordAllowed(caller, ACTION_RECORD_STEPS, OBJECT_EPISODE,
                episode.getId(), episode.getPublicId(), episode.getExperienceVersion(),
                Map.of("assemblyVersion", episode.getAssemblyVersion(),
                        "steps", saved.size(),
                        "stopped", saved.stream()
                                .filter(step -> step.getOutcome().isStop())
                                .map(EpisodeStep::getNodeKey).toList()));
        return List.copyOf(saved);
    }

    /**
     * The classifications this caller may see.
     *
     * <p>A tally is a read of episodes, and counting runs the reader has no
     * clearance for would tell them that those runs exist and where they
     * stopped. {@code EpisodeService#forExperience} filters the same way; the
     * difference is only that this filter has to happen in SQL, because the
     * counting does.
     */
    private static String[] readableClassifications(CallerIdentity caller) {
        return java.util.Arrays.stream(Classification.values())
                .filter(caller::mayRead)
                .map(Enum::name)
                .toArray(String[]::new);
    }

    private static int toInt(Object value) {
        return value == null ? 0 : ((Number) value).intValue();
    }

    private static Long toLong(Object value) {
        if (value == null) {
            return null;
        }
        return value instanceof BigDecimal decimal
                ? decimal.longValue()
                : ((Number) value).longValue();
    }

    /**
     * Where runs of one assembly version actually fail or stop.
     *
     * <p>The two episode counts lead deliberately. A tally over three
     * instrumented runs out of three hundred is a tally of three, and a reader
     * who cannot see that will read it as a statement about the experience.
     *
     * @param episodes            runs recorded against this assembly version
     *                            that the reader may see
     * @param episodesWithSteps   how many of those said anything about their
     *                            steps. The rest are not deficient: most runs
     *                            were never instrumented and never will be.
     * @param steps               every step of the assembly, in document
     *                            order, including those no run ever reached —
     *                            "nothing got past the third step" is
     *                            invisible in a list of only what was reached
     * @param stepsNoLongerInTheAssembly evidence naming a step the current
     *                            derivation of this version does not have,
     *                            with its count. Normally empty; not silently
     *                            dropped when it is not
     */
    public record StepTallyReport(
            String experience,
            String assembly,
            long assemblyVersion,
            int episodes,
            int episodesWithSteps,
            List<StepTally> steps,
            Map<String, Integer> stepsNoLongerInTheAssembly) {
    }

    /**
     * What was observed at one step. Counts, and nothing beyond them.
     *
     * @param ordinal       the step's position in the assembly, so the counts
     *                      read in the order a person walks the experience
     * @param capabilityGap whether this step's capability does not exist yet
     *                      (section 14.1). A step nobody built is a plausible
     *                      place for runs to stop, and a reader should not
     *                      have to fetch the assembly to notice
     * @param records       step records at this step. More than one run can
     *                      contribute, and one run can contribute more than
     *                      one by retrying
     * @param reachedOnly   records saying the run got here and nothing more.
     *                      Counted separately because treating an unresolved
     *                      step as a failure would invent failures
     * @param runs          distinct runs that reported this step, which is the
     *                      number to compare against {@code episodes}
     * @param timedRecords  records carrying both ends of a clock, and so the
     *                      only ones the durations rest on
     * @param meanMillis    null when nothing here was timed
     * @param longestMillis null when nothing here was timed
     */
    public record StepTally(
            String nodeKey,
            int ordinal,
            String capabilityRef,
            boolean capabilityGap,
            int records,
            int succeeded,
            int failed,
            int abandoned,
            int skipped,
            int reachedOnly,
            int runs,
            int timedRecords,
            Long meanMillis,
            Long longestMillis) {

        /** Runs that got here and went no further, as far as the records say. */
        public int stopped() {
            return failed + abandoned;
        }
    }
}
