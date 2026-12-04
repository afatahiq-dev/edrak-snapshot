package com.isc.edrak.access;

import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.AgentClass;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * EdrakQi's register of what its connected agents are (Architecture,
 * 2026-10-02: <em>EdrakQi assigns the class</em>).
 *
 * <p>Labeeb represents the enterprise in conversation; a business agent speaks
 * for one business; a human-mediated agent carries a named person's pen. Those
 * are different permissions, and which one an agent holds is now a decision
 * recorded here by a validator — not a field the agent fills in when it opens a
 * session, and not a claim its identity provider happens to mint.
 *
 * <p><strong>The class never grants a signature.</strong> Assigning
 * {@code ENTERPRISE_AGENT} makes an agent a conduit: it carries what the
 * enterprise decides, and it is refused if it tries to decide. Only
 * {@code HUMAN_MEDIATED_AGENT} may execute a governance act, and then only with
 * an execution grant issued by the person whose pen it holds (§7.5). Assigning
 * a class is therefore not a way to let an agent confirm anything — it is a way
 * to say which conversations it may hold.
 */
@Service
public class AgentRoleRegistry {

    static final String ACTION_ASSIGNED = "AGENT_ROLE_ASSIGNED";
    static final String ACTION_REVOKED = "AGENT_ROLE_REVOKED";
    static final String OBJECT_AGENT_ROLE = "AGENT_ROLE_ASSIGNMENT";

    private final AgentRoleAssignmentRepository repository;
    private final AuditService audit;
    private final Clock clock;

    public AgentRoleRegistry(AgentRoleAssignmentRepository repository, AuditService audit, Clock clock) {
        this.repository = repository;
        this.audit = audit;
        this.clock = clock;
    }

    /**
     * What EdrakQi says this agent is, or empty when it has said nothing.
     *
     * <p>Empty is not a default to fall back from. A caller that cannot find an
     * assignment must refuse the session rather than accept the agent's own
     * account of itself, which is the behaviour this register exists to end.
     */
    @Transactional(readOnly = true)
    public Optional<AgentClass> assignedClassOf(String agentId) {
        return repository.findByAgentIdAndRevokedAtIsNull(agentId).map(AgentRoleAssignment::getAgentClass);
    }

    @Transactional(readOnly = true)
    public List<AgentRoleAssignment> inForce() {
        return repository.findByRevokedAtIsNullOrderByAgentIdAsc();
    }

    @Transactional(readOnly = true)
    public List<AgentRoleAssignment> historyOf(String agentId) {
        return repository.findByAgentIdOrderByAssignedAtDesc(agentId);
    }

    /**
     * Assign a class to an agent, replacing whatever was in force.
     *
     * <p>A validator's act, never an agent's: an agent that could name its own
     * class could name the one class that signs. The previous assignment is
     * revoked rather than edited, so the register answers what an agent was
     * allowed to do at any past moment and who decided it.
     */
    @Transactional
    public AgentRoleAssignment assign(String agentId, AgentClass agentClass, String reason, CallerIdentity caller) {
        requireValidator(caller, agentId);
        if (agentId == null || agentId.isBlank()) {
            throw new IllegalArgumentException("An assignment needs an agent to be about.");
        }
        if (agentClass == null) {
            throw new IllegalArgumentException("An assignment needs a class; that is the whole of it.");
        }
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException(
                    "Say why this agent holds this class. An assignment of authority without a reason "
                            + "is an accident waiting to be inherited.");
        }
        var now = clock.instant();
        repository.findByAgentIdAndRevokedAtIsNull(agentId).ifPresent(standing ->
                standing.revoke(caller.subject(), "Superseded by a new assignment: " + reason, now));

        var assignment = repository.save(new AgentRoleAssignment(
                nextPublicId(), agentId, agentClass, reason, caller.subject(), now));
        audit.recordAllowed(caller, ACTION_ASSIGNED, OBJECT_AGENT_ROLE, assignment.getId(),
                assignment.getPublicId(), null,
                Map.of("agentId", agentId, "agentClass", agentClass.name(), "reason", reason));
        return assignment;
    }

    /**
     * Assign only if EdrakQi has not already classified this agent.
     *
     * <p>For callers that are establishing a relationship rather than changing
     * one — a bootstrap, a fixture, an environment being stood up. It never
     * overrides a standing assignment, so it cannot be used to quietly promote
     * an agent that a validator has already placed.
     */
    @Transactional
    public AgentRoleAssignment assignIfAbsent(String agentId, AgentClass agentClass, String reason,
                                              CallerIdentity caller) {
        var standing = repository.findByAgentIdAndRevokedAtIsNull(agentId);
        return standing.orElseGet(() -> assign(agentId, agentClass, reason, caller));
    }

    @Transactional
    public AgentRoleAssignment revoke(String publicId, String reason, CallerIdentity caller) {
        requireValidator(caller, publicId);
        var assignment = repository.findByPublicId(publicId)
                .orElseThrow(() -> new IllegalArgumentException("No agent role assignment " + publicId + "."));
        assignment.revoke(caller.subject(), reason, clock.instant());
        audit.recordAllowed(caller, ACTION_REVOKED, OBJECT_AGENT_ROLE, assignment.getId(),
                assignment.getPublicId(), null,
                Map.of("agentId", assignment.getAgentId(), "reason", reason == null ? "" : reason));
        // An agent with no assignment opens no session. Revoking is therefore a
        // way to stop an agent, and the caller should know that is what it did.
        return assignment;
    }

    private void requireValidator(CallerIdentity caller, String about) {
        if (caller == null || caller.isAgent() || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            if (caller != null) {
                audit.recordDenied(caller, ACTION_ASSIGNED, OBJECT_AGENT_ROLE, null, null, null,
                        Map.of("about", about == null ? "" : about,
                                "actorType", caller.actorType().name()));
            }
            throw new NotAuthorizedException(
                    "Only a human validator may say what an agent is. An agent that could name its own "
                            + "class could name the one class that signs.");
        }
    }

    private String nextPublicId() {
        return "ARL-%08d".formatted(repository.count() + 1);
    }
}
