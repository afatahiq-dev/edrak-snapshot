package com.isc.edrak.episode;

import com.isc.edrak.assembly.AssemblyService;
import com.isc.edrak.common.PublicIdSequence;
import com.isc.edrak.experience.ExperienceLifecycleService;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.observability.CorrelationId;
import com.isc.edrak.outbox.EventType;
import com.isc.edrak.outbox.OutboxRecorder;
import com.isc.edrak.security.CallerIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Recording runtime evidence (section 16, {@code edrak.record_episode}).
 *
 * <p>An episode is recorded, not proposed. Every other governed object here is
 * a claim about the enterprise and waits for an authority; an episode is an
 * observation of something that already happened, and asking a validator to
 * confirm it would be asking them to attest to a fact they were not present
 * for. Nothing is gained and something is lost: evidence that waits for
 * approval is evidence nobody bothers to send.
 *
 * <p>What replaces approval is attribution and immutability. Every episode
 * names who recorded it, and nothing can edit it afterwards — an episode that
 * could change after a learning cited it would let the evidence move under the
 * claim.
 *
 * <p>The version is taken from the caller rather than resolved to whatever is
 * current. The runtime knows which version it ran; Edrak does not, and guessing
 * would attribute evidence to a composition confirmed after the run happened.
 *
 * <p>Step detail, when a runtime has it, arrives on the same command and is
 * written in the same transaction ({@link EpisodeStepService}). It is optional
 * and usually absent: most runs were never watched at that resolution, and an
 * episode with no steps is a complete observation rather than a half-recorded
 * one.
 */
@Service
public class EpisodeService {

    private static final Logger log = LoggerFactory.getLogger(EpisodeService.class);

    static final String ACTION_RECORD = "EPISODE_RECORDED";
    static final String OBJECT_EPISODE = "EPISODE";

    private final EpisodeRepository episodeRepository;
    private final EpisodeStepService stepService;
    private final ExperienceLifecycleService experienceService;
    private final com.isc.edrak.experience.ExperienceVersionRepository experienceVersionRepository;
    private final AssemblyService assemblyService;
    private final com.isc.edrak.outcome.OutcomeDefinitionService outcomeService;
    private final AuditService auditService;
    private final OutboxRecorder outboxRecorder;
    private final PublicIdSequence publicIdSequence;
    private final Clock clock;

    public EpisodeService(EpisodeRepository episodeRepository,
                          EpisodeStepService stepService,
                          ExperienceLifecycleService experienceService,
                          com.isc.edrak.experience.ExperienceVersionRepository
                                  experienceVersionRepository,
                          AssemblyService assemblyService,
                          com.isc.edrak.outcome.OutcomeDefinitionService outcomeService,
                          AuditService auditService,
                          OutboxRecorder outboxRecorder,
                          PublicIdSequence publicIdSequence,
                          Clock clock) {
        this.episodeRepository = episodeRepository;
        this.stepService = stepService;
        this.experienceService = experienceService;
        this.experienceVersionRepository = experienceVersionRepository;
        this.assemblyService = assemblyService;
        this.outcomeService = outcomeService;
        this.auditService = auditService;
        this.outboxRecorder = outboxRecorder;
        this.publicIdSequence = publicIdSequence;
        this.clock = clock;
    }

    /**
     * Records what happened when an experience ran.
     *
     * <p>Recording the same execution twice would double every count drawn from
     * it, so a repeat of an external reference returns the original rather than
     * creating a second episode. That is the quietest way evidence gets
     * corrupted, and a retry after a timeout is the normal case rather than the
     * exceptional one.
     */
    @Transactional
    public Episode record(RecordEpisodeCommand command, CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            auditService.recordDenied(caller, ACTION_RECORD, OBJECT_EPISODE, null, null, null,
                    Map.of("reason", "missing scope " + CallerIdentity.SCOPE_PROPOSE));
            throw new NotAuthorizedException(
                    "Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE));
        }

        if (command.externalReference() != null) {
            var existing = episodeRepository.findByExternalReference(command.externalReference());
            if (existing.isPresent()) {
                log.debug("Episode for external reference {} already recorded as {}.",
                        command.externalReference(), existing.get().getPublicId());
                return existing.get();
            }
        }

        var experience = experienceService.require(command.experienceRef());
        var experienceVersion = resolveExperienceVersion(experience.getId(), command);

        UUID assemblyVersionId = null;
        Long assemblyVersion = null;
        if (command.assemblyVersion() != null) {
            var assembly = assemblyService.requireVersion(
                    command.experienceRef(), command.assemblyVersion());
            assemblyVersionId = assembly.getId();
            assemblyVersion = assembly.getVersion();
        }

        // Resolved before the episode is built, so an undefined metric is
        // refused whole rather than leaving a half-recorded run. The episode
        // itself is taken as stated; a metric code is not an observation but a
        // reference to a standing definition, and a reference to nothing is a
        // typo that would put a number in the evidence base no aggregate ever
        // includes.
        var definitions = outcomeService.resolveAll(command.measurements().stream()
                .map(RecordEpisodeCommand.Measurement::metricCode)
                .toList());

        var now = clock.instant();
        var episode = new Episode(
                publicIdSequence.nextEpisodePublicId(), experience.getId(), experienceVersion,
                assemblyVersionId, assemblyVersion, command, caller.subject(),
                CorrelationId.current(), now);
        for (var measurement : command.measurements()) {
            episode.addMeasurement(new OutcomeMeasurement(
                    episode, measurement, definitions.get(measurement.metricCode()), now));
        }
        var saved = episodeRepository.save(episode);

        // Inside the same transaction, so a run and its steps commit together
        // or not at all. That is also what makes the external-reference
        // idempotency above cover the steps: a retry that finds the episode
        // finds its steps, because the first call could not have written one
        // without the other.
        var steps = stepService.recordWith(saved, command.steps(), caller);

        auditService.recordAllowed(caller, ACTION_RECORD, OBJECT_EPISODE,
                saved.getId(), saved.getPublicId(), experienceVersion,
                Map.of("experience", experience.getCode(),
                        "status", saved.getStatus().name(),
                        "environment", saved.getEnvironment(),
                        "measurements", saved.getMeasurements().size(),
                        "steps", steps.size()));
        outboxRecorder.record(EventType.EPISODE_RECORDED, OutboxRecorder.AGGREGATE_EPISODE,
                saved.getId(), saved.getPublicId(), experienceVersion,
                Map.of("experience", experience.getCode(),
                        "status", saved.getStatus().name()));
        return saved;
    }

    @Transactional(readOnly = true)
    public Episode require(String publicId) {
        return episodeRepository.findByPublicId(publicId)
                .orElseThrow(() -> new EpisodeNotFoundException(publicId));
    }

    /** Everything observed of one experience, newest first. */
    @Transactional(readOnly = true)
    public List<Episode> forExperience(String reference, CallerIdentity caller) {
        var experience = experienceService.require(reference);
        var episodes = episodeRepository
                .findByExperienceIdOrderByStartedAtDesc(experience.getId()).stream()
                .filter(episode -> caller.mayRead(episode.getClassification()))
                .toList();
        auditService.recordRead(caller, ACTION_RECORD + "_READ", OBJECT_EPISODE,
                experience.getId(), experience.getPublicId(), null,
                Map.of("experience", experience.getCode(), "returned", episodes.size()));
        return episodes;
    }

    /**
     * The stated version, or the confirmed one when the caller did not say.
     *
     * <p>Defaulting is a convenience for a runtime that only ever runs what is
     * current. A runtime that ran something else and did not say so produces
     * evidence attributed to the wrong version, which is why the field exists
     * at all.
     */
    private long resolveExperienceVersion(UUID experienceId, RecordEpisodeCommand command) {
        if (command.experienceVersion() != null) {
            return experienceVersionRepository
                    .findByExperienceIdAndVersion(experienceId, command.experienceVersion())
                    .map(com.isc.edrak.experience.ExperienceVersion::getVersion)
                    .orElseThrow(() -> new com.isc.edrak.experience.ExperienceNotFoundException(
                            command.experienceRef(), command.experienceVersion()));
        }
        return experienceVersionRepository
                .findByExperienceIdAndState(experienceId,
                        com.isc.edrak.governance.LifecycleState.CONFIRMED)
                .map(com.isc.edrak.experience.ExperienceVersion::getVersion)
                .orElseThrow(() -> new com.isc.edrak.experience.ExperienceNotFoundException(
                        "%s (no confirmed version, and no version was stated)"
                                .formatted(command.experienceRef())));
    }
}
