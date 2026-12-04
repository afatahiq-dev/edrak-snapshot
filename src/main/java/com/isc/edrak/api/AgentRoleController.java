package com.isc.edrak.api;

import com.isc.edrak.access.AgentRoleAssignment;
import com.isc.edrak.access.AgentRoleRegistry;
import com.isc.edrak.security.CallerIdentityResolver;
import com.isc.edrak.session.AgentClass;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;

/**
 * Saying what EdrakQi's connected agents are (Architecture, 2026-10-02).
 *
 * <p>A validator assigns the class; the agent never does. The class decides
 * which conversations an agent may hold — it never grants a signature, because
 * only a HUMAN_MEDIATED_AGENT holding a named person's execution grant may
 * execute a governance act at all (§7.5). Assigning ENTERPRISE_AGENT makes an
 * agent the enterprise's conduit, not its signatory.
 */
@RestController
@RequestMapping("/api/v1/admin/agent-roles")
public class AgentRoleController {

    private final AgentRoleRegistry registry;
    private final CallerIdentityResolver callerResolver;

    public AgentRoleController(AgentRoleRegistry registry, CallerIdentityResolver callerResolver) {
        this.registry = registry;
        this.callerResolver = callerResolver;
    }

    /** @param reason why this agent holds this class, for whoever inherits the decision */
    public record AssignRequest(
            @NotBlank String agentId,
            @NotNull AgentClass agentClass,
            @NotBlank String reason) {
    }

    public record RevokeRequest(String reason) {
    }

    public record AgentRoleResponse(
            String publicId, String agentId, String agentClass, String reason,
            String assignedBy, Instant assignedAt,
            String revokedBy, Instant revokedAt, String revocationReason,
            boolean inForce) {

        static AgentRoleResponse from(AgentRoleAssignment a) {
            return new AgentRoleResponse(a.getPublicId(), a.getAgentId(), a.getAgentClass().name(),
                    a.getReason(), a.getAssignedBy(), a.getAssignedAt(),
                    a.getRevokedBy(), a.getRevokedAt(), a.getRevocationReason(), a.isInForce());
        }
    }

    @PostMapping
    public AgentRoleResponse assign(@Valid @RequestBody AssignRequest request) {
        return AgentRoleResponse.from(registry.assign(
                request.agentId(), request.agentClass(), request.reason(), callerResolver.current()));
    }

    /** Every assignment in force, which is the answer to "what is connected to us, and as what". */
    @GetMapping
    public List<AgentRoleResponse> inForce() {
        return registry.inForce().stream().map(AgentRoleResponse::from).toList();
    }

    /** Including revoked ones: what this agent was allowed to do before, and who changed it. */
    @GetMapping("/{agentId}/history")
    public List<AgentRoleResponse> history(@PathVariable String agentId) {
        return registry.historyOf(agentId).stream().map(AgentRoleResponse::from).toList();
    }

    /**
     * Revoking leaves the agent with no class, and an agent with no class opens
     * no session. This is therefore how an agent is stopped, not merely
     * reclassified.
     */
    @PostMapping("/{publicId}/revoke")
    public AgentRoleResponse revoke(@PathVariable String publicId, @RequestBody(required = false) RevokeRequest request) {
        return AgentRoleResponse.from(registry.revoke(publicId,
                request == null ? null : request.reason(), callerResolver.current()));
    }
}
