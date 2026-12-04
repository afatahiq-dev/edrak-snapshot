package com.isc.edrak.session;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface AgentSessionEventRepository extends JpaRepository<AgentSessionEvent, UUID> {

    List<AgentSessionEvent> findBySessionIdAndSequenceGreaterThanOrderBySequenceAsc(UUID sessionId, long after);

    List<AgentSessionEvent> findBySessionIdOrderBySequenceAsc(UUID sessionId);

    /** What an acknowledgement up to {@code upTo} still has to mark (ADR-066). */
    List<AgentSessionEvent> findBySessionIdAndSequenceLessThanEqualAndAcknowledgedAtIsNullOrderBySequenceAsc(UUID sessionId, long upTo);

    /** Interventions still asking for an acknowledgement after a sequence (a BLOCKING one keeps the session pending). */
    List<AgentSessionEvent> findBySessionIdAndSequenceGreaterThanAndRequiresAckTrueAndAcknowledgedAtIsNullOrderBySequenceAsc(UUID sessionId, long after);

    /**
     * Interventions that ask for an acknowledgement, have none, and lie behind
     * the replay floor: no longer replayed in full, named instead (ADR-066).
     */
    List<AgentSessionEvent> findBySessionIdAndSequenceLessThanEqualAndRequiresAckTrueAndAcknowledgedAtIsNullOrderBySequenceAsc(UUID sessionId, long upTo);
}
