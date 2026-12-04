package com.isc.edrak.component;

import com.isc.edrak.governance.LifecycleState;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Component wordings. The listing queries join the identity in, so a caller
 * renders the public id outside the transaction. None filters by clearance;
 * the register does.
 */
public interface ComponentVersionRepository extends JpaRepository<ComponentVersion, UUID> {

    Optional<ComponentVersion> findByComponentIdAndVersion(UUID componentId, long version);

    Optional<ComponentVersion> findByComponentIdAndState(UUID componentId, LifecycleState state);

    List<ComponentVersion> findByComponentIdOrderByVersionDesc(UUID componentId);

    @Query("select coalesce(max(v.version), 0) from ComponentVersion v where v.component.id = :componentId")
    long highestVersion(@Param("componentId") UUID componentId);

    /** Every wording in one state, identity joined in, by domain then name. */
    @Query("select v from ComponentVersion v join fetch v.component c where v.state = :state "
            + "order by c.domainCode asc, v.name asc, c.publicId asc")
    List<ComponentVersion> findAllInState(@Param("state") LifecycleState state);

    List<ComponentVersion> findByState(LifecycleState state);
}
