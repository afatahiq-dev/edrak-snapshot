package com.isc.edrak.directed;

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
import java.util.Map;
import java.util.UUID;

/**
 * The BAIP-001 profile of one relationship session (V076, ADR-055): the
 * objective it runs under, the constitution the agent acknowledged, the
 * directed lifecycle, consent, the agenda cursor, the guard's counters and the
 * decomposition map. The relationship row ({@code agent_session}) keeps the
 * transcript, the event log, delivery and the seal.
 */
@Entity
@Table(name = "directed_session")
public class DirectedSession {

    public static final String PROFILE = "BAIP-001";

    @Id
    private UUID id;

    @Column(name = "session_id", nullable = false, updatable = false)
    private UUID sessionId;

    @Column(name = "session_public_id", nullable = false, updatable = false, length = 32)
    private String sessionPublicId;

    @Column(name = "profile", nullable = false, updatable = false, length = 16)
    private String profile = PROFILE;

    @Column(name = "agent_id", nullable = false, updatable = false, length = 160)
    private String agentId;

    @Column(name = "objective_ref", nullable = false, updatable = false, length = 32)
    private String objectiveRef;

    @Column(name = "objective_version", nullable = false, updatable = false)
    private int objectiveVersion;

    @Column(name = "eoc_ref", nullable = false, updatable = false, length = 32)
    private String eocRef;

    @Column(name = "eoc_sha256", nullable = false, updatable = false, length = 64)
    private String eocSha256;

    @Column(name = "expert_function", nullable = false, updatable = false, length = 64)
    private String expertFunction;

    @Column(name = "expert_language", nullable = false, updatable = false, length = 35)
    private String expertLanguage;

    /** V077: the expert as the agent keys them (a pseudonym, never a name); demand is counted by it. */
    @Column(name = "expert_key", length = 160)
    private String expertKey;

    @Column(name = "channel", nullable = false, updatable = false, length = 16)
    private String channel;

    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 16)
    private DirectedState state;

    @Enumerated(EnumType.STRING)
    @Column(name = "consent", nullable = false, length = 16)
    private ConsentState consent = ConsentState.PENDING;

    @Column(name = "consent_turn_ref", length = 160)
    private String consentTurnRef;

    @Column(name = "consent_at")
    private Instant consentAt;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "agenda", nullable = false)
    private Map<String, Object> agenda = new LinkedHashMap<>();

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "guard_state", nullable = false)
    private Map<String, Object> guardState = new LinkedHashMap<>();

    @Column(name = "adherence_breaches", nullable = false)
    private int adherenceBreaches;

    @Column(name = "expert_turns", nullable = false)
    private int expertTurns;

    @Column(name = "directives_issued", nullable = false)
    private int directivesIssued;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "outstanding_directive")
    private Map<String, Object> outstandingDirective;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "decomposition_map", nullable = false)
    private Map<String, Object> decompositionMap = new LinkedHashMap<>();

    @Column(name = "map_version", nullable = false)
    private long mapVersion;

    @Column(name = "map_sha256", length = 64)
    private String mapSha256;

    @Column(name = "opened_at", nullable = false, updatable = false)
    private Instant openedAt;

    @Column(name = "activated_at")
    private Instant activatedAt;

    @Column(name = "last_line_at")
    private Instant lastLineAt;

    @Column(name = "paused_at")
    private Instant pausedAt;

    @Column(name = "closing_at")
    private Instant closingAt;

    @Column(name = "closed_at")
    private Instant closedAt;

    @Column(name = "sealed_at")
    private Instant sealedAt;

    @Column(name = "sealed_source", length = 32)
    private String sealedSource;

    @Column(name = "withdrawn_at")
    private Instant withdrawnAt;

    @Column(name = "end_reason")
    private String endReason;

    /** V078 (ADR-058): how the gate admitted it — CERTIFIED, GATE_OFF or CERTIFICATION_RUN. */
    @Column(name = "admission", nullable = false, length = 24)
    private String admission = Admission.GATE_OFF;

    /** The CRT- under which it was admitted, or the certification run it belongs to. */
    @Column(name = "certification_ref", length = 32)
    private String certificationRef;

    /** The agent version the envelope declared at open. */
    @Column(name = "agent_version", length = 64)
    private String agentVersion;

    protected DirectedSession() {
    }

    DirectedSession(UUID sessionId, String sessionPublicId, String agentId, String objectiveRef, int objectiveVersion,
                    String eocRef, String eocSha256, String expertFunction, String expertLanguage, String channel,
                    Map<String, Object> map, Instant now) {
        this.id = UUID.randomUUID();
        this.sessionId = sessionId;
        this.sessionPublicId = sessionPublicId;
        this.agentId = agentId;
        this.objectiveRef = objectiveRef;
        this.objectiveVersion = objectiveVersion;
        this.eocRef = eocRef;
        this.eocSha256 = eocSha256;
        this.expertFunction = expertFunction;
        this.expertLanguage = expertLanguage;
        this.channel = channel;
        this.state = DirectedState.OPENING;
        this.decompositionMap = map;
        this.openedAt = now;
        this.lastLineAt = now;
    }

    void moveTo(DirectedState next, Instant now) {
        if (state.ended() && !(state == DirectedState.SEALED && next == DirectedState.WITHDRAWN)) {
            throw new IllegalStateException(sessionPublicId + " is " + state + "; it cannot become " + next + ".");
        }
        state = next;
        switch (next) {
            case ACTIVE -> {
                if (activatedAt == null) {
                    activatedAt = now;
                }
                pausedAt = null;
            }
            case PAUSED -> pausedAt = now;
            case CLOSING -> closingAt = now;
            case AWAITING_SEAL, CLOSED -> closedAt = closedAt == null ? now : closedAt;
            case SEALED -> sealedAt = now;
            case WITHDRAWN -> withdrawnAt = now;
            default -> {
            }
        }
    }

    void consent(ConsentState next, String turnRef, Instant now) {
        consent = next;
        consentTurnRef = turnRef;
        consentAt = now;
    }

    void agenda(Map<String, Object> next) {
        agenda = new LinkedHashMap<>(next);
    }

    void guardState(Map<String, Object> next) {
        guardState = new LinkedHashMap<>(next);
    }

    int breach() {
        return ++adherenceBreaches;
    }

    void expertSpoke() {
        expertTurns++;
    }

    int directiveIssued(Map<String, Object> outstanding) {
        outstandingDirective = outstanding;
        return ++directivesIssued;
    }

    void outstanding(Map<String, Object> next) {
        outstandingDirective = next;
    }

    void map(Map<String, Object> next) {
        decompositionMap = next;
        mapVersion++;
    }

    void freezeMap(String sha256) {
        mapSha256 = sha256;
    }

    void line(Instant now) {
        lastLineAt = now;
    }

    void sealedAs(String source, Instant now) {
        sealedSource = source;
        moveTo(DirectedState.SEALED, now);
    }

    void expertKey(String key) {
        expertKey = key;
    }

    void endReason(String reason) {
        endReason = reason;
    }

    void admitted(String how, String ref, String version) {
        admission = how;
        certificationRef = ref;
        agentVersion = version == null || version.length() <= 64 ? version : version.substring(0, 64);
    }

    /** How the certification gate admitted a session (ADR-058). */
    public static final class Admission {
        public static final String CERTIFIED = "CERTIFIED";
        public static final String GATE_OFF = "GATE_OFF";
        public static final String CERTIFICATION_RUN = "CERTIFICATION_RUN";

        private Admission() {
        }
    }

    public UUID getId() { return id; }
    public UUID getSessionId() { return sessionId; }
    public String getSessionPublicId() { return sessionPublicId; }
    public String getProfile() { return profile; }
    public String getAgentId() { return agentId; }
    public String getObjectiveRef() { return objectiveRef; }
    public int getObjectiveVersion() { return objectiveVersion; }
    public String getEocRef() { return eocRef; }
    public String getEocSha256() { return eocSha256; }
    public String getExpertFunction() { return expertFunction; }
    public String getExpertLanguage() { return expertLanguage; }
    public String getExpertKey() { return expertKey; }
    public String getChannel() { return channel; }
    public DirectedState getState() { return state; }
    public ConsentState getConsent() { return consent; }
    public String getConsentTurnRef() { return consentTurnRef; }
    public Instant getConsentAt() { return consentAt; }
    public Map<String, Object> getAgenda() { return agenda; }
    public Map<String, Object> getGuardState() { return guardState; }
    public int getAdherenceBreaches() { return adherenceBreaches; }
    public int getExpertTurns() { return expertTurns; }
    public int getDirectivesIssued() { return directivesIssued; }
    public Map<String, Object> getOutstandingDirective() { return outstandingDirective; }
    public Map<String, Object> getDecompositionMap() { return decompositionMap; }
    public long getMapVersion() { return mapVersion; }
    public String getMapSha256() { return mapSha256; }
    public Instant getOpenedAt() { return openedAt; }
    public Instant getActivatedAt() { return activatedAt; }
    public Instant getLastLineAt() { return lastLineAt; }
    public Instant getPausedAt() { return pausedAt; }
    public Instant getClosingAt() { return closingAt; }
    public Instant getClosedAt() { return closedAt; }
    public Instant getSealedAt() { return sealedAt; }
    public String getSealedSource() { return sealedSource; }
    public Instant getWithdrawnAt() { return withdrawnAt; }
    public String getEndReason() { return endReason; }
    public String getAdmission() { return admission; }
    public String getCertificationRef() { return certificationRef; }
    public String getAgentVersion() { return agentVersion; }

    /** Admitted under a signed certification (ADR-058); a session opened with the gate off, or a run's own, is not. */
    public boolean isCertified() { return Admission.CERTIFIED.equals(admission); }

    /** A certification run's own session: the scripted expert drives it (ADR-058). */
    public boolean isCertificationRun() { return Admission.CERTIFICATION_RUN.equals(admission); }
}
