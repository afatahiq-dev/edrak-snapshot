package com.isc.edrak.directed;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DirectedSessionRepository extends JpaRepository<DirectedSession, UUID> {

    Optional<DirectedSession> findBySessionPublicId(String sessionPublicId);

    boolean existsBySessionPublicId(String sessionPublicId);

    /** One line at a time per session: the turn, the guard, the map and the directive are one ordered act. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from DirectedSession d where d.sessionPublicId = :publicId")
    Optional<DirectedSession> lock(@Param("publicId") String publicId);

    /** The sessions that have built an objective's map, newest first (§10.3: one shared map per objective). */
    List<DirectedSession> findByObjectiveRefOrderByOpenedAtDesc(String objectiveRef);

    List<DirectedSession> findByAgentIdOrderByOpenedAtDesc(String agentId);

    List<DirectedSession> findAllByOrderByOpenedAtDesc();

    long countByState(DirectedState state);

    /** Sessions in these states, newest first: the live list, the suggestion pool and the demand ledger read by state (ADR-058). */
    List<DirectedSession> findByStateInOrderByOpenedAtDesc(java.util.Collection<DirectedState> states);
}
