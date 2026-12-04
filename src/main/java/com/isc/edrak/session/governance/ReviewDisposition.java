package com.isc.edrak.session.governance;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** DEFER as a disposition (ARP-001 v1.1 §7.1): the proposal stays PROPOSED; this says someone looked and chose to wait. */
@Entity
@Table(name = "review_disposition")
public class ReviewDisposition {

    public static final String DEFERRED = "DEFERRED";

    @Id
    private UUID id;

    @Column(name = "object_type", nullable = false, updatable = false, length = 32)
    private String objectType;

    @Column(name = "object_id", nullable = false, updatable = false)
    private UUID objectId;

    @Column(name = "public_id", nullable = false, updatable = false, length = 32)
    private String publicId;

    @Column(name = "version", updatable = false)
    private Long version;

    @Column(name = "status", nullable = false, updatable = false, length = 16)
    private String status;

    @Column(name = "reason", nullable = false, updatable = false)
    private String reason;

    @Column(name = "next_review_at", updatable = false)
    private Instant nextReviewAt;

    @Column(name = "decided_by", nullable = false, updatable = false, length = 160)
    private String decidedBy;

    @Column(name = "decided_by_function", nullable = false, updatable = false, length = 64)
    private String decidedByFunction;

    @Column(name = "decided_at", nullable = false, updatable = false)
    private Instant decidedAt;

    @Column(name = "executed_by", updatable = false, length = 160)
    private String executedBy;

    @Column(name = "cleared_at")
    private Instant clearedAt;

    protected ReviewDisposition() {
    }

    ReviewDisposition(String objectType, UUID objectId, String publicId, Long version, String reason, Instant nextReviewAt,
                      String decidedBy, String decidedByFunction, String executedBy, Instant now) {
        this.id = UUID.randomUUID();
        this.objectType = objectType;
        this.objectId = objectId;
        this.publicId = publicId;
        this.version = version;
        this.status = DEFERRED;
        this.reason = reason;
        this.nextReviewAt = nextReviewAt;
        this.decidedBy = decidedBy;
        this.decidedByFunction = decidedByFunction;
        this.executedBy = executedBy;
        this.decidedAt = now;
    }

    void clear(Instant now) {
        if (clearedAt == null) {
            clearedAt = now;
        }
    }

    public UUID getId() { return id; }
    public String getObjectType() { return objectType; }
    public UUID getObjectId() { return objectId; }
    public String getPublicId() { return publicId; }
    public Long getVersion() { return version; }
    public String getStatus() { return status; }
    public String getReason() { return reason; }
    public Instant getNextReviewAt() { return nextReviewAt; }
    public String getDecidedBy() { return decidedBy; }
    public String getDecidedByFunction() { return decidedByFunction; }
    public Instant getDecidedAt() { return decidedAt; }
    public String getExecutedBy() { return executedBy; }
    public Instant getClearedAt() { return clearedAt; }
}
