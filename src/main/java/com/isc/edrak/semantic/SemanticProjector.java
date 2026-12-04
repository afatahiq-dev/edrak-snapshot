package com.isc.edrak.semantic;

import com.isc.edrak.experience.ExperienceRepository;
import com.isc.edrak.experience.ExperienceVersion;
import com.isc.edrak.experience.ExperienceVersionRepository;
import com.isc.edrak.knowledge.KnowledgeEntryRepository;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.knowledge.KnowledgeVersion;
import com.isc.edrak.knowledge.KnowledgeVersionRepository;
import com.isc.edrak.outbox.ProjectionState;
import com.isc.edrak.outbox.ProjectionStateRepository;
import com.isc.edrak.outbox.ProjectionStatus;
import com.isc.edrak.outbox.ProjectionTarget;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Projects one canonical knowledge entry into the semantic index (section 18).
 *
 * <p>The projector reads the <em>current canonical state</em> of the entry
 * rather than applying the event as a delta. That makes it idempotent and
 * insensitive to event order: replaying an old event cannot resurrect stale
 * text, and a projection that ran twice is indistinguishable from one that ran
 * once. It is also what makes the rebuild command and the incremental path the
 * same code (section 20.1).
 */
@Service
public class SemanticProjector {

    private static final Logger log = LoggerFactory.getLogger(SemanticProjector.class);

    /**
     * Only what default recall may see is indexed (section 6.2). A superseded
     * or rejected version left in the index would let similarity surface a
     * claim the enterprise no longer stands behind.
     */
    private static final Set<LifecycleState> INDEXED_STATES = Set.of(LifecycleState.CONFIRMED);

    private final KnowledgeEntryRepository entryRepository;
    private final KnowledgeVersionRepository versionRepository;
    private final ExperienceRepository experienceRepository;
    private final ExperienceVersionRepository experienceVersionRepository;
    private final com.isc.edrak.constitution.ConstitutionVersionRepository constitutionVersionRepository;
    private final ProjectionStateRepository projectionStateRepository;
    private final SemanticIndex index;
    private final EmbeddingModel embeddingModel;
    private final ProjectionCeiling ceiling;
    private final Clock clock;

    public SemanticProjector(KnowledgeEntryRepository entryRepository,
                             KnowledgeVersionRepository versionRepository,
                             ExperienceRepository experienceRepository,
                             ExperienceVersionRepository experienceVersionRepository,
                             com.isc.edrak.constitution.ConstitutionVersionRepository constitutionVersionRepository,
                             ProjectionStateRepository projectionStateRepository,
                             SemanticIndex index,
                             EmbeddingModel embeddingModel,
                             ProjectionCeiling ceiling,
                             Clock clock) {
        this.entryRepository = entryRepository;
        this.versionRepository = versionRepository;
        this.experienceRepository = experienceRepository;
        this.experienceVersionRepository = experienceVersionRepository;
        this.constitutionVersionRepository = constitutionVersionRepository;
        this.projectionStateRepository = projectionStateRepository;
        this.index = index;
        this.embeddingModel = embeddingModel;
        this.ceiling = ceiling;
        this.clock = clock;
    }

    /**
     * Whether this object's text may go to the embedding provider (ADR-052,
     * condition 1). Logged when it may not, with the public id and the
     * classification and never the text.
     */
    private boolean admitted(String publicId, com.isc.edrak.common.Classification classification) {
        var profile = embeddingModel.profile();
        if (ceiling.admits(profile, classification)) {
            return true;
        }
        log.info("Withheld {} ({}) from the semantic index: the {} provider's projection ceiling is {}.",
                publicId, classification, profile.deployment(), ceiling.under(profile));
        return false;
    }

    /**
     * Experiences, the second typed object in the index (A3 ruling,
     * 2026-09-12). Same rules as knowledge for institutional memory: the
     * confirmed version is projected, the text is
     * {@link ExperienceSemanticDocument}, the identity is the experience's
     * own, and the projection record makes a stale or missing point visible
     * to the consistency check. Since ADR-033 the latest proposed version is
     * projected as well, into the working-memory plane — see
     * {@link #projectWorkingMemory}.
     */
    @Transactional
    public boolean projectExperience(UUID experienceId) {
        var experience = experienceRepository.findById(experienceId).orElse(null);
        if (experience == null) {
            removePoint(experienceId, null);
            removeWorkingPoint(experienceId, null, List.of());
            return true;
        }
        var versions = experienceVersionRepository.findByExperienceIdOrderByVersionAsc(experienceId);
        var changed = projectWorkingMemory(experience, versions);

        var indexable = versions.stream()
                .filter(version -> INDEXED_STATES.contains(version.getState()))
                .reduce((earlier, later) -> later);
        if (indexable.isEmpty()
                || !admitted(experience.getPublicId(), indexable.get().getClassification())) {
            if (removed(ProjectionTarget.QDRANT, experienceId)) {
                return changed;
            }
            removePoint(experienceId, experience.getPublicId());
            return true;
        }
        return upsertExperiencePoint(indexable.get()) || changed;
    }

    /**
     * The working-memory plane (ADR-033): the latest proposed version of the
     * experience, as its own point keyed by the version id, in the same
     * collection under {@code state = PROPOSED}. Default recall filters it
     * out inside the index; a caller who asks for work in progress and may
     * read it is nominated it by meaning.
     *
     * <p>Read from canonical state like everything else here, so a proposal
     * that was confirmed, rejected or superseded since the event is not
     * resurrected: whatever version ids are no longer the current proposal are
     * deleted from the index whether or not they were ever in it.
     */
    private boolean projectWorkingMemory(com.isc.edrak.experience.Experience experience,
                                         List<ExperienceVersion> versions) {
        var current = versions.stream()
                .filter(version -> version.getState() == LifecycleState.PROPOSED)
                .reduce((earlier, later) -> later);
        var otherVersionIds = versions.stream()
                .filter(version -> current.isEmpty() || !version.getId().equals(current.get().getId()))
                .map(ExperienceVersion::getId)
                .toList();
        if (current.isEmpty()) {
            if (removed(ProjectionTarget.QDRANT_WORKING, experience.getId())) {
                return false;
            }
            removeWorkingPoint(experience.getId(), experience.getPublicId(), otherVersionIds);
            return true;
        }
        if (!admitted(experience.getPublicId(), current.get().getClassification())) {
            if (removed(ProjectionTarget.QDRANT_WORKING, experience.getId())) {
                return false;
            }
            // The proposal's own point goes too: it may have been projected
            // before the ceiling applied, or under a self-hosted profile.
            var allVersionIds = versions.stream().map(ExperienceVersion::getId).toList();
            removeWorkingPoint(experience.getId(), experience.getPublicId(), allVersionIds);
            return true;
        }
        if (!otherVersionIds.isEmpty()) {
            index.delete(otherVersionIds);
        }
        var version = current.get();
        var profileId = embeddingModel.profile().projectionCompatibilityId();
        var recordedAs = ExperienceSemanticDocument.projectionId(profileId);
        var existing = projectionStateRepository.findByProjectionTargetAndCanonicalObjectId(
                ProjectionTarget.QDRANT_WORKING, experience.getId());
        if (existing.isPresent()
                && existing.get().getStatus() == ProjectionStatus.PROJECTED
                && existing.get().matches(version.getVersion(), version.getContentHash(), recordedAs)) {
            return false;
        }
        index.ensureCollection(embeddingModel.profile());
        var vector = embeddingModel.embedDocument(ExperienceSemanticDocument.of(version));
        index.upsert(new SemanticPoint(version.getId(), vector, SemanticPayload.of(version, profileId)));
        var now = clock.instant();
        existing.ifPresentOrElse(
                state -> state.update(version.getVersion(), version.getContentHash(), recordedAs,
                        ProjectionStatus.PROJECTED, now),
                () -> projectionStateRepository.save(new ProjectionState(
                        ProjectionTarget.QDRANT_WORKING, experience.getId(), experience.getPublicId(),
                        version.getVersion(), version.getContentHash(), recordedAs,
                        ProjectionStatus.PROJECTED, now)));
        log.debug("Projected proposed experience {} version {} into working memory.",
                experience.getPublicId(), version.getVersion());
        return true;
    }

    /**
     * Whether the projection record already says the point was removed under the current profile: then there is
     * nothing to delete again. Before 7 November 2026 every start deleted the same 90 points of experiences with
     * nothing to index and rewrote their records ("90 projections touched" on each start, record versions climbing).
     */
    private boolean removed(ProjectionTarget target, UUID objectId) {
        var profileId = embeddingModel.profile().projectionCompatibilityId();
        return projectionStateRepository.findByProjectionTargetAndCanonicalObjectId(target, objectId)
                .filter(state -> state.getStatus() == ProjectionStatus.REMOVED)
                .filter(state -> profileId.equals(state.getEmbeddingProfile()))
                .isPresent();
    }

    private void removeWorkingPoint(UUID experienceId, String publicId, List<UUID> versionIds) {
        if (!versionIds.isEmpty()) {
            index.delete(versionIds);
        }
        var now = clock.instant();
        // Recorded even when nothing had been projected, so the removal is not repeated on every start.
        projectionStateRepository
                .findByProjectionTargetAndCanonicalObjectId(ProjectionTarget.QDRANT_WORKING, experienceId)
                .ifPresentOrElse(state -> state.update(state.getCanonicalVersion(), state.getContentHash(),
                        embeddingModel.profile().projectionCompatibilityId(),
                        ProjectionStatus.REMOVED, now),
                        () -> projectionStateRepository.save(new ProjectionState(
                                ProjectionTarget.QDRANT_WORKING, experienceId, publicId, 0L, "",
                                embeddingModel.profile().projectionCompatibilityId(), ProjectionStatus.REMOVED, now)));
        log.debug("Working memory holds no proposal for {}.", publicId == null ? experienceId : publicId);
    }

    private boolean upsertExperiencePoint(ExperienceVersion version) {
        var profileId = embeddingModel.profile().projectionCompatibilityId();
        var objectId = version.getExperience().getId();
        var recordedAs = ExperienceSemanticDocument.projectionId(profileId);
        var existing = projectionStateRepository.findByProjectionTargetAndCanonicalObjectId(
                ProjectionTarget.QDRANT, objectId);
        if (existing.isPresent()
                && existing.get().matches(version.getVersion(), version.getContentHash(), recordedAs)) {
            return false;
        }
        index.ensureCollection(embeddingModel.profile());
        var vector = embeddingModel.embedDocument(ExperienceSemanticDocument.of(version));
        index.upsert(new SemanticPoint(objectId, vector, SemanticPayload.of(version, profileId)));

        var now = clock.instant();
        existing.ifPresentOrElse(
                state -> state.update(version.getVersion(), version.getContentHash(), recordedAs,
                        ProjectionStatus.PROJECTED, now),
                () -> projectionStateRepository.save(new ProjectionState(
                        ProjectionTarget.QDRANT, objectId, version.getExperience().getPublicId(),
                        version.getVersion(), version.getContentHash(), recordedAs,
                        ProjectionStatus.PROJECTED, now)));
        log.debug("Projected experience {} version {} into the semantic index.",
                version.getExperience().getPublicId(), version.getVersion());
        return true;
    }

    /**
     * A Constitution principle in the semantic index.
     *
     * <p>Only the confirmed version, like everything else: an unconfirmed
     * principle is a proposal, and a design should not be steered by a
     * standard nobody has adopted.
     *
     * <p>Indexed so that a conversation can be handed the two or three
     * principles that bear on the matter rather than all nineteen in every
     * prompt. Nothing else changes: every semantic search states the object
     * type it wants as a MUST filter, so knowledge recall keeps returning
     * knowledge and experience recall keeps returning experiences.
     */
    @Transactional
    public boolean projectPrinciple(UUID principleId) {
        var confirmed = constitutionVersionRepository
                .findByPrincipleIdAndState(principleId, LifecycleState.CONFIRMED)
                .orElse(null);
        if (confirmed == null) {
            return false;
        }
        if (!admitted(confirmed.getPrinciple().getPublicId(), confirmed.getClassification())) {
            removePoint(confirmed.getPrinciple().getId(), confirmed.getPrinciple().getPublicId());
            return true;
        }
        var profileId = embeddingModel.profile().projectionCompatibilityId();
        var objectId = confirmed.getPrinciple().getId();
        var existing = projectionStateRepository.findByProjectionTargetAndCanonicalObjectId(
                ProjectionTarget.QDRANT, objectId);
        var hash = confirmed.getContentHash() == null ? "" : confirmed.getContentHash();
        if (existing.isPresent() && existing.get().matches(confirmed.getVersion(), hash, profileId)) {
            return false;
        }
        index.ensureCollection(embeddingModel.profile());
        var vector = embeddingModel.embedDocument(PrincipleSemanticDocument.of(confirmed));
        index.upsert(new SemanticPoint(objectId, vector, SemanticPayload.of(confirmed, profileId)));

        var now = clock.instant();
        existing.ifPresentOrElse(
                state -> state.update(confirmed.getVersion(), hash, profileId, ProjectionStatus.PROJECTED, now),
                () -> projectionStateRepository.save(new ProjectionState(
                        ProjectionTarget.QDRANT, objectId, confirmed.getPrinciple().getPublicId(),
                        confirmed.getVersion(), hash, profileId, ProjectionStatus.PROJECTED, now)));
        log.debug("Projected principle {} version {} into the semantic index.",
                confirmed.getPrinciple().getCode(), confirmed.getVersion());
        return true;
    }

    /**
     * Brings the index in line with canonical state for one entry.
     *
     * @return whether anything was written; false means the index already held
     *         exactly this version under this embedding profile
     */
    @Transactional
    public boolean project(UUID knowledgeEntryId) {
        var entry = entryRepository.findById(knowledgeEntryId).orElse(null);
        if (entry == null) {
            // The canonical record is gone; the index must not keep its shadow.
            removePoint(knowledgeEntryId, null);
            return true;
        }
        var indexable = versionRepository
                .findByEntryIdAndState(knowledgeEntryId, LifecycleState.CONFIRMED)
                .filter(version -> INDEXED_STATES.contains(version.getState()));
        if (indexable.isEmpty()
                || !admitted(entry.getPublicId(), indexable.get().getClassification())) {
            removePoint(knowledgeEntryId, entry.getPublicId());
            return true;
        }
        return upsertPoint(indexable.get());
    }

    private boolean upsertPoint(KnowledgeVersion version) {
        // Projection identity: this is written beside the vector and compared
        // on every consistency check.
        var profileId = embeddingModel.profile().projectionCompatibilityId();
        var existing = projectionStateRepository.findByProjectionTargetAndCanonicalObjectId(
                ProjectionTarget.QDRANT, version.getEntry().getId());
        if (existing.isPresent()
                && existing.get().matches(version.getVersion(), version.getContentHash(), profileId)) {
            return false;
        }

        index.ensureCollection(embeddingModel.profile());
        var vector = embeddingModel.embedDocument(SemanticText.of(version));
        index.upsert(new SemanticPoint(
                version.getEntry().getId(),
                vector,
                SemanticPayload.of(version, profileId)));

        var now = clock.instant();
        existing.ifPresentOrElse(
                state -> state.update(version.getVersion(), version.getContentHash(), profileId,
                        ProjectionStatus.PROJECTED, now),
                () -> projectionStateRepository.save(new ProjectionState(
                        ProjectionTarget.QDRANT,
                        version.getEntry().getId(),
                        version.getEntry().getPublicId(),
                        version.getVersion(),
                        version.getContentHash(),
                        profileId,
                        ProjectionStatus.PROJECTED,
                        now)));
        log.debug("Projected {} version {} into the semantic index.",
                version.getEntry().getPublicId(), version.getVersion());
        return true;
    }

    private void removePoint(UUID knowledgeEntryId, String publicId) {
        index.delete(List.of(knowledgeEntryId));
        var now = clock.instant();
        projectionStateRepository
                .findByProjectionTargetAndCanonicalObjectId(ProjectionTarget.QDRANT, knowledgeEntryId)
                .ifPresentOrElse(
                        state -> state.update(state.getCanonicalVersion(), state.getContentHash(),
                                embeddingModel.profile().projectionCompatibilityId(),
                                ProjectionStatus.REMOVED, now),
                        () -> projectionStateRepository.save(new ProjectionState(
                                ProjectionTarget.QDRANT, knowledgeEntryId, publicId, 0L,
                                "", embeddingModel.profile().projectionCompatibilityId(),
                                ProjectionStatus.REMOVED, now)));
        log.debug("Removed {} from the semantic index.", publicId == null ? knowledgeEntryId : publicId);
    }
}
