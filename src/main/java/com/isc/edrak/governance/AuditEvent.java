package com.isc.edrak.governance;

import com.isc.edrak.security.ActorType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Section 17: ingestion, sensitive reads, writes, validation, lifecycle changes
 * and admin changes are all audited. Section 25 targets 100% coverage of
 * lifecycle, write and admin actions.
 */
@Entity
@Table(name = "audit_event")
public class AuditEvent {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    @Column(name = "actor", nullable = false, length = 160, updatable = false)
    private String actor;

    @Enumerated(EnumType.STRING)
    @Column(name = "actor_type", nullable = false, length = 32, updatable = false)
    private ActorType actorType;

    @Column(name = "agent_id", length = 160, updatable = false)
    private String agentId;

    @Column(name = "action", nullable = false, length = 64, updatable = false)
    private String action;

    @Column(name = "object_type", length = 64, updatable = false)
    private String objectType;

    @Column(name = "object_id", updatable = false)
    private UUID objectId;

    @Column(name = "object_public_id", length = 32, updatable = false)
    private String objectPublicId;

    @Column(name = "object_version", updatable = false)
    private Long objectVersion;

    @Enumerated(EnumType.STRING)
    @Column(name = "outcome", nullable = false, length = 32, updatable = false)
    private AuditOutcome outcome;

    @Column(name = "correlation_id", length = 64, updatable = false)
    private String correlationId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "detail", updatable = false)
    private Map<String, Object> detail;

    protected AuditEvent() {
    }

    AuditEvent(Instant occurredAt, String actor, ActorType actorType, String agentId, String action,
               String objectType, UUID objectId, String objectPublicId, Long objectVersion,
               AuditOutcome outcome, String correlationId, Map<String, Object> detail) {
        this.id = UUID.randomUUID();
        this.occurredAt = occurredAt;
        this.actor = actor;
        this.actorType = actorType;
        this.agentId = agentId;
        this.action = action;
        this.objectType = objectType;
        this.objectId = objectId;
        this.objectPublicId = objectPublicId;
        this.objectVersion = objectVersion;
        this.outcome = outcome;
        this.correlationId = correlationId;
        this.detail = detail;
    }

    public UUID getId() {
        return id;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }

    public String getActor() {
        return actor;
    }

    public ActorType getActorType() {
        return actorType;
    }

    public String getAgentId() {
        return agentId;
    }

    public String getAction() {
        return action;
    }

    public String getObjectType() {
        return objectType;
    }

    public UUID getObjectId() {
        return objectId;
    }

    public String getObjectPublicId() {
        return objectPublicId;
    }

    public Long getObjectVersion() {
        return objectVersion;
    }

    public AuditOutcome getOutcome() {
        return outcome;
    }

    public String getCorrelationId() {
        return correlationId;
    }

    public Map<String, Object> getDetail() {
        return detail;
    }
}
