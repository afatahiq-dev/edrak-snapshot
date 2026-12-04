package com.isc.edrak.learning;

import com.isc.edrak.assembly.AssemblyService;
import com.isc.edrak.common.PublicIdSequence;
import com.isc.edrak.episode.Episode;
import com.isc.edrak.episode.EpisodeService;
import com.isc.edrak.experience.ExperienceLifecycleService;
import com.isc.edrak.experience.ExperienceNotFoundException;
import com.isc.edrak.experience.ExperienceVersionRepository;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.ValidationDecision;
import com.isc.edrak.governance.ValidationRecord;
import com.isc.edrak.governance.ValidationRecordRepository;
import com.isc.edrak.observability.CorrelationId;
import com.isc.edrak.outbox.EventType;
import com.isc.edrak.outbox.OutboxRecorder;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Governed learning (section 16's {@code edrak.propose_learning}, section 22's
 * "no automatic truth promotion").
 *
 * <p>This is the sentence M10 has to make true, and the whole class exists to
 * enforce it: however much evidence stands behind a learning, it arrives
 * PROPOSED and stays there until an authority confirms it. There is no path
 * here that writes a CONFIRMED learning, no threshold that promotes one, and no
 * caller — agent or human — who can propose and confirm in the same act.
 *
 * <p>The reason is not procedural caution. A learning is a claim that goes
 * beyond its evidence: forty abandoned episodes at one step show that people
 * stopped there, and the learning says why, or what to do about it. That
 * inference is exactly the thing an enterprise should not automate, and the
 * evidence is what lets a validator check it rather than take it on trust.
 */
@Service
public class LearningService {

    static final String ACTION_PROPOSE = "LEARNING_PROPOSED";
    static final String ACTION_CONFIRM = "LEARNING_CONFIRMED";
    static final String ACTION_REJECT = "LEARNING_REJECTED";
    static final String ACTION_SUPERSEDE = "LEARNING_SUPERSEDED";
    static final String OBJECT_LEARNING_VERSION = "LEARNING_VERSION";

    private final LearningRepository learningRepository;
    private final LearningVersionRepository versionRepository;
    private final EpisodeService episodeService;
    private final ExperienceLifecycleService experienceService;
    private final ExperienceVersionRepository experienceVersionRepository;
    private final AssemblyService assemblyService;
    private final ValidationRecordRepository validationRepository;
    private final AuthorityService authorityService;
    private final AuditService auditService;
    private final OutboxRecorder outboxRecorder;
    private final PublicIdSequence publicIdSequence;
    private final Clock clock;

    public LearningService(LearningRepository learningRepository,
                           LearningVersionRepository versionRepository,
                           EpisodeService episodeService,
                           ExperienceLifecycleService experienceService,
                           ExperienceVersionRepository experienceVersionRepository,
                           AssemblyService assemblyService,
                           ValidationRecordRepository validationRepository,
                           AuthorityService authorityService,
                           AuditService auditService,
                           OutboxRecorder outboxRecorder,
                           PublicIdSequence publicIdSequence,
                           Clock clock) {
        this.learningRepository = learningRepository;
        this.versionRepository = versionRepository;
        this.episodeService = episodeService;
        this.experienceService = experienceService;
        this.experienceVersionRepository = experienceVersionRepository;
        this.assemblyService = assemblyService;
        this.validationRepository = validationRepository;
        this.authorityService = authorityService;
        this.auditService = auditService;
        this.outboxRecorder = outboxRecorder;
        this.publicIdSequence = publicIdSequence;
        this.clock = clock;
    }

    /**
     * Proposes a learning from evidence.
     *
     * <p>The cited episodes are resolved and checked to be about this
     * experience. A learning resting on evidence from somewhere else would be
     * the most convincing kind of wrong: it carries episode ids, so it looks
     * grounded, and the grounding is about a different thing entirely.
     */
    @Transactional
    public LearningVersion propose(ProposeLearningCommand command, LearningOrigin origin,
                                   CallerIdentity caller) {
        requireProposeScope(caller);

        var experience = experienceService.require(command.experienceRef());
        var experienceVersion = resolveExperienceVersion(experience.getId(), command);
        var evidence = citedEvidence(command, experience.getId(), caller);
        var assemblyVersionId = assemblyVersionOf(command);

        var now = clock.instant();
        var learning = learningRepository.save(new Learning(
                publicIdSequence.nextLearningPublicId(), experience.getId(),
                caller.subject(), now));

        var saved = versionRepository.save(new LearningVersion(
                learning, 1L, command, experienceVersion, assemblyVersionId, evidence,
                origin, null, caller.subject(), now));

        auditService.recordAllowed(caller, ACTION_PROPOSE, OBJECT_LEARNING_VERSION,
                saved.getId(), learning.getPublicId(), 1L,
                Map.of("experience", experience.getCode(),
                        "origin", origin.name(),
                        "evidenceEpisodes", evidence.size()));
        outboxRecorder.record(EventType.LEARNING_PROPOSED, OutboxRecorder.AGGREGATE_LEARNING,
                learning.getId(), learning.getPublicId(), 1L,
                Map.of("experience", experience.getCode(), "origin", origin.name()));
        return saved;
    }

    /**
     * Adds a revised version as evidence accumulates.
     *
     * <p>Held to everything {@link #propose} is held to. It used to take no
     * scope check, accept evidence from any experience and above the caller's
     * clearance, drop the assembly version, and write no outbox event, so a
     * revision was a learning version nothing downstream heard about. Nothing
     * calls it yet; it should not become the way around those rules when
     * something does.
     *
     * <p>A learning none of whose versions the caller may read answers exactly
     * as one that does not exist.
     */
    @Transactional
    public LearningVersion proposeRevision(String reference, ProposeLearningCommand command,
                                           LearningOrigin origin, CallerIdentity caller) {
        requireProposeScope(caller);
        var learning = require(reference);
        var versions = versionRepository.findByLearningIdOrderByVersionAsc(learning.getId());
        if (versions.stream().noneMatch(version -> caller.mayRead(version.getClassification()))) {
            auditService.recordDenied(caller, ACTION_PROPOSE, OBJECT_LEARNING_VERSION,
                    learning.getId(), learning.getPublicId(), null,
                    Map.of("reason", "not cleared to read the learning being revised"));
            throw new LearningNotFoundException(reference);
        }

        var experience = experienceService.require(command.experienceRef());
        if (!experience.getId().equals(learning.getExperienceId())) {
            throw new IllegalArgumentException(
                    ("Learning %s is about a different experience than %s; a revision is about "
                            + "the same thing as what it revises.").formatted(reference, command.experienceRef()));
        }
        var nextVersion = versionRepository.highestVersion(learning.getId()) + 1;
        var incumbent = versionRepository
                .findByLearningIdAndState(learning.getId(), LifecycleState.CONFIRMED)
                .map(LearningVersion::getVersion)
                .orElse(null);

        var experienceVersion = resolveExperienceVersion(learning.getExperienceId(), command);
        var evidence = citedEvidence(command, experience.getId(), caller);
        var assemblyVersionId = assemblyVersionOf(command);

        var saved = versionRepository.save(new LearningVersion(
                learning, nextVersion, command, experienceVersion, assemblyVersionId, evidence, origin,
                incumbent, caller.subject(), clock.instant()));
        auditService.recordAllowed(caller, ACTION_PROPOSE, OBJECT_LEARNING_VERSION,
                saved.getId(), learning.getPublicId(), nextVersion,
                Map.of("experience", experience.getCode(),
                        "origin", origin.name(),
                        "evidenceEpisodes", evidence.size()));
        outboxRecorder.record(EventType.LEARNING_PROPOSED, OutboxRecorder.AGGREGATE_LEARNING,
                learning.getId(), learning.getPublicId(), nextVersion,
                Map.of("experience", experience.getCode(), "origin", origin.name()));
        return saved;
    }

    private void requireProposeScope(CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            auditService.recordDenied(caller, ACTION_PROPOSE, OBJECT_LEARNING_VERSION,
                    null, null, null,
                    Map.of("reason", "missing scope " + CallerIdentity.SCOPE_PROPOSE));
            throw new NotAuthorizedException(
                    "Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE));
        }
    }

    /** The cited episodes: each about this experience, each one the caller may read. */
    private LinkedHashSet<Episode> citedEvidence(ProposeLearningCommand command, UUID experienceId,
                                                CallerIdentity caller) {
        var evidence = new LinkedHashSet<Episode>();
        for (var reference : command.episodeRefs()) {
            var episode = episodeService.require(reference);
            if (!episode.getExperienceId().equals(experienceId)) {
                throw new IllegalArgumentException(
                        ("Episode %s is evidence about a different experience. A learning "
                                + "resting on it would look grounded and be about something "
                                + "else.").formatted(reference));
            }
            if (!caller.mayRead(episode.getClassification())) {
                auditService.recordDenied(caller, ACTION_PROPOSE, OBJECT_LEARNING_VERSION,
                        episode.getId(), episode.getPublicId(), null,
                        Map.of("reason", "not cleared to read the cited evidence"));
                throw new NotAuthorizedException(
                        "Caller is not cleared to read episode %s.".formatted(reference));
            }
            evidence.add(episode);
        }
        return evidence;
    }

    private UUID assemblyVersionOf(ProposeLearningCommand command) {
        return command.assemblyVersion() == null
                ? null
                : assemblyService.requireVersion(command.experienceRef(),
                        command.assemblyVersion()).getId();
    }

    /**
     * Confirms a learning. The only path to a CONFIRMED one, and it takes an
     * authority (section 22).
     */
    @Transactional
    public LearningVersion confirm(String reference, long version, String reason,
                                   CallerIdentity caller) {
        var candidate = requireVersion(reference, version);
        requireValidationAuthority(caller, candidate, ACTION_CONFIRM);

        var now = clock.instant();
        var today = LocalDate.ofInstant(now, ZoneOffset.UTC);
        var publicId = candidate.getLearning().getPublicId();

        versionRepository.findByLearningIdAndState(
                candidate.getLearning().getId(), LifecycleState.CONFIRMED)
                .ifPresent(previous -> {
                    previous.markSuperseded(candidate.getEffectiveFrom() == null
                            ? today : candidate.getEffectiveFrom().minusDays(1));
                    versionRepository.saveAndFlush(previous);
                    auditService.recordAllowed(caller, ACTION_SUPERSEDE, OBJECT_LEARNING_VERSION,
                            previous.getId(), publicId, previous.getVersion(),
                            Map.of("supersededBy", version));
                    outboxRecorder.record(EventType.LEARNING_SUPERSEDED,
                            OutboxRecorder.AGGREGATE_LEARNING,
                            previous.getLearning().getId(), publicId, previous.getVersion(),
                            Map.of("state", "SUPERSEDED"));
                });

        candidate.transitionTo(LifecycleState.CONFIRMED);
        candidate.recordValidation(caller.subject(), authorityService.authorityLevelOf(caller), now);
        validationRepository.save(new ValidationRecord(
                candidate.getId(), OBJECT_LEARNING_VERSION, ValidationDecision.APPROVE, reason,
                caller.subject(), caller.function(), authorityService.authorityLevelOf(caller),
                now, CorrelationId.current()));
        auditService.recordAllowed(caller, ACTION_CONFIRM, OBJECT_LEARNING_VERSION,
                candidate.getId(), publicId, version,
                Map.of("reason", String.valueOf(reason),
                        "origin", candidate.getOrigin().name(),
                        "evidenceEpisodes", candidate.getEvidence().size()));
        outboxRecorder.record(EventType.LEARNING_CONFIRMED, OutboxRecorder.AGGREGATE_LEARNING,
                candidate.getLearning().getId(), publicId, version,
                Map.of("state", candidate.getState().name()));
        return candidate;
    }

    @Transactional
    public LearningVersion reject(String reference, long version, String reason,
                                  CallerIdentity caller) {
        var candidate = requireVersion(reference, version);
        requireValidationAuthority(caller, candidate, ACTION_REJECT);

        var now = clock.instant();
        var publicId = candidate.getLearning().getPublicId();
        candidate.transitionTo(LifecycleState.REJECTED);
        candidate.recordValidation(caller.subject(), authorityService.authorityLevelOf(caller), now);
        validationRepository.save(new ValidationRecord(
                candidate.getId(), OBJECT_LEARNING_VERSION, ValidationDecision.REJECT, reason,
                caller.subject(), caller.function(), authorityService.authorityLevelOf(caller),
                now, CorrelationId.current()));
        auditService.recordAllowed(caller, ACTION_REJECT, OBJECT_LEARNING_VERSION,
                candidate.getId(), publicId, version, Map.of("reason", String.valueOf(reason)));
        outboxRecorder.record(EventType.LEARNING_REJECTED, OutboxRecorder.AGGREGATE_LEARNING,
                candidate.getLearning().getId(), publicId, version,
                Map.of("state", candidate.getState().name()));
        return candidate;
    }

    /** Confirmed learnings about one experience, for recall (section 11.2). */
    @Transactional(readOnly = true)
    public List<LearningVersion> confirmedForExperience(UUID experienceId,
                                                        CallerIdentity caller) {
        return versionRepository.findConfirmedForExperience(experienceId).stream()
                .filter(version -> caller.mayRead(version.getClassification()))
                .toList();
    }

    /** Proposed learnings about an experience the caller is cleared to read (ADR-033). */
    @Transactional(readOnly = true)
    public List<LearningVersion> proposedForExperience(UUID experienceId,
                                                       CallerIdentity caller) {
        return versionRepository.findProposedForExperience(experienceId).stream()
                .filter(version -> caller.mayRead(version.getClassification()))
                .toList();
    }

    @Transactional(readOnly = true)
    public Learning require(String reference) {
        return learningRepository.findByPublicId(reference)
                .orElseThrow(() -> new LearningNotFoundException(reference));
    }

    @Transactional(readOnly = true)
    public LearningVersion requireVersion(String reference, long version) {
        var learning = require(reference);
        return versionRepository.findByLearningIdAndVersion(learning.getId(), version)
                .orElseThrow(() -> new LearningNotFoundException(reference, version));
    }

    /**
     * Which version of the experience this learning is about.
     *
     * <p>A stated version is checked rather than trusted, the way the episode
     * path checks it: evidence attributed to a version that does not exist is
     * worse than evidence with no version at all, because it looks precise.
     *
     * <p>A stated version may be a proposed one. That is deliberate — the first
     * thing learned about a first-of-its-kind experience is learned while it is
     * still a proposal, and refusing it would close the learning loop exactly
     * where it is most valuable. The learning is PROPOSED regardless, so naming
     * a proposed version records what was observed without lending it any
     * authority.
     */
    private long resolveExperienceVersion(UUID experienceId, ProposeLearningCommand command) {
        if (command.experienceVersion() != null) {
            return experienceVersionRepository
                    .findByExperienceIdAndVersion(experienceId, command.experienceVersion())
                    .map(com.isc.edrak.experience.ExperienceVersion::getVersion)
                    .orElseThrow(() -> new ExperienceNotFoundException(
                            command.experienceRef(), command.experienceVersion()));
        }
        return experienceVersionRepository
                .findByExperienceIdAndState(experienceId, LifecycleState.CONFIRMED)
                .map(com.isc.edrak.experience.ExperienceVersion::getVersion)
                .orElseThrow(() -> new ExperienceNotFoundException(
                        "%s (no confirmed version, and no version was stated)"
                                .formatted(command.experienceRef())));
    }

    private void requireValidationAuthority(CallerIdentity caller, LearningVersion version,
                                            String action) {
        if (authorityService.canValidate(caller, version.getDomainCodes())) {
            return;
        }
        auditService.recordDenied(caller, action, OBJECT_LEARNING_VERSION,
                version.getId(), version.getLearning().getPublicId(), version.getVersion(),
                Map.of("function", String.valueOf(caller.function()),
                        "domains", version.getDomainCodes()));
        if (caller.isAgent()) {
            throw new NotAuthorizedException(
                    "Agent callers may propose learnings but never confirm them "
                            + "(agent-write-mode is PROPOSE_ONLY). Evidence does not promote "
                            + "itself.");
        }
        throw new NotAuthorizedException(
                "Function %s holds no validation authority over domains %s."
                        .formatted(caller.function(), version.getDomainCodes()));
    }
}
