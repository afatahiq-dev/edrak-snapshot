package com.isc.edrak.experience;

import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.LifecycleState;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ExperienceVersionRepository extends JpaRepository<ExperienceVersion, UUID> {

    Optional<ExperienceVersion> findByExperienceIdAndVersion(UUID experienceId, long version);

    Optional<ExperienceVersion> findByExperienceIdAndState(UUID experienceId, LifecycleState state);

    List<ExperienceVersion> findByExperienceIdOrderByVersionAsc(UUID experienceId);

    List<ExperienceVersion> findByState(LifecycleState state);

    /** The versions an external suggestion produced, by the {@code ENR-} request named as their origin. */
    List<ExperienceVersion> findByOriginRefOrderByCreatedAtAsc(String originRef);

    /**
     * Every version of one experience, addressed by its public id.
     *
     * <p>For asking whether anything of an experience still stands — a question
     * that belongs to the experience rather than to any one version of it.
     */
    @Query("select v from ExperienceVersion v where v.experience.publicId = :publicId")
    List<ExperienceVersion> findByExperiencePublicId(@Param("publicId") String publicId);

    @Query("select coalesce(max(v.version), 0) from ExperienceVersion v "
            + "where v.experience.id = :experienceId")
    long highestVersion(@Param("experienceId") UUID experienceId);

    /**
     * Every identifier an experience can be addressed by, with just enough of
     * its standing to decide whether a given caller may be told it exists.
     *
     * <p>For {@link ExperienceReferenceSuggester} alone: when a lookup misses,
     * the only way to offer the right code is to know which codes there are.
     * One row per version rather than per experience, because the name an agent
     * may have searched by lives on the version and changes between them.
     *
     * <p>Deliberately a projection and not the entities: this runs on a failed
     * read, and a failed read must not load the whole plane to apologise for
     * itself.
     */
    @Query("select e.code as code, e.publicId as publicId, v.name as name, "
            + "v.state as state, v.classification as classification "
            + "from ExperienceVersion v join v.experience e "
            + "order by e.publicId asc, v.version asc")
    List<ReferenceCandidate> referenceCandidates(Pageable pageable);

    /** One addressable identifier of one experience version. */
    interface ReferenceCandidate {
        String getCode();

        String getPublicId();

        String getName();

        LifecycleState getState();

        Classification getClassification();
    }

    /**
     * Confirming supersedes the incumbent, so it is locked to keep two
     * concurrent confirmations from each believing they superseded it.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select v from ExperienceVersion v "
            + "where v.experience.id = :experienceId and v.state = :state")
    Optional<ExperienceVersion> findAndLockByExperienceIdAndState(
            @Param("experienceId") UUID experienceId, @Param("state") LifecycleState state);

    /**
     * Confirmed experiences that touch any of the given domains — the candidate
     * set for similar-experience recall (section 12).
     *
     * <p>Domain overlap is a coarse filter, not the similarity itself: it
     * narrows to experiences that could plausibly be relevant so that the
     * structural comparison runs over a bounded set rather than the whole
     * repository. With no domains given it returns every confirmed experience,
     * which is the correct answer to an unscoped question.
     */
    @Query(value = """
            SELECT * FROM experience_version v
            WHERE v.state = 'CONFIRMED'
              AND (:noDomains = TRUE OR v.domain_codes && CAST(:domains AS text[]))
            """, nativeQuery = true)
    List<ExperienceVersion> confirmedInDomains(@Param("domains") String[] domains,
                                               @Param("noDomains") boolean noDomains);

    /**
     * Proposed experience versions that touch any of the given domains — the
     * working-memory candidate set (ADR-033). Every proposed version comes
     * back; the caller keeps the latest per experience, which is the one
     * working memory projects.
     */
    @Query(value = """
            SELECT * FROM experience_version v
            WHERE v.state = 'PROPOSED'
              AND (:noDomains = TRUE OR v.domain_codes && CAST(:domains AS text[]))
            ORDER BY v.experience_id, v.version
            """, nativeQuery = true)
    List<ExperienceVersion> proposedInDomains(@Param("domains") String[] domains,
                                              @Param("noDomains") boolean noDomains);
}
