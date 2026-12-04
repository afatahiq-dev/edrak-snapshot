package com.isc.edrak.pain;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PainRelationshipRepository extends JpaRepository<PainRelationship, UUID> {

    Optional<PainRelationship> findByPublicId(String publicId);

    /**
     * The edge, locked for the deciding transaction ({@code SELECT ... FOR
     * UPDATE}): two confirmers of different areas must not each count the
     * other's area as still awaiting.
     */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from PainRelationship r where r.publicId = :publicId")
    Optional<PainRelationship> findAndLockByPublicId(@Param("publicId") String publicId);

    @Query("select r from PainRelationship r join fetch r.pain p join fetch r.experience e "
            + "where p.id = :painId order by r.proposedAt asc")
    List<PainRelationship> findByPain(@Param("painId") UUID painId);

    @Query("select r from PainRelationship r join fetch r.pain p join fetch r.experience e "
            + "where e.id = :experienceId order by r.proposedAt asc")
    List<PainRelationship> findByExperience(@Param("experienceId") UUID experienceId);

    /** The live edge {@code ux_pain_relationship_live} allows at most one of. */
    @Query("select r from PainRelationship r where r.relationType = :type and r.pain.id = :painId "
            + "and r.experience.id = :experienceId and r.state in :states")
    Optional<PainRelationship> findInStates(@Param("type") PainRelationType type,
                                            @Param("painId") UUID painId,
                                            @Param("experienceId") UUID experienceId,
                                            @Param("states") Collection<PainRelationshipState> states);

    @Query("select r from PainRelationship r join fetch r.pain p join fetch r.experience e "
            + "where r.state = com.isc.edrak.pain.PainRelationshipState.PROPOSED order by r.proposedAt asc")
    List<PainRelationship> findAllProposed();
}
