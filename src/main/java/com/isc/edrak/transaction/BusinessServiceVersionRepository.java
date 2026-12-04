package com.isc.edrak.transaction;

import com.isc.edrak.governance.LifecycleState;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Service wordings; as {@link TransactionPatternVersionRepository}, clearance is the register's. */
public interface BusinessServiceVersionRepository extends JpaRepository<BusinessServiceVersion, UUID> {

    Optional<BusinessServiceVersion> findByServiceIdAndVersion(UUID serviceId, long version);

    Optional<BusinessServiceVersion> findByServiceIdAndState(UUID serviceId, LifecycleState state);

    List<BusinessServiceVersion> findByServiceIdOrderByVersionDesc(UUID serviceId);

    @Query("select v from BusinessServiceVersion v join fetch v.service s where v.state in :states "
            + "and s.archivedAt is null order by s.domainCode asc, s.publicId asc, v.version desc")
    List<BusinessServiceVersion> findLiveInStates(@Param("states") Collection<LifecycleState> states);
}
