package com.isc.edrak.outbox;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ProjectionStateRepository extends JpaRepository<ProjectionState, UUID> {

    Optional<ProjectionState> findByProjectionTargetAndCanonicalObjectId(
            ProjectionTarget target, UUID canonicalObjectId);

    List<ProjectionState> findByProjectionTargetAndStatus(
            ProjectionTarget target, ProjectionStatus status);

    long countByProjectionTargetAndStatus(ProjectionTarget target, ProjectionStatus status);

    /**
     * When this projection last succeeded at anything.
     *
     * <p>Readiness needs it: an index reported consistent because it is empty
     * and canonical memory is empty looks identical to one that is working, and
     * the difference is whether anything has ever been projected into it.
     */
    @Query("select max(state.projectedAt) from ProjectionState state "
            + "where state.projectionTarget = :target and state.status = :status")
    java.util.Optional<java.time.Instant> lastProjectedAt(
            @Param("target") ProjectionTarget target, @Param("status") ProjectionStatus status);

    void deleteByProjectionTarget(ProjectionTarget target);
}
