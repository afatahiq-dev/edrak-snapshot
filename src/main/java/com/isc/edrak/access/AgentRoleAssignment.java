package com.isc.edrak.access;

import com.isc.edrak.session.AgentClass;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * What EdrakQi says an agent is (Architecture, 2026-10-02).
 *
 * <p>The class decides what an agent may do, and one class —
 * {@link AgentClass#HUMAN_MEDIATED_AGENT} — is the only one that may execute a
 * governance decision (§7.5). So this record is the guard standing between a
 * conduit and a signature, and it belongs to EdrakQi rather than to the agent.
 *
 * <p>Before this existed the class came from the agent's own identity envelope,
 * checked against its credential only where the credential bothered to say. An
 * agent whose issuer was silent declared itself. That is the same shape §14
 * refuses for confirmation, one step earlier: an identity nobody at EdrakQi
 * established, carrying consequences EdrakQi enforces.
 *
 * <p>Assignments are never edited. A class changes by revoking the standing
 * assignment and making another, so the question "what was this agent allowed
 * to do in March, and who decided" has an answer.
 */
@Entity
@Table(name = "agent_role_assignment")
public class AgentRoleAssignment {

    @Id
    private UUID id;

    @Column(name = "public_id", nullable = false, updatable = false)
    private String publicId;

    @Column(name = "agent_id", nullable = false, updatable = false)
    private String agentId;

    @Enumerated(EnumType.STRING)
    @Column(name = "agent_class", nullable = false, updatable = false)
    private AgentClass agentClass;

    @Column(nullable = false, updatable = false)
    private String reason;

    @Column(name = "assigned_by", nullable = false, updatable = false)
    private String assignedBy;

    @Column(name = "assigned_at", nullable = false, updatable = false)
    private Instant assignedAt;

    @Column(name = "revoked_by")
    private String revokedBy;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Column(name = "revocation_reason")
    private String revocationReason;

    protected AgentRoleAssignment() {
        // JPA
    }

    public AgentRoleAssignment(String publicId, String agentId, AgentClass agentClass, String reason,
                               String assignedBy, Instant assignedAt) {
        this.id = UUID.randomUUID();
        this.publicId = publicId;
        this.agentId = agentId;
        this.agentClass = agentClass;
        this.reason = reason;
        this.assignedBy = assignedBy;
        this.assignedAt = assignedAt;
    }

    public void revoke(String by, String reason, Instant at) {
        this.revokedBy = by;
        this.revocationReason = reason;
        this.revokedAt = at;
    }

    public boolean isInForce() {
        return revokedAt == null;
    }

    public UUID getId() {
        return id;
    }

    public String getPublicId() {
        return publicId;
    }

    public String getAgentId() {
        return agentId;
    }

    public AgentClass getAgentClass() {
        return agentClass;
    }

    public String getReason() {
        return reason;
    }

    public String getAssignedBy() {
        return assignedBy;
    }

    public Instant getAssignedAt() {
        return assignedAt;
    }

    public String getRevokedBy() {
        return revokedBy;
    }

    public Instant getRevokedAt() {
        return revokedAt;
    }

    public String getRevocationReason() {
        return revocationReason;
    }
}
