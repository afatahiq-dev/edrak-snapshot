package com.isc.edrak.session;

import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AgentSessionRepository extends JpaRepository<AgentSession, UUID> {

    Optional<AgentSession> findByPublicId(String publicId);

    List<AgentSession> findByStateInOrderByLastActivityAtDesc(List<SessionState> states);

    List<AgentSession> findBySubjectOrderByOpenedAtDesc(String subject);

    List<AgentSession> findAllByOrderByOpenedAtDesc();

    List<AgentSession> findByStateAndSuspendedAtBefore(SessionState state, Instant before);

    long countByStateIn(List<SessionState> states);
}
