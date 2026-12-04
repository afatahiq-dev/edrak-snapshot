package com.isc.edrak.outcome;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OutcomeStateAliasRepository extends JpaRepository<OutcomeStateAlias, UUID> {

    /** See {@link OutcomeStateRepository#findByWord} for why this is native. */
    @Query(value = "select * from outcome_state_alias where normalised_alias = :word",
            nativeQuery = true)
    Optional<OutcomeStateAlias> findByWord(@Param("word") String word);

    List<OutcomeStateAlias> findByOutcomeStateId(UUID outcomeStateId);
}
