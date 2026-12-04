package com.isc.edrak.pain;

import com.isc.edrak.governance.LifecycleState;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Pain wordings. The listing queries join the identity in, for the reason
 * {@code PersonaVersionRepository.findAllProposed} does: a caller renders the
 * public id outside the transaction. None of them filter by clearance; the
 * register does, so a query here never decides who may read what.
 */
public interface PainVersionRepository extends JpaRepository<PainVersion, UUID> {

    Optional<PainVersion> findByPainIdAndVersion(UUID painId, long version);

    Optional<PainVersion> findByPainIdAndState(UUID painId, LifecycleState state);

    List<PainVersion> findByPainIdOrderByVersionDesc(UUID painId);

    /** The wordings an external suggestion produced, by the {@code ENR-} request named as their origin. */
    List<PainVersion> findByOriginRefOrderByProposedAtAsc(String originRef);

    @Query("select coalesce(max(v.version), 0) from PainVersion v where v.pain.id = :painId")
    long highestVersion(@Param("painId") UUID painId);

    /**
     * Confirmed pains in the given areas, by area then statement (then public id, so paging is total), so the conversation's opener reads the same list twice (lexical, by area:
     * ADR-046 amendment 1, never by similarity).
     */
    @Query("select v from PainVersion v join fetch v.pain p "
            + "where v.state = com.isc.edrak.governance.LifecycleState.CONFIRMED "
            + "and v.areaCode in :areaCodes order by v.areaCode asc, v.statement asc, p.publicId asc")
    List<PainVersion> findConfirmedInAreas(@Param("areaCodes") Collection<String> areaCodes, Pageable page);

    @Query("select v from PainVersion v join fetch v.pain p "
            + "where v.state = com.isc.edrak.governance.LifecycleState.CONFIRMED "
            + "order by v.areaCode asc, v.statement asc, p.publicId asc")
    List<PainVersion> findAllConfirmed(Pageable page);

    /** PROPOSED wordings in the given areas, by area then statement then public id (the pain list's second half). */
    @Query("select v from PainVersion v join fetch v.pain p "
            + "where v.state = com.isc.edrak.governance.LifecycleState.PROPOSED "
            + "and v.areaCode in :areaCodes order by v.areaCode asc, v.statement asc, p.publicId asc")
    List<PainVersion> findProposedInAreas(@Param("areaCodes") Collection<String> areaCodes, Pageable page);

    @Query("select v from PainVersion v join fetch v.pain p "
            + "where v.state = com.isc.edrak.governance.LifecycleState.PROPOSED "
            + "order by v.areaCode asc, v.statement asc, p.publicId asc")
    List<PainVersion> findAllProposedByArea(Pageable page);

    /** Everything waiting on a decision, identity joined in, oldest first. */
    @Query("select v from PainVersion v join fetch v.pain p "
            + "where v.state = com.isc.edrak.governance.LifecycleState.PROPOSED "
            + "order by v.proposedAt asc")
    List<PainVersion> findAllProposed();
}
