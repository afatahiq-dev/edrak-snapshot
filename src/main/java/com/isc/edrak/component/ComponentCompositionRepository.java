package com.isc.edrak.component;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ComponentCompositionRepository extends JpaRepository<ComponentComposition, UUID> {

    @Query("select x from ComponentComposition x join fetch x.experience where x.component.id = :componentId "
            + "order by x.proposedAt asc")
    List<ComponentComposition> findByComponent(@Param("componentId") UUID componentId);

    @Query("select x from ComponentComposition x where x.component.id = :componentId "
            + "and x.experience.id = :experienceId and x.state in :states")
    Optional<ComponentComposition> findInStates(@Param("componentId") UUID componentId,
                                                @Param("experienceId") UUID experienceId,
                                                @Param("states") Collection<ComponentCompositionState> states);

    /** The components whose confirmed COMPOSES edges reach this experience: redrawn when it is projected. */
    @Query("select distinct x.component.id from ComponentComposition x where x.experience.id = :experienceId "
            + "and x.state = com.isc.edrak.component.ComponentCompositionState.CONFIRMED")
    List<UUID> confirmedComponentsOf(@Param("experienceId") UUID experienceId);
}
