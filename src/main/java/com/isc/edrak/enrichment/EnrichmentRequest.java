package com.isc.edrak.enrichment;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * One question put to an external advisor, and how it went (V071, V072).
 *
 * <p>Written when it is asked. What was asked — the kind, the subject, who
 * asked and as whom the proposals are made, when — never changes; only its
 * progress and outcome do, forward only ({@link EnrichmentStatus}), and a
 * finished request never changes again. V072's trigger holds the database to
 * that, whoever holds the connection.
 */
@Entity
@Table(name = "enrichment_request")
public class EnrichmentRequest {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "public_id", nullable = false, length = 32, updatable = false)
    private String publicId;

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, length = 32, updatable = false)
    private EnrichmentKind kind;

    @Enumerated(EnumType.STRING)
    @Column(name = "trigger", nullable = false, length = 16, updatable = false)
    private EnrichmentTrigger trigger;

    @Column(name = "experience_id", updatable = false)
    private UUID experienceId;

    @Column(name = "experience_version", updatable = false)
    private Integer experienceVersion;

    @Column(name = "area_code", length = 64, updatable = false)
    private String areaCode;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "input", updatable = false)
    private Map<String, Object> input;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "requester", updatable = false)
    private Map<String, Object> requester;

    @Column(name = "retry_of", updatable = false)
    private UUID retryOf;

    @Column(name = "endpoint_id", updatable = false)
    private UUID endpointId;

    @Column(name = "endpoint_name", nullable = false, updatable = false)
    private String endpointName;

    @Column(name = "tool", nullable = false, updatable = false)
    private String tool;

    @Column(name = "external_thread_id")
    private String externalThreadId;

    @Column(name = "requested_by", nullable = false, updatable = false)
    private String requestedBy;

    @Column(name = "requested_at", nullable = false, updatable = false)
    private Instant requestedAt;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 16)
    private EnrichmentStatus status;

    @Column(name = "failure")
    private String failure;

    @Column(name = "answer_text")
    private String answerText;

    @Column(name = "proposed_experiences", nullable = false)
    private int proposedExperiences;

    @Column(name = "proposed_pains", nullable = false)
    private int proposedPains;

    @Column(name = "proposed_knowledge", nullable = false)
    private int proposedKnowledge;

    @Column(name = "skipped", nullable = false)
    private int skipped;

    @Version
    @Column(name = "record_version", nullable = false)
    private long recordVersion;

    protected EnrichmentRequest() {
    }

    EnrichmentRequest(String publicId, EnrichmentKind kind, EnrichmentTrigger trigger, UUID experienceId,
                      Integer experienceVersion, String areaCode, Map<String, Object> input,
                      Map<String, Object> requester, UUID retryOf, String endpointName, String tool,
                      String requestedBy, Instant requestedAt, EnrichmentStatus status, String failure) {
        this.id = UUID.randomUUID();
        this.publicId = publicId;
        this.kind = kind;
        this.trigger = trigger;
        this.experienceId = experienceId;
        this.experienceVersion = experienceVersion;
        this.areaCode = areaCode;
        this.input = input;
        this.requester = requester;
        this.retryOf = retryOf;
        this.endpointName = endpointName;
        this.tool = tool;
        this.requestedBy = requestedBy;
        this.requestedAt = requestedAt;
        this.status = status;
        this.failure = failure;
        if (status.isFinished()) {
            this.finishedAt = requestedAt;
        }
    }

    /** PENDING → RUNNING. */
    void start(Instant at) {
        require(EnrichmentStatus.PENDING);
        this.status = EnrichmentStatus.RUNNING;
        this.startedAt = at;
    }

    /** RUNNING → ANSWERED, with what was kept and what was proposed. */
    void answered(String threadId, String text, int experiences, int pains, int knowledge, int skipped, Instant at) {
        require(EnrichmentStatus.RUNNING);
        this.status = EnrichmentStatus.ANSWERED;
        this.externalThreadId = threadId;
        this.answerText = text;
        this.proposedExperiences = experiences;
        this.proposedPains = pains;
        this.proposedKnowledge = knowledge;
        this.skipped = skipped;
        this.finishedAt = at;
    }

    /** PENDING or RUNNING → FAILED, with the cause and whatever came back. */
    void failed(String why, String threadId, String text, Instant at) {
        if (status.isFinished()) {
            throw new IllegalStateException(publicId + " is already " + status + ".");
        }
        this.status = EnrichmentStatus.FAILED;
        this.failure = why;
        this.externalThreadId = threadId;
        this.answerText = text;
        this.finishedAt = at;
    }

    private void require(EnrichmentStatus expected) {
        if (status != expected) {
            throw new IllegalStateException(publicId + " is " + status + ", not " + expected + ".");
        }
    }

    public UUID getId() {
        return id;
    }

    public String getPublicId() {
        return publicId;
    }

    public EnrichmentKind getKind() {
        return kind;
    }

    public EnrichmentTrigger getTrigger() {
        return trigger;
    }

    public UUID getExperienceId() {
        return experienceId;
    }

    public Integer getExperienceVersion() {
        return experienceVersion;
    }

    public String getAreaCode() {
        return areaCode;
    }

    public Map<String, Object> getInput() {
        return input;
    }

    public Map<String, Object> getRequester() {
        return requester;
    }

    public UUID getRetryOf() {
        return retryOf;
    }

    public UUID getEndpointId() {
        return endpointId;
    }

    public String getEndpointName() {
        return endpointName;
    }

    public String getTool() {
        return tool;
    }

    public String getExternalThreadId() {
        return externalThreadId;
    }

    public String getRequestedBy() {
        return requestedBy;
    }

    public Instant getRequestedAt() {
        return requestedAt;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public Instant getFinishedAt() {
        return finishedAt;
    }

    public EnrichmentStatus getStatus() {
        return status;
    }

    public String getFailure() {
        return failure;
    }

    public String getAnswerText() {
        return answerText;
    }

    public int getProposedExperiences() {
        return proposedExperiences;
    }

    public int getProposedPains() {
        return proposedPains;
    }

    public int getProposedKnowledge() {
        return proposedKnowledge;
    }

    public int getSkipped() {
        return skipped;
    }
}
