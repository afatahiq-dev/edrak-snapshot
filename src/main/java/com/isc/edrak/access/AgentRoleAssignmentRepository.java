package com.isc.edrak.access;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AgentRoleAssignmentRepository extends JpaRepository<AgentRoleAssignment, UUID> {

    /** The assignment in force for an agent, if EdrakQi has made one. */
    Optional<AgentRoleAssignment> findByAgentIdAndRevokedAtIsNull(String agentId);

    Optional<AgentRoleAssignment> findByPublicId(String publicId);

    List<AgentRoleAssignment> findByRevokedAtIsNullOrderByAgentIdAsc();

    List<AgentRoleAssignment> findByAgentIdOrderByAssignedAtDesc(String agentId);
}
