package com.isc.edrak.transaction;

import com.isc.edrak.governance.LifecycleState;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Transaction pattern wordings. Listing queries join the identity in, so a
 * caller renders the public id outside the transaction. None filters by
 * clearance; the register does.
 */
public interface TransactionPatternVersionRepository extends JpaRepository<TransactionPatternVersion, UUID> {

    Optional<TransactionPatternVersion> findByPatternIdAndVersion(UUID patternId, long version);

    Optional<TransactionPatternVersion> findByPatternIdAndState(UUID patternId, LifecycleState state);

    List<TransactionPatternVersion> findByPatternIdOrderByVersionDesc(UUID patternId);

    /** Every wording in these states of a live pattern, identity joined in, newest first per pattern. */
    @Query("select v from TransactionPatternVersion v join fetch v.pattern p where v.state in :states "
            + "and p.archivedAt is null order by p.domainCode asc, p.publicId asc, v.version desc")
    List<TransactionPatternVersion> findLiveInStates(@Param("states") Collection<LifecycleState> states);
}
