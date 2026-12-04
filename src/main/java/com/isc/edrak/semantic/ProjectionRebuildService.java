package com.isc.edrak.semantic;

import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.knowledge.KnowledgeVersionRepository;
import com.isc.edrak.outbox.EventType;
import com.isc.edrak.outbox.OutboxRecorder;
import com.isc.edrak.outbox.ProjectionStateRepository;
import com.isc.edrak.outbox.ProjectionStatus;
import com.isc.edrak.outbox.ProjectionTarget;
import com.isc.edrak.security.CallerIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;
import java.util.Map;

/**
 * Rebuilds the semantic index from PostgreSQL (specification section 20.1:
 * "Deleting Qdrant and rebuilding from PostgreSQL must recover semantic
 * index").
 *
 * <p>This is a first-class, tested operation rather than a script written
 * during an incident. It is what makes ADR-001 true in practice: if the index
 * can always be reconstructed, then losing it is an availability problem and
 * never a data-loss one, and the claim that Qdrant is derived rather than
 * authoritative is something the build checks rather than something the
 * architecture document asserts.
 *
 * <p>It is also the migration path of section 9.3: a change of embedding
 * profile invalidates every stored vector, and re-embedding is a rebuild rather
 * than an in-place mutation of knowledge that has not changed.
 */
@Service
public class ProjectionRebuildService {

    private static final Logger log = LoggerFactory.getLogger(ProjectionRebuildService.class);

    static final String ACTION_REBUILD = "PROJECTION_REBUILD";
    static final String OBJECT_PROJECTION = "PROJECTION";

    private final KnowledgeVersionRepository versionRepository;
    private final com.isc.edrak.experience.ExperienceVersionRepository experienceVersionRepository;
    private final com.isc.edrak.constitution.ConstitutionVersionRepository constitutionVersionRepository;
    private final ProjectionStateRepository projectionStateRepository;
    private final SemanticProjector projector;
    private final SemanticIndex index;
    private final EmbeddingModel embeddingModel;
    private final ProjectionCeiling ceiling;
    private final OutboxRecorder outboxRecorder;
    private final AuditService auditService;
    private final Clock clock;

    /**
     * When this process last rebuilt. Held in memory on purpose: it answers
     * "has anyone rebuilt since this instance started", which is the question an
     * operator following the runbook is actually asking. A durable record of
     * every rebuild is the audit trail's job, and it already keeps one.
     */
    private volatile java.time.Instant lastRebuildAt;

    public ProjectionRebuildService(KnowledgeVersionRepository versionRepository,
                                    com.isc.edrak.experience.ExperienceVersionRepository experienceVersionRepository,
                                    com.isc.edrak.constitution.ConstitutionVersionRepository constitutionVersionRepository,
                                    ProjectionStateRepository projectionStateRepository,
                                    SemanticProjector projector,
                                    SemanticIndex index,
                                    EmbeddingModel embeddingModel,
                                    ProjectionCeiling ceiling,
                                    OutboxRecorder outboxRecorder,
                                    AuditService auditService,
                                    Clock clock) {
        this.versionRepository = versionRepository;
        this.experienceVersionRepository = experienceVersionRepository;
        this.constitutionVersionRepository = constitutionVersionRepository;
        this.projectionStateRepository = projectionStateRepository;
        this.projector = projector;
        this.index = index;
        this.embeddingModel = embeddingModel;
        this.ceiling = ceiling;
        this.outboxRecorder = outboxRecorder;
        this.auditService = auditService;
        this.clock = clock;
    }

    /**
     * Drops the collection and re-projects every confirmed version.
     *
     * <p>Rebuilding is an administrative act on the whole index, so it takes
     * the validate scope: a caller who cannot decide what is true should not be
     * able to decide what is discoverable either.
     */
    @Transactional
    public RebuildReport rebuild(CallerIdentity caller) {
        requireAdminAuthority(caller);
        var startedAt = clock.instant();

        index.dropCollection();
        projectionStateRepository.deleteByProjectionTarget(ProjectionTarget.QDRANT);
        projectionStateRepository.deleteByProjectionTarget(ProjectionTarget.QDRANT_WORKING);
        index.ensureCollection(embeddingModel.profile());

        var confirmed = versionRepository.findByState(LifecycleState.CONFIRMED);
        var projected = 0;
        for (var version : confirmed) {
            projector.project(version.getEntry().getId());
            projected++;
        }
        // Experiences are the second typed object in the index (A3 ruling).
        for (var version : experienceVersionRepository.findByState(LifecycleState.CONFIRMED)) {
            projector.projectExperience(version.getExperience().getId());
            projected++;
        }
        // The Constitution. Absent from this loop until 3 October, and the
        // absence was not theoretical: the 19 principles were confirmed on
        // 16 September, projectPrinciple shipped on 26 September, and a
        // published event is never reprocessed — so they were consumed by a
        // projector that had no semantic branch for them and stayed out of the
        // index for seventeen days while /actuator/cognitive reported
        // CONSISTENT. Worse, this method is the only operator remedy for that
        // state, and without this loop it *removed* the fix: drop the
        // collection, re-project everything except principles. A recovery path
        // that regresses the thing it recovers is worse than none, because
        // somebody will run it believing otherwise.
        var principles = 0;
        for (var version : constitutionVersionRepository.findByState(LifecycleState.CONFIRMED)) {
            projector.projectPrinciple(version.getPrinciple().getId());
            principles++;
            projected++;
        }

        // Working memory (ADR-033): every experience with a proposal in
        // progress. One projection per experience whatever it holds, so an
        // experience that is both confirmed and re-proposed is not projected
        // twice; the projector reads canonical state and places both points.
        var working = 0;
        for (var experienceId : experiencesWithProposals()) {
            var alreadyProjected = experienceVersionRepository
                    .findByExperienceIdAndState(experienceId, LifecycleState.CONFIRMED).isPresent();
            if (!alreadyProjected) {
                projector.projectExperience(experienceId);
            }
            working++;
        }

        lastRebuildAt = clock.instant();
        var report = new RebuildReport(
                // What the index now holds, so it is the projection identity —
                // the consistency check compares against exactly this.
                embeddingModel.profile().projectionCompatibilityId(),
                projected,
                index.countPoints(List.of(LifecycleState.CONFIRMED)),
                java.time.Duration.between(startedAt, clock.instant()).toMillis(),
                working,
                index.countPoints(List.of(LifecycleState.PROPOSED)));

        // The event and the audit row record the full semantic identity, not
        // the projection one. They answer "which model did this", and a reader
        // asking that a year later needs the query convention too — it is part
        // of what the model was, even though it changed nothing in the index.
        var semanticId = embeddingModel.profile().semanticProfileId();
        outboxRecorder.recordStandalone(EventType.PROJECTION_REBUILD_REQUESTED,
                OutboxRecorder.AGGREGATE_PROJECTION, java.util.UUID.randomUUID(),
                Map.of("target", ProjectionTarget.QDRANT.name(),
                        "projected", projected,
                        "embeddingProfile", semanticId,
                        "projectionCompatibilityId", report.embeddingProfile()));
        auditService.recordAllowed(caller, ACTION_REBUILD, OBJECT_PROJECTION,
                null, null, null,
                Map.of("target", ProjectionTarget.QDRANT.name(),
                        "projected", projected,
                        "embeddingProfile", semanticId));
        log.info("Rebuilt the semantic index: {} confirmed versions and {} proposals in progress "
                        + "projected under profile {} (projection identity {}).",
                projected, working, semanticId, report.embeddingProfile());
        return report;
    }

    /** Experiences holding at least one proposed version, each once. */
    private java.util.Set<java.util.UUID> experiencesWithProposals() {
        var ids = new java.util.LinkedHashSet<java.util.UUID>();
        for (var version : experienceVersionRepository.findByState(LifecycleState.PROPOSED)) {
            ids.add(version.getExperience().getId());
        }
        return ids;
    }

    /**
     * Compares what the index holds against canonical state without changing
     * either (section 19: consistency-check commands are mandatory).
     */
    @Transactional(readOnly = true)
    public ConsistencyReport checkConsistency() {
        var confirmed = versionRepository.findByState(LifecycleState.CONFIRMED);
        var confirmedExperiences = experienceVersionRepository.findByState(LifecycleState.CONFIRMED);
        // Staleness is a projection question: a profile whose only change is
        // how queries are phrased has not invalidated a single stored vector.
        var profileId = embeddingModel.profile().projectionCompatibilityId();
        var stale = 0;
        var missing = 0;
        // Withheld by the projection ceiling (ADR-052): canonical, deliberately
        // absent from the index, and so neither missing nor expected in it.
        var withheld = 0;
        var profile = embeddingModel.profile();
        for (var version : confirmed) {
            if (!ceiling.admits(profile, version.getClassification())) {
                withheld++;
                continue;
            }
            var state = projectionStateRepository.findByProjectionTargetAndCanonicalObjectId(
                    ProjectionTarget.QDRANT, version.getEntry().getId()).orElse(null);
            if (state == null || state.getStatus() != ProjectionStatus.PROJECTED) {
                missing++;
            } else if (!state.matches(version.getVersion(), version.getContentHash(), profileId)) {
                stale++;
            }
        }
        // The same test for every confirmed experience: a typed object that is
        // canonical and unprojected is missing from discovery, whatever its type.
        for (var version : confirmedExperiences) {
            if (!ceiling.admits(profile, version.getClassification())) {
                withheld++;
                continue;
            }
            var state = projectionStateRepository.findByProjectionTargetAndCanonicalObjectId(
                    ProjectionTarget.QDRANT, version.getExperience().getId()).orElse(null);
            if (state == null || state.getStatus() != ProjectionStatus.PROJECTED) {
                missing++;
            } else if (!state.matches(version.getVersion(), version.getContentHash(),
                    ExperienceSemanticDocument.projectionId(profileId))) {
                stale++;
            }
        }
        // And the Constitution, for the reason the rebuild now carries it: this
        // check answered "consistent" for seventeen days over an index holding
        // none of the 19 confirmed principles, because it did not look. A
        // consistency check that cannot see a whole object type is not a check
        // of consistency; it is a check of the types somebody remembered.
        var confirmedPrinciples = constitutionVersionRepository.findByState(LifecycleState.CONFIRMED);
        for (var version : confirmedPrinciples) {
            if (!ceiling.admits(profile, version.getClassification())) {
                withheld++;
                continue;
            }
            var state = projectionStateRepository.findByProjectionTargetAndCanonicalObjectId(
                    ProjectionTarget.QDRANT, version.getPrinciple().getId()).orElse(null);
            if (state == null || state.getStatus() != ProjectionStatus.PROJECTED) {
                missing++;
            } else if (!state.matches(version.getVersion(), version.getContentHash(), profileId)) {
                stale++;
            }
        }

        // Working memory (ADR-033): the latest proposal of every experience
        // that has one must be in the index too — an agent continuing that
        // work is otherwise told there is none. Counted into the same missing
        // and stale totals, reported beside the institutional figures.
        var workingVersions = 0;
        for (var experienceId : experiencesWithProposals()) {
            var latest = experienceVersionRepository
                    .findByExperienceIdOrderByVersionAsc(experienceId).stream()
                    .filter(version -> version.getState() == LifecycleState.PROPOSED)
                    .reduce((earlier, later) -> later)
                    .orElseThrow();
            if (!ceiling.admits(profile, latest.getClassification())) {
                withheld++;
                continue;
            }
            workingVersions++;
            var state = projectionStateRepository.findByProjectionTargetAndCanonicalObjectId(
                    ProjectionTarget.QDRANT_WORKING, experienceId).orElse(null);
            if (state == null || state.getStatus() != ProjectionStatus.PROJECTED) {
                missing++;
            } else if (!state.matches(latest.getVersion(), latest.getContentHash(),
                    ExperienceSemanticDocument.projectionId(profileId))) {
                stale++;
            }
        }
        var lastProjected = projectionStateRepository
                .lastProjectedAt(ProjectionTarget.QDRANT, ProjectionStatus.PROJECTED)
                .map(Object::toString).orElse(null);
        var collectionExists = index.collectionExists();
        return new ConsistencyReport(
                profileId,
                // Every confirmed version the institutional plane is supposed to
                // hold, principles included since 3 October. Leaving them out of
                // this count is how "pointsInIndex == confirmedVersions" stayed
                // true over an index missing all nineteen of them.
                confirmed.size() + confirmedExperiences.size() + confirmedPrinciples.size() - withheldInstitutional(
                        profile, confirmed, confirmedExperiences, confirmedPrinciples),
                collectionExists ? index.countPoints(List.of(LifecycleState.CONFIRMED)) : 0L,
                missing,
                stale,
                projectionStateRepository.countByProjectionTargetAndStatus(
                        ProjectionTarget.QDRANT, ProjectionStatus.FAILED)
                        + projectionStateRepository.countByProjectionTargetAndStatus(
                        ProjectionTarget.QDRANT_WORKING, ProjectionStatus.FAILED),
                projectionStateRepository.countByProjectionTargetAndStatus(
                        ProjectionTarget.QDRANT, ProjectionStatus.PROJECTED),
                lastProjected,
                lastRebuildAt == null ? null : lastRebuildAt.toString(),
                workingVersions,
                collectionExists ? index.countPoints(List.of(LifecycleState.PROPOSED)) : 0L,
                withheld);
    }

    /** How many confirmed versions the ceiling keeps out of the institutional plane. */
    private int withheldInstitutional(EmbeddingProfile profile,
                                      List<com.isc.edrak.knowledge.KnowledgeVersion> knowledge,
                                      List<com.isc.edrak.experience.ExperienceVersion> experiences,
                                      List<com.isc.edrak.constitution.ConstitutionVersion> principles) {
        var count = 0;
        for (var v : knowledge) {
            count += ceiling.admits(profile, v.getClassification()) ? 0 : 1;
        }
        for (var v : experiences) {
            count += ceiling.admits(profile, v.getClassification()) ? 0 : 1;
        }
        for (var v : principles) {
            count += ceiling.admits(profile, v.getClassification()) ? 0 : 1;
        }
        return count;
    }

    private void requireAdminAuthority(CallerIdentity caller) {
        if (caller.isAgent() || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            auditService.recordDenied(caller, ACTION_REBUILD, OBJECT_PROJECTION,
                    null, null, null, Map.of("reason", "rebuild requires validation authority"));
            // Names the requirement rather than gesturing at it. The published
            // OpenAPI declares no security scheme for admin paths, so this
            // refusal is where an operator finds out what is needed — and an
            // operator who cannot discover the authority has no rebuild
            // procedure, only a rebuild endpoint.
            throw new NotAuthorizedException(
                    "Rebuilding a projection requires a human identity holding the "
                            + "edrak.validate scope. This is deliberately not available to an "
                            + "agent: a rebuild discards and rewrites a derived store, and "
                            + "nothing an agent can call may do that.");
        }
    }

    /**
     * @param embeddingProfile the profile the index was rebuilt under
     * @param projected        confirmed canonical versions re-projected
     * @param pointsInIndex    institutional (confirmed) points the index reports afterwards
     * @param durationMillis   how long it took, for capacity planning
     * @param workingProjected experiences with a proposal in progress, projected into working memory
     * @param workingPoints    working-memory (proposed) points the index reports afterwards
     */
    public record RebuildReport(String embeddingProfile, int projected, long pointsInIndex,
                                long durationMillis, int workingProjected, long workingPoints) {
    }

    /**
     * @param missing         versions, of either plane, the index has no projection record for
     * @param stale           projections recorded against a different version, content
     *                        hash or embedding profile
     * @param pointsInIndex   institutional (confirmed) points
     * @param workingVersions experiences with a proposal in progress that working memory must hold
     * @param workingPoints   working-memory (proposed) points the index holds
     */
    public record ConsistencyReport(String embeddingProfile, int confirmedVersions,
                                    long pointsInIndex, int missing, int stale, long failed,
                                    long projectedVersions, String lastSuccessfulProjection,
                                    String lastRebuild, int workingVersions, long workingPoints,
                                    int withheldVersions) {

        /** The shape the REST contract has always returned, for callers of it. */
        public ConsistencyReport(String embeddingProfile, int confirmedVersions,
                                 long pointsInIndex, int missing, int stale, long failed) {
            this(embeddingProfile, confirmedVersions, pointsInIndex, missing, stale, failed,
                    0L, null, null, 0, 0L, 0);
        }

        public boolean isConsistent() {
            return missing == 0 && stale == 0 && failed == 0;
        }
    }
}
