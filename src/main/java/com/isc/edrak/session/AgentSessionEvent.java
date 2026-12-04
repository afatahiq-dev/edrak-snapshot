package com.isc.edrak.session;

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
import java.util.Map;
import java.util.UUID;

/**
 * One thing EdrakQi said into a session — the {@code edrak_event} envelope
 * of ARP-001 §12, durable before it is sent (§13). WP1 writes the log and
 * replays it on resume; WP2 delivers it live.
 */
@Entity
@Table(name = "agent_session_event")
public class AgentSessionEvent {

    @Id
    private UUID id;

    @Column(name = "session_id", nullable = false, updatable = false)
    private UUID sessionId;

    @Column(name = "sequence", nullable = false, updatable = false)
    private long sequence;

    @Enumerated(EnumType.STRING)
    @Column(name = "event_type", nullable = false, updatable = false, length = 32)
    private SessionEventType eventType;

    @Column(name = "correlation_id", updatable = false, length = 160)
    private String correlationId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "payload", nullable = false, updatable = false)
    private Map<String, Object> payload;

    // 160 since V141: a vision ask's standing, "VISION <code> v<n>", names a principle code of up to 64 characters.
    @Column(name = "governance_state", updatable = false, length = 160)
    private String governanceState;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "provenance_refs", nullable = false, updatable = false)
    private List<String> provenanceRefs;

    @Column(name = "requires_ack", nullable = false, updatable = false)
    private boolean requiresAck;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "acknowledged_at")
    private Instant acknowledgedAt;

    /** ACK, RESUME, DELIVERED or POLICY (V084, ADR-066); null while unacknowledged. */
    @Column(name = "acknowledged_by", length = 16)
    private String acknowledgedBy;

    /** How many resumes have carried this event's body (V084, ADR-066: the loop breaker). */
    @Column(name = "replay_count", nullable = false)
    private int replayCount;

    protected AgentSessionEvent() {
    }

    AgentSessionEvent(UUID sessionId, long sequence, SessionEventType eventType, String correlationId,
                      Map<String, Object> payload, String governanceState, List<String> provenanceRefs,
                      boolean requiresAck, Instant now) {
        this.id = UUID.randomUUID();
        this.sessionId = sessionId;
        this.sequence = sequence;
        this.eventType = eventType;
        this.correlationId = correlationId;
        this.payload = payload == null ? Map.of() : Map.copyOf(payload);
        this.governanceState = governanceState;
        this.provenanceRefs = provenanceRefs == null ? List.of() : List.copyOf(provenanceRefs);
        this.requiresAck = requiresAck;
        this.createdAt = now;
    }

    /** How an event came to stand acknowledged (ADR-066). */
    public static final String BY_ACK = "ACK";
    public static final String BY_RESUME = "RESUME";
    public static final String BY_DELIVERED = "DELIVERED";
    public static final String BY_POLICY = "POLICY";
    /** A build request a person withdrew: what it asked of the builder no longer stands (V138). */
    public static final String BY_WITHDRAWN = "WITHDRAWN";

    void acknowledged(Instant now) {
        acknowledged(now, BY_ACK);
    }

    /** First acknowledgement wins: neither the instant nor the way is ever rewritten. */
    void acknowledged(Instant now, String by) {
        if (acknowledgedAt == null) {
            acknowledgedAt = now;
            acknowledgedBy = by;
        }
    }

    void replayed() {
        replayCount++;
    }

    public UUID getId() { return id; }
    public UUID getSessionId() { return sessionId; }
    public long getSequence() { return sequence; }
    public SessionEventType getEventType() { return eventType; }
    public String getCorrelationId() { return correlationId; }
    public Map<String, Object> getPayload() { return payload; }
    public String getGovernanceState() { return governanceState; }
    public List<String> getProvenanceRefs() { return provenanceRefs; }
    public boolean isRequiresAck() { return requiresAck; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getAcknowledgedAt() { return acknowledgedAt; }
    public String getAcknowledgedBy() { return acknowledgedBy; }
    public int getReplayCount() { return replayCount; }
}
