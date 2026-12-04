package com.isc.edrak.outcome;

import com.isc.edrak.governance.LifecycleState;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OutcomeDefinitionVersionRepository
        extends JpaRepository<OutcomeDefinitionVersion, UUID> {

    Optional<OutcomeDefinitionVersion> findByOutcomeIdAndVersion(UUID outcomeId, long version);

    Optional<OutcomeDefinitionVersion> findByOutcomeIdAndState(UUID outcomeId, LifecycleState state);

    List<OutcomeDefinitionVersion> findByState(LifecycleState state);

    @Query("select coalesce(max(v.version), 0) from OutcomeDefinitionVersion v "
            + "where v.outcome.id = :outcomeId")
    long highestVersion(@Param("outcomeId") UUID outcomeId);

    @Query("select v from OutcomeDefinitionVersion v join fetch v.outcome o "
            + "where v.state = com.isc.edrak.governance.LifecycleState.CONFIRMED "
            + "and o.code in :codes order by o.code asc")
    List<OutcomeDefinitionVersion> findConfirmedByCodes(@Param("codes") List<String> codes);

    @Query("select v from OutcomeDefinitionVersion v join fetch v.outcome o "
            + "where v.state = com.isc.edrak.governance.LifecycleState.CONFIRMED "
            + "order by o.code asc")
    List<OutcomeDefinitionVersion> findAllConfirmed();

    List<OutcomeDefinitionVersion> findByOutcomeIdOrderByVersionDesc(UUID outcomeId);
}
