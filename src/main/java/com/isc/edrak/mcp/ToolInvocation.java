package com.isc.edrak.mcp;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * A recorded write-tool call, so a retry returns the original result
 * (specification section 16.2).
 *
 * <p>The request identifier is scoped to the caller. Two agents that happen to
 * choose the same identifier are not retrying each other's call, and one must
 * never receive the other's result.
 */
@Entity
@Table(name = "tool_invocation")
public class ToolInvocation {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "request_id", nullable = false, length = 128, updatable = false)
    private String requestId;

    @Column(name = "tool_name", nullable = false, length = 96, updatable = false)
    private String toolName;

    @Column(name = "caller_subject", nullable = false, length = 160, updatable = false)
    private String callerSubject;

    @Column(name = "agent_id", length = 160, updatable = false)
    private String agentId;

    @Column(name = "result_public_id", length = 32, updatable = false)
    private String resultPublicId;

    @Column(name = "result_version", updatable = false)
    private Long resultVersion;

    @Column(name = "correlation_id", length = 64, updatable = false)
    private String correlationId;

    @Column(name = "invoked_at", nullable = false, updatable = false)
    private Instant invokedAt;

    /**
     * The conversation the call was made in, or null (V083, ADR-065). A
     * replay is the same call again, and a call made in another conversation
     * is not the same call whatever requestId it carries.
     */
    @Column(name = "session_public_id", length = 32, updatable = false)
    private String sessionPublicId;

    /**
     * SHA-256 of what the call carried (V083, ADR-065). Null on rows written
     * before V083, which can therefore no longer be replayed: sameness cannot
     * be shown.
     */
    @Column(name = "payload_hash", length = 64, updatable = false)
    private String payloadHash;

    protected ToolInvocation() {
    }

    public ToolInvocation(String requestId, String toolName, String callerSubject, String agentId,
                          String resultPublicId, Long resultVersion, String correlationId,
                          Instant invokedAt) {
        this.id = UUID.randomUUID();
        this.requestId = requestId;
        this.toolName = toolName;
        this.callerSubject = callerSubject;
        this.agentId = agentId;
        this.resultPublicId = resultPublicId;
        this.resultVersion = resultVersion;
        this.correlationId = correlationId;
        this.invokedAt = invokedAt;
    }

    /** The same, recording the conversation and what the call carried (ADR-065). */
    public ToolInvocation(String requestId, String toolName, String callerSubject, String agentId,
                          String resultPublicId, Long resultVersion, String correlationId,
                          Instant invokedAt, String sessionPublicId, String payloadHash) {
        this(requestId, toolName, callerSubject, agentId, resultPublicId, resultVersion, correlationId, invokedAt);
        this.sessionPublicId = sessionPublicId;
        this.payloadHash = payloadHash;
    }

    public String getSessionPublicId() {
        return sessionPublicId;
    }

    public String getPayloadHash() {
        return payloadHash;
    }

    public String getRequestId() {
        return requestId;
    }

    public String getToolName() {
        return toolName;
    }

    public String getCallerSubject() {
        return callerSubject;
    }

    public String getAgentId() {
        return agentId;
    }

    public String getResultPublicId() {
        return resultPublicId;
    }

    public Long getResultVersion() {
        return resultVersion;
    }

    public String getCorrelationId() {
        return correlationId;
    }

    public Instant getInvokedAt() {
        return invokedAt;
    }
}
