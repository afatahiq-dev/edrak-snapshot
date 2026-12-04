package com.isc.edrak.learning;

import com.isc.edrak.governance.LifecycleState;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface LearningVersionRepository extends JpaRepository<LearningVersion, UUID> {

    @EntityGraph(attributePaths = {"learning", "evidence"})
    Optional<LearningVersion> findByLearningIdAndVersion(UUID learningId, long version);

    @EntityGraph(attributePaths = {"learning", "evidence"})
    Optional<LearningVersion> findByLearningIdAndState(UUID learningId, LifecycleState state);

    List<LearningVersion> findByLearningIdOrderByVersionAsc(UUID learningId);

    @EntityGraph(attributePaths = {"learning", "evidence"})
    List<LearningVersion> findByState(LifecycleState state);

    @Query("select coalesce(max(v.version), 0) from LearningVersion v "
            + "where v.learning.id = :learningId")
    long highestVersion(@Param("learningId") UUID learningId);

    /**
     * Confirmed learnings about one experience — what section 24's last line
     * asks for: "future requests retrieve the learned experience instead of
     * starting from zero".
     */
    @EntityGraph(attributePaths = {"learning", "evidence"})
    @Query("select v from LearningVersion v where v.learning.experienceId = :experienceId "
            + "and v.state = com.isc.edrak.governance.LifecycleState.CONFIRMED "
            + "order by v.createdAt desc")
    List<LearningVersion> findConfirmedForExperience(@Param("experienceId") UUID experienceId);

    /**
     * Learnings proposed about one experience and not yet confirmed (ADR-033):
     * what an agent concluded from running work in progress, reached through
     * the experience by a caller entitled to read proposals.
     */
    @EntityGraph(attributePaths = {"learning", "evidence"})
    @Query("select v from LearningVersion v where v.learning.experienceId = :experienceId "
            + "and v.state = com.isc.edrak.governance.LifecycleState.PROPOSED "
            + "order by v.createdAt desc")
    List<LearningVersion> findProposedForExperience(@Param("experienceId") UUID experienceId);
}
