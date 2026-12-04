package com.isc.edrak.decision;

import com.isc.edrak.governance.LifecycleState;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DecisionRecordRepository extends JpaRepository<DecisionRecord, UUID> {

    Optional<DecisionRecord> findByPublicId(String publicId);

    List<DecisionRecord> findByState(LifecycleState state);

    /**
     * Confirmed decisions taken about one experience, newest first — "why is it
     * built this way", answered with the decisions themselves.
     */
    @Query("select d from DecisionRecord d where d.experienceId = :experienceId "
            + "and d.state = com.isc.edrak.governance.LifecycleState.CONFIRMED "
            + "order by d.decidedOn desc nulls last, d.createdAt desc")
    List<DecisionRecord> findConfirmedForExperience(@Param("experienceId") UUID experienceId);

    /**
     * Decisions proposed about one experience and not yet confirmed — the
     * reasoning behind work in progress (ADR-033), reached through the
     * experience and only by a caller entitled to read proposals.
     */
    @Query("select d from DecisionRecord d where d.experienceId = :experienceId "
            + "and d.state = com.isc.edrak.governance.LifecycleState.PROPOSED "
            + "order by d.decidedOn desc nulls last, d.createdAt desc")
    List<DecisionRecord> findProposedForExperience(@Param("experienceId") UUID experienceId);
}
