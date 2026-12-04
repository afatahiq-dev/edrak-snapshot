package com.isc.edrak.outcome;

import com.isc.edrak.governance.LifecycleState;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OutcomeStateBindingRepository
        extends JpaRepository<OutcomeStateBinding, UUID> {

    List<OutcomeStateBinding> findByAssemblyId(UUID assemblyId);

    List<OutcomeStateBinding> findByStateIn(List<LifecycleState> states);

    /**
     * The binding that still stands for this word in this assembly, whether it
     * is proposed or confirmed. A rejected one stays in the table — "we looked
     * at that and said no" is the half of a register worth keeping — and is
     * deliberately not returned here.
     */
    @Query(value = "select * from outcome_state_binding "
            + "where assembly_id = :assemblyId and normalised_outcome = :word "
            + "and state in ('PROPOSED', 'CONFIRMED')", nativeQuery = true)
    Optional<OutcomeStateBinding> findLive(@Param("assemblyId") UUID assemblyId,
                                           @Param("word") String word);
}
