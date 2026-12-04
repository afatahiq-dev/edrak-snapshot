package com.isc.edrak.session;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AgentSessionTurnRepository extends JpaRepository<AgentSessionTurn, UUID> {

    List<AgentSessionTurn> findBySessionIdOrderBySequenceAsc(UUID sessionId);

    Optional<AgentSessionTurn> findBySessionIdAndTurnRef(UUID sessionId, String turnRef);

    int countBySessionId(UUID sessionId);

    /**
     * Who has spoken in each conversation, and when it was last spoken in.
     *
     * <p>One query for the whole list rather than one per conversation: the
     * console's list of conversations is unbounded since 4 October 2026 (the
     * 150-item cap it used to carry was hiding the newest activity behind an
     * arbitrary line), so a per-row query would be a page load of several
     * hundred.
     *
     * <p>A function, never a person. {@code speaker_function} is what the
     * record carries as provenance and {@code speaker_principal_ref} is a
     * restricted accountability reference that is deliberately not returned as
     * one — so "who is in this conversation" is answerable as the functions
     * that spoke and the principal the conversation belongs to, which is the
     * truthful answer rather than a convenient one.
     */
    @org.springframework.data.jpa.repository.Query("""
            select t.sessionId, t.speakerFunction, max(t.spokenAt)
            from AgentSessionTurn t
            group by t.sessionId, t.speakerFunction
            """)
    List<Object[]> whoSpokeInEach();

    /**
     * When EdrakQi last received a turn of this conversation, or null if it
     * has none. Recorded time, not the agent's claimed spokenAt: this is what
     * says a conversation is still being held, and a resume does not move it
     * (ADR-065).
     */
    @org.springframework.data.jpa.repository.Query(
            "select max(t.recordedAt) from AgentSessionTurn t where t.sessionId = :sessionId")
    java.time.Instant lastRecordedAt(@org.springframework.data.repository.query.Param("sessionId") UUID sessionId);

    /** Whether any turn of this conversation names the given id, verbatim (ADR-065). */
    @org.springframework.data.jpa.repository.Query("""
            select count(t) > 0 from AgentSessionTurn t
            where t.sessionId = :sessionId and t.text like concat('%', :needle, '%')
            """)
    boolean anyTurnNames(@org.springframework.data.repository.query.Param("sessionId") UUID sessionId,
                         @org.springframework.data.repository.query.Param("needle") String needle);
}
