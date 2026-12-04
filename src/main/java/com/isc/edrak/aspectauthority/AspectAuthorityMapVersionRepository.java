package com.isc.edrak.aspectauthority;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AspectAuthorityMapVersionRepository extends JpaRepository<AspectAuthorityMapVersion, UUID> {

    /** The one confirmed version in the system (V086 allows no second), or empty. */
    Optional<AspectAuthorityMapVersion> findFirstByState(AspectAuthorityMapState state);

    List<AspectAuthorityMapVersion> findByStateOrderByProposedAtAsc(AspectAuthorityMapState state);

    Optional<AspectAuthorityMapVersion> findByMapIdAndVersion(UUID mapId, long version);

    @Query("select coalesce(max(v.version), 0) from AspectAuthorityMapVersion v where v.map.id = :mapId")
    long highestVersion(@Param("mapId") UUID mapId);
}
