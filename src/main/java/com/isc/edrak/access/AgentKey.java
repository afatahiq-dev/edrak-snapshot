package com.isc.edrak.access;

import com.isc.edrak.common.Classification;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The record of an issued agent access key (never the key itself).
 *
 * <p>Issued from the console by a human with validation authority, for one
 * agent identity, with scopes that can never include validation — an agent
 * may propose and may not confirm, and a key cannot grant what its holder's
 * kind forbids. Revocable: the token's {@code jti} is what the decoder checks,
 * so withdrawing a key takes effect on the next request rather than at
 * expiry.
 */
@Entity
@Table(name = "agent_key")
public class AgentKey {

    @Id
    private UUID id;

    @Column(name = "public_id", nullable = false, updatable = false, length = 32)
    private String publicId;

    @Column(name = "jti", nullable = false, updatable = false)
    private UUID jti;

    @Column(name = "agent_id", nullable = false, updatable = false, length = 160)
    private String agentId;

    @Column(name = "subject", nullable = false, updatable = false, length = 160)
    private String subject;

    @Column(name = "function_code", nullable = false, updatable = false, length = 64)
    private String functionCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "clearance", nullable = false, updatable = false, length = 32)
    private Classification clearance;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "scopes", nullable = false, updatable = false)
    private List<String> scopes;

    @Column(name = "purpose", nullable = false, updatable = false)
    private String purpose;

    @Column(name = "issued_by", nullable = false, updatable = false, length = 160)
    private String issuedBy;

    @Column(name = "issued_at", nullable = false, updatable = false)
    private Instant issuedAt;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    @Column(name = "revoked_by", length = 160)
    private String revokedBy;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Column(name = "revocation_reason")
    private String revocationReason;

    protected AgentKey() {
    }

    AgentKey(String publicId, UUID jti, String agentId, String subject, String functionCode,
             Classification clearance, List<String> scopes, String purpose, String issuedBy,
             Instant issuedAt, Instant expiresAt) {
        this.id = UUID.randomUUID();
        this.publicId = publicId;
        this.jti = jti;
        this.agentId = agentId;
        this.subject = subject;
        this.functionCode = functionCode;
        this.clearance = clearance;
        this.scopes = List.copyOf(scopes);
        this.purpose = purpose;
        this.issuedBy = issuedBy;
        this.issuedAt = issuedAt;
        this.expiresAt = expiresAt;
    }

    void revoke(String by, Instant at, String reason) {
        this.revokedBy = by;
        this.revokedAt = at;
        this.revocationReason = reason;
    }

    public boolean isLive(Instant now) {
        return revokedAt == null && expiresAt.isAfter(now);
    }

    public UUID getId() {
        return id;
    }

    public String getPublicId() {
        return publicId;
    }

    public UUID getJti() {
        return jti;
    }

    public String getAgentId() {
        return agentId;
    }

    public String getSubject() {
        return subject;
    }

    public String getFunctionCode() {
        return functionCode;
    }

    public Classification getClearance() {
        return clearance;
    }

    public List<String> getScopes() {
        return scopes;
    }

    public String getPurpose() {
        return purpose;
    }

    public String getIssuedBy() {
        return issuedBy;
    }

    public Instant getIssuedAt() {
        return issuedAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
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
