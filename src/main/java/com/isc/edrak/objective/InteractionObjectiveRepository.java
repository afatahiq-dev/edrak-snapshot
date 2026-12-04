package com.isc.edrak.objective;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface InteractionObjectiveRepository extends JpaRepository<InteractionObjective, UUID> {

    Optional<InteractionObjective> findByPublicIdAndVersion(String publicId, int version);

    List<InteractionObjective> findByPublicIdOrderByVersionAsc(String publicId);

    /**
     * Every version of one objective, locked: approving a version supersedes
     * the one in force and closes older drafts in the same act, and two people
     * approving two versions at once must not both win.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from InteractionObjective o where o.publicId = :publicId order by o.version asc")
    List<InteractionObjective> lockAllVersions(@Param("publicId") String publicId);

    @Query("select coalesce(max(o.version), 0) from InteractionObjective o where o.publicId = :publicId")
    int highestVersion(@Param("publicId") String publicId);

    List<InteractionObjective> findAllByOrderByDraftedAtDesc();

    List<InteractionObjective> findByStateOrderByDraftedAtAsc(ObjectiveState state);

    boolean existsByPublicId(String publicId);
}
