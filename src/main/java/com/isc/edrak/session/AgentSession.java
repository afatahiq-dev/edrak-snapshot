package com.isc.edrak.session;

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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A continuous governed relationship between one agent credential and
 * EdrakQi (ARP-001 v1.1 §5, §13).
 *
 * <p>The identity columns are the envelope as verified: the credential is
 * what was checked, and both are kept so the record says what the agent
 * claimed and what EdrakQi accepted. The state is the §5.1 machine; the
 * context is the §5.3 bootstrap, a working area separate from institutional
 * memory; the sequence counters belong to the event log the session emits.
 */
@Entity
@Table(name = "agent_session")
public class AgentSession {

    @Id
    private UUID id;

    @Column(name = "public_id", nullable = false, updatable = false, length = 32)
    private String publicId;

    @Column(name = "agent_id", nullable = false, updatable = false, length = 160)
    private String agentId;

    @Enumerated(EnumType.STRING)
    @Column(name = "agent_class", nullable = false, updatable = false, length = 32)
    private AgentClass agentClass;

    @Column(name = "agent_version", updatable = false, length = 64)
    private String agentVersion;

    @Column(name = "organization", nullable = false, updatable = false, length = 64)
    private String organization;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "domain_scope", nullable = false, updatable = false)
    private List<String> domainScope;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "functional_scope", nullable = false, updatable = false)
    private List<String> functionalScope;

    @Enumerated(EnumType.STRING)
    @Column(name = "acting_for_type", nullable = false, updatable = false, length = 16)
    private PrincipalType actingForType;

    @Column(name = "acting_for_id", updatable = false, length = 160)
    private String actingForId;

    /**
     * Whose conversation this is: the principal the agent acts for, taken at
     * open from the credential's issued claims (ADR-049). Null when the agent
     * acts for nobody — an ISC-internal session, which is not another
     * business's to read either.
     */
    @Column(name = "owning_principal", updatable = false, length = 160)
    private String owningPrincipal;

    /**
     * How the owning principal came to be recorded: {@code ISSUED_CLAIMS} when
     * the identity provider said so, {@code ENVELOPE} when only the agent's
     * envelope did, {@code BACKFILL} when a migration derived it from what the
     * session already carried. Architecture ratified the backfill on condition
     * that the record shows the assignment was derived and not invented.
     */
    @Column(name = "principal_source", updatable = false, length = 32)
    private String principalSource;

    /** What the assignment rested on, so a reader can check it rather than trust it. */
    @Column(name = "principal_evidence", updatable = false, length = 200)
    private String principalEvidence;

    @Column(name = "principal_assigned_by", updatable = false, length = 32)
    private String principalAssignedBy;

    @Column(name = "principal_assigned_at", updatable = false)
    private Instant principalAssignedAt;

    @Column(name = "tenant_context", updatable = false, length = 200)
    private String tenantContext;

    @Column(name = "protocol_version", nullable = false, updatable = false, length = 16)
    private String protocolVersion;

    @Enumerated(EnumType.STRING)
    @Column(name = "channel", nullable = false, updatable = false, length = 32)
    private SessionChannel channel;

    @Column(name = "resume_supported", nullable = false, updatable = false)
    private boolean resumeSupported;

    @Column(name = "subject", nullable = false, updatable = false, length = 160)
    private String subject;

    @Column(name = "function_code", nullable = false, updatable = false, length = 64)
    private String function;

    @Enumerated(EnumType.STRING)
    @Column(name = "clearance", nullable = false, updatable = false, length = 32)
    private Classification clearance;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "scopes", nullable = false, updatable = false)
    private List<String> scopes;

    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 32)
    private SessionState state;

    @Column(name = "purpose")
    private String purpose;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "context", nullable = false)
    private Map<String, Object> context;

    @Column(name = "resume_token_hash", length = 64)
    private String resumeTokenHash;

    @Column(name = "last_ack_sequence", nullable = false)
    private long lastAckSequence;

    // Advanced only by the row-locking UPDATE in AgentSessionService.emit, never
    // by an entity flush: Hibernate writes every column back on any change to
    // the session, and a request that loaded the row before a concurrent
    // allocation would otherwise rewind the counter and make every later
    // event collide (SessionSequenceRaceIntegrationTest, found under load
    // 2026-09-15). The in-memory value is a floor for acknowledge() only.
    @Column(name = "next_sequence", nullable = false, updatable = false)
    private long nextSequence;

    @Column(name = "opened_at", nullable = false, updatable = false)
    private Instant openedAt;

    @Column(name = "last_activity_at", nullable = false)
    private Instant lastActivityAt;

    @Column(name = "suspended_at")
    private Instant suspendedAt;

    @Column(name = "closed_at")
    private Instant closedAt;

    @Column(name = "close_reason")
    private String closeReason;

    @Column(name = "sealed_artifact_id")
    private UUID sealedArtifactId;

    /**
     * The context version this session last handed its agent (V082, ADR-064):
     * at open, on a resume that re-sent it, or on a refresh the agent asked
     * for. A resume re-sends the package only when the current version
     * differs from this, or from the one the agent presents.
     */
    @Column(name = "delivered_context_version", length = 64)
    private String deliveredContextVersion;

    /**
     * When the agent last resumed or reconnected (V084, ADR-066). Kept apart
     * from {@link #lastActivityAt} because a reconnect is not activity: on
     * SES-00000660, 240 resumes of a conversation that had ended kept it the
     * "most recently active" session of its agent, and new broadcasts went to
     * it for five days.
     */
    @Column(name = "last_reconnected_at")
    private Instant lastReconnectedAt;

    /**
     * Why the session is SUSPENDED (V085, ADR-067): {@code idle} when the
     * wind-down suspended it, the agent's own reason otherwise. Cleared when
     * the session is live again.
     */
    @Column(name = "suspend_reason", length = 64)
    private String suspendReason;

    /**
     * When the wind-down first stood this conversation down (V085, ADR-067).
     * Kept across a resume that carries no real turn, so a reconnect loop
     * cannot restart the expiry clock by being re-suspended on every sweep.
     */
    @Column(name = "wound_down_at")
    private Instant woundDownAt;

    /**
     * When a validator discarded this conversation (V111): closed without a
     * seal, never a source. A test session (SES-00000886) is the case it was
     * made for. Its turns stay on the record; nothing reads them as testimony.
     */
    @Column(name = "discarded_at")
    private Instant discardedAt;

    @Column(name = "discarded_by", length = 160)
    private String discardedBy;

    @Column(name = "discard_reason")
    private String discardReason;

    /**
     * When this conversation was found to be an integration test (V126,
     * ADR-082): at open, when it said so, or when a validator said so. A test
     * run is never a source, never demand, never on What needs you.
     */
    @Column(name = "test_run_at")
    private Instant testRunAt;

    /** The validator who said it is a test run; null when it said so itself. */
    @Column(name = "test_run_by", length = 160)
    private String testRunBy;

    @Column(name = "test_run_reason")
    private String testRunReason;

    protected AgentSession() {
    }

    AgentSession(String publicId, AgentIdentityEnvelope envelope, String subject, String function,
                 Classification clearance, List<String> scopes, String purpose, Map<String, Object> context,
                 String resumeTokenHash, Instant now) {
        this.id = UUID.randomUUID();
        this.publicId = publicId;
        this.agentId = envelope.agentId();
        this.agentClass = envelope.agentClass();
        this.agentVersion = envelope.agentVersion();
        this.organization = envelope.organization();
        this.domainScope = envelope.domainScope() == null ? List.of() : List.copyOf(envelope.domainScope());
        this.functionalScope = envelope.functionalScope() == null ? List.of() : List.copyOf(envelope.functionalScope());
        this.actingForType = envelope.actingFor() == null ? PrincipalType.NONE : envelope.actingFor().principalType();
        this.actingForId = envelope.actingFor() == null ? null : envelope.actingFor().principalId();
        this.tenantContext = envelope.tenantContext();
        this.protocolVersion = envelope.supportedProtocolVersion();
        this.channel = envelope.callbackOrStreamChannel();
        this.resumeSupported = envelope.sessionResumeTokenSupported();
        this.subject = subject;
        this.function = function;
        this.clearance = clearance;
        this.scopes = List.copyOf(scopes);
        this.state = SessionState.ACTIVE;
        this.purpose = purpose;
        this.context = context == null ? new LinkedHashMap<>() : new LinkedHashMap<>(context);
        this.resumeTokenHash = resumeTokenHash;
        this.lastAckSequence = 0;
        this.nextSequence = 1;
        this.openedAt = now;
        this.lastActivityAt = now;
    }

    void moveTo(SessionState next, Instant now) {
        moveTo(next, now, true);
    }

    /**
     * @param activity whether the move is something happening in the
     *                 conversation; a resume from SUSPENDED is not (ADR-066)
     */
    void moveTo(SessionState next, Instant now, boolean activity) {
        if (!state.canMoveTo(next)) {
            throw new IllegalSessionTransitionException(publicId, state, next);
        }
        this.state = next;
        if (activity) {
            this.lastActivityAt = now;
        }
        if (next == SessionState.SUSPENDED) {
            this.suspendedAt = now;
        }
        if (next.isLive()) {
            this.suspendedAt = null;
            this.suspendReason = null;
        }
        if (next == SessionState.CLOSED || next == SessionState.CLOSING) {
            this.closedAt = this.closedAt == null ? now : this.closedAt;
        }
    }

    /** The sequence is allocated in the database (row-locked); the entity follows it. */
    void sequenceAllocated(long allocated) {
        this.nextSequence = Math.max(this.nextSequence, allocated + 1);
    }

    void contextDelivered(String version) {
        this.deliveredContextVersion = version;
    }

    void touch(Instant now) {
        this.lastActivityAt = now;
    }

    /** A resume or reconnect: liveness of the connection, never activity (ADR-066). */
    void reconnected(Instant now) {
        this.lastReconnectedAt = now;
    }

    /**
     * Moves the replay floor without claiming anything was acknowledged: the
     * loop breaker's step past events the replay has already carried the
     * limit of times (ADR-066). Monotonic, and never past the log.
     */
    void advanceReplayFloor(long sequence) {
        acknowledge(sequence);
    }

    void acknowledge(long sequence) {
        if (sequence > lastAckSequence) {
            this.lastAckSequence = Math.min(sequence, nextSequence - 1);
        }
    }

    void updateContext(Map<String, Object> patch) {
        var merged = new LinkedHashMap<>(context);
        merged.putAll(patch);
        this.context = merged;
    }

    void rotateResumeToken(String hash) {
        this.resumeTokenHash = hash;
    }

    void suspendedBecause(String reason) {
        var r = reason == null ? "" : reason.strip();
        this.suspendReason = r.isEmpty() ? null : r.length() > 64 ? r.substring(0, 64) : r;
    }

    /** The wind-down stood this conversation down now; see {@link #woundDownAt}. */
    void woundDown(Instant at) {
        this.woundDownAt = at;
    }

    void closeWith(String reason) {
        this.closeReason = reason;
    }

    void sealedAs(UUID artifactId) {
        this.sealedArtifactId = artifactId;
    }

    void testRun(String who, String reason, Instant at) {
        this.testRunBy = who;
        this.testRunReason = reason;
        this.testRunAt = at;
    }

    void discardedBy(String who, String reason, Instant at) {
        this.discardedBy = who;
        this.discardReason = reason;
        this.discardedAt = at;
    }

    public UUID getId() { return id; }
    public String getPublicId() { return publicId; }
    public String getAgentId() { return agentId; }
    public AgentClass getAgentClass() { return agentClass; }
    public String getAgentVersion() { return agentVersion; }
    public String getOrganization() { return organization; }
    public List<String> getDomainScope() { return domainScope; }
    public List<String> getFunctionalScope() { return functionalScope; }
    public PrincipalType getActingForType() { return actingForType; }
    public String getActingForId() { return actingForId; }

    public String getOwningPrincipal() { return owningPrincipal; }

    void owningPrincipal(String principal, String source, String evidence, Instant at) {
        this.owningPrincipal = principal;
        this.principalSource = source;
        this.principalEvidence = evidence;
        this.principalAssignedBy = "open";
        this.principalAssignedAt = at;
    }

    public String getPrincipalSource() { return principalSource; }

    public String getPrincipalEvidence() { return principalEvidence; }

    public String getPrincipalAssignedBy() { return principalAssignedBy; }

    public Instant getPrincipalAssignedAt() { return principalAssignedAt; }
    public String getTenantContext() { return tenantContext; }
    public String getProtocolVersion() { return protocolVersion; }
    public SessionChannel getChannel() { return channel; }
    public boolean isResumeSupported() { return resumeSupported; }
    public String getSubject() { return subject; }
    public String getFunction() { return function; }
    public Classification getClearance() { return clearance; }
    public List<String> getScopes() { return scopes; }
    public SessionState getState() { return state; }
    public String getPurpose() { return purpose; }
    public String getDeliveredContextVersion() { return deliveredContextVersion; }
    public Map<String, Object> getContext() { return context; }
    String getResumeTokenHash() { return resumeTokenHash; }
    public long getLastAckSequence() { return lastAckSequence; }
    public long getNextSequence() { return nextSequence; }
    public Instant getOpenedAt() { return openedAt; }
    public Instant getLastActivityAt() { return lastActivityAt; }
    public Instant getLastReconnectedAt() { return lastReconnectedAt; }
    public String getSuspendReason() { return suspendReason; }
    public Instant getWoundDownAt() { return woundDownAt; }
    public Instant getSuspendedAt() { return suspendedAt; }
    public Instant getClosedAt() { return closedAt; }
    public String getCloseReason() { return closeReason; }
    public UUID getSealedArtifactId() { return sealedArtifactId; }
    public Instant getDiscardedAt() { return discardedAt; }
    public String getDiscardedBy() { return discardedBy; }
    public String getDiscardReason() { return discardReason; }
    public Instant getTestRunAt() { return testRunAt; }
    public String getTestRunBy() { return testRunBy; }
    public String getTestRunReason() { return testRunReason; }

    public boolean isTestRun() {
        return testRunAt != null;
    }

    /** Closed by a validator without a seal (V111): never a source, counted nowhere. */
    public boolean isDiscarded() {
        return discardedAt != null;
    }

    /**
     * Whether this conversation's testimony still waits for a person's seal
     * (ADR-036): CLOSING, or CLOSED by the wind-down because nobody sealed it
     * within the closing expiry (ADR-067 amendment, fix 5). A lapse is a
     * close with its reason on the record, never a seal and never a loss: the
     * transcript stays sealable by a validator for as long as it exists —
     * unless a validator discards it, which ends the wait (V111).
     */
    public boolean isAwaitingSeal() {
        return state == SessionState.CLOSING
                || (state == SessionState.CLOSED && sealedArtifactId == null && discardedAt == null
                        && sealLapsed(closeReason));
    }

    /** The close reason the wind-down writes when a seal lapses; it begins with {@link #SEAL_LAPSED}. */
    public static boolean sealLapsed(String closeReason) {
        return closeReason != null && closeReason.startsWith(SEAL_LAPSED);
    }

    /** The prefix of a lapsed seal's close reason; the reason the session first closed follows it. */
    public static final String SEAL_LAPSED = "seal lapsed (ADR-067)";

    /**
     * Whether this conversation has recalled, cited or proposed the object
     * (ARP-001 §6.2 materiality). Lives here rather than in the intervention
     * package because it is a fact about the session, and since ruling R-C
     * (2026-10-01) the governance routes ask it too: an act performed
     * elsewhere reaches only the conversations that have actually handled the
     * object, never every conversation of the principal.
     */
    public boolean hasTouched(String objectPublicId) {
        return objectPublicId != null
                && getContext().get("touched_objects") instanceof java.util.List<?> objects
                && objects.stream().anyMatch(o -> objectPublicId.equals(String.valueOf(o)));
    }
}
