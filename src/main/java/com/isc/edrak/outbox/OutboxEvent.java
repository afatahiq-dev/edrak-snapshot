package com.isc.edrak.outbox;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.Generated;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * One event appended by a canonical write, in the same transaction as the write
 * itself (specification section 18).
 *
 * <p>The row is append-only apart from the publication bookkeeping. What
 * happened is a fact; whether a projector has caught up with it is not.
 */
@Entity
@Table(name = "outbox_event")
public class OutboxEvent {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    /**
     * Database-assigned ordering, read back after insert.
     *
     * <p>The sequence is the database's to hand out: two application instances
     * must not be able to disagree about the order events were appended in, and
     * a clock cannot give that guarantee.
     */
    @Generated(event = org.hibernate.generator.EventType.INSERT)
    @Column(name = "sequence_no", insertable = false, updatable = false)
    private Long sequenceNo;

    @Enumerated(EnumType.STRING)
    @Column(name = "event_type", nullable = false, length = 64, updatable = false)
    private EventType eventType;

    @Column(name = "aggregate_type", nullable = false, length = 64, updatable = false)
    private String aggregateType;

    @Column(name = "aggregate_id", nullable = false, updatable = false)
    private UUID aggregateId;

    @Column(name = "aggregate_public_id", length = 32, updatable = false)
    private String aggregatePublicId;

    @Column(name = "aggregate_version", updatable = false)
    private Long aggregateVersion;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "payload", updatable = false)
    private Map<String, Object> payload;

    @Column(name = "correlation_id", length = 64, updatable = false)
    private String correlationId;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    @Column(name = "published_at")
    private Instant publishedAt;

    @Column(name = "attempts", nullable = false)
    private int attempts;

    @Column(name = "last_error")
    private String lastError;

    /** Not tried again by the scheduled drain before this; null means now. */
    @Column(name = "next_attempt_at")
    private Instant nextAttemptAt;

    /** Set aside after too many failures; see {@link OutboxRetryProperties}. */
    @Column(name = "parked_at")
    private Instant parkedAt;

    protected OutboxEvent() {
    }

    public OutboxEvent(EventType eventType, String aggregateType, UUID aggregateId,
                       String aggregatePublicId, Long aggregateVersion,
                       Map<String, Object> payload, String correlationId, Instant occurredAt) {
        this.id = UUID.randomUUID();
        this.eventType = eventType;
        this.aggregateType = aggregateType;
        this.aggregateId = aggregateId;
        this.aggregatePublicId = aggregatePublicId;
        this.aggregateVersion = aggregateVersion;
        this.payload = payload;
        this.correlationId = correlationId;
        this.occurredAt = occurredAt;
    }

    public void markPublished(Instant at) {
        this.publishedAt = at;
        this.lastError = null;
        this.nextAttemptAt = null;
    }

    /**
     * Records a failed attempt. The event stays unpublished: a projection that
     * cannot be applied is a reason to fall behind, never a reason to forget.
     * It waits longer after each failure, and after the last one allowed it is
     * parked, so that it stops occupying the drain without being lost.
     *
     * @return whether this failure parked the event
     */
    public boolean markFailed(String error, Instant at, OutboxRetryProperties retry) {
        this.attempts++;
        this.lastError = error;
        if (attempts >= retry.maxAttempts()) {
            this.parkedAt = at;
            this.nextAttemptAt = null;
            return true;
        }
        this.nextAttemptAt = at.plus(retry.backoffAfter(attempts));
        return false;
    }

    public UUID getId() {
        return id;
    }

    public Long getSequenceNo() {
        return sequenceNo;
    }

    public EventType getEventType() {
        return eventType;
    }

    public String getAggregateType() {
        return aggregateType;
    }

    public UUID getAggregateId() {
        return aggregateId;
    }

    public String getAggregatePublicId() {
        return aggregatePublicId;
    }

    public Long getAggregateVersion() {
        return aggregateVersion;
    }

    public Map<String, Object> getPayload() {
        return payload;
    }

    public String getCorrelationId() {
        return correlationId;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }

    public Instant getPublishedAt() {
        return publishedAt;
    }

    public int getAttempts() {
        return attempts;
    }

    public String getLastError() {
        return lastError;
    }

    public Instant getNextAttemptAt() {
        return nextAttemptAt;
    }

    public Instant getParkedAt() {
        return parkedAt;
    }
}
