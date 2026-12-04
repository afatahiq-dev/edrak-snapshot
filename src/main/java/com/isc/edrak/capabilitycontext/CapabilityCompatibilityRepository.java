package com.isc.edrak.capabilitycontext;

import com.isc.edrak.governance.LifecycleState;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CapabilityCompatibilityRepository
        extends JpaRepository<CapabilityCompatibility, UUID> {

    Optional<CapabilityCompatibility> findByPublicId(String publicId);

    @Query("select c from CapabilityCompatibility c "
            + "where c.left.id = :left and c.right.id = :right and c.state = :state")
    Optional<CapabilityCompatibility> findByPairAndState(@Param("left") UUID left,
                                                         @Param("right") UUID right,
                                                         @Param("state") LifecycleState state);

    /**
     * Every confirmed declaration where both ends are in the given set.
     *
     * <p>Both ends, deliberately. A validator is asking about one assembly, and
     * a declaration with one foot outside it says nothing about whether these
     * particular steps can be composed.
     */
    @Query("select c from CapabilityCompatibility c "
            + "where c.state = com.isc.edrak.governance.LifecycleState.CONFIRMED "
            + "and c.left.id in :ids and c.right.id in :ids "
            + "order by c.publicId asc")
    List<CapabilityCompatibility> findConfirmedWithin(@Param("ids") Collection<UUID> ids);

    /** Everything confirmed about one capability, in either position. */
    @Query("select c from CapabilityCompatibility c "
            + "where c.state = com.isc.edrak.governance.LifecycleState.CONFIRMED "
            + "and (c.left.id = :id or c.right.id = :id) order by c.publicId asc")
    List<CapabilityCompatibility> findConfirmedFor(@Param("id") UUID capabilityId);

    List<CapabilityCompatibility> findByStateOrderByPublicIdAsc(LifecycleState state);
}
