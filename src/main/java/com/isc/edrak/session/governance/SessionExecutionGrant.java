package com.isc.edrak.session.governance;

import com.isc.edrak.common.Classification;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/**
 * A human's authenticated permission for one session's agent to execute
 * governance decisions on their behalf, for a while (ARP-001 v1.1 §7.5).
 * The human's own function and clearance travel with it: the act is judged
 * as theirs, never as the agent's.
 */
@Entity
@Table(name = "session_execution_grant")
public class SessionExecutionGrant {

    @Id
    private UUID id;

    @Column(name = "public_id", nullable = false, updatable = false, length = 32)
    private String publicId;

    @Column(name = "session_id", nullable = false, updatable = false)
    private UUID sessionId;

    @Column(name = "human_subject", nullable = false, updatable = false, length = 160)
    private String humanSubject;

    @Column(name = "function_code", nullable = false, updatable = false, length = 64)
    private String function;

    @Enumerated(EnumType.STRING)
    @Column(name = "clearance", nullable = false, updatable = false, length = 32)
    private Classification clearance;

    @Column(name = "issued_at", nullable = false, updatable = false)
    private Instant issuedAt;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Column(name = "revoked_reason")
    private String revokedReason;

    @Column(name = "executions", nullable = false)
    private int executions;

    protected SessionExecutionGrant() {
    }

    SessionExecutionGrant(String publicId, UUID sessionId, String humanSubject, String function,
                          Classification clearance, Instant issuedAt, Instant expiresAt) {
        this.id = UUID.randomUUID();
        this.publicId = publicId;
        this.sessionId = sessionId;
        this.humanSubject = humanSubject;
        this.function = function;
        this.clearance = clearance;
        this.issuedAt = issuedAt;
        this.expiresAt = expiresAt;
    }

    boolean isUsable(Instant now) {
        return revokedAt == null && expiresAt.isAfter(now);
    }

    void revoke(Instant now, String reason) {
        if (revokedAt == null) {
            revokedAt = now;
            revokedReason = reason;
        }
    }

    void executed() {
        executions++;
    }

    public UUID getId() { return id; }
    public String getPublicId() { return publicId; }
    public UUID getSessionId() { return sessionId; }
    public String getHumanSubject() { return humanSubject; }
    public String getFunction() { return function; }
    public Classification getClearance() { return clearance; }
    public Instant getIssuedAt() { return issuedAt; }
    public Instant getExpiresAt() { return expiresAt; }
    public Instant getRevokedAt() { return revokedAt; }
    public String getRevokedReason() { return revokedReason; }
    public int getExecutions() { return executions; }
}
