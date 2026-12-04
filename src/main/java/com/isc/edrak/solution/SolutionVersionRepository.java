package com.isc.edrak.solution;

import com.isc.edrak.governance.LifecycleState;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Solution wordings. Listing queries join the identity in, so a caller renders
 * the public id outside the transaction. None filters by clearance; the
 * register does.
 */
public interface SolutionVersionRepository extends JpaRepository<SolutionVersion, UUID> {

    Optional<SolutionVersion> findBySolutionIdAndVersion(UUID solutionId, long version);

    Optional<SolutionVersion> findBySolutionIdAndState(UUID solutionId, LifecycleState state);

    List<SolutionVersion> findBySolutionIdOrderByVersionDesc(UUID solutionId);

    /** Every wording in these states of a live solution, identity joined in, newest first per solution. */
    @Query("select v from SolutionVersion v join fetch v.solution s where v.state in :states "
            + "and s.archivedAt is null order by s.painRef asc, s.publicId asc, v.version desc")
    List<SolutionVersion> findLiveInStates(@Param("states") Collection<LifecycleState> states);
}
