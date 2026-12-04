package com.isc.edrak.objective;

import com.isc.edrak.common.Classification;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One version of an Interaction Objective, {@code OBJ-} (BAIP-001 §6, V074).
 *
 * <p>What a directed session is for: the charter movement it serves, the
 * domain and its scope, the expert it is held with, the exit criteria a rule
 * decides, and the budget. The content of a version never changes once
 * drafted; a change is a new version, approved again by its owner (§6.3). Only
 * the lifecycle columns move.
 */
@Entity
@Table(name = "interaction_objective")
public class InteractionObjective {

    @Id
    private UUID id;

    @Column(name = "public_id", nullable = false, updatable = false, length = 32)
    private String publicId;

    @Column(nullable = false, updatable = false)
    private int version;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private ObjectiveState state;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 16)
    private ObjectiveMovement movement;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 32)
    private ObjectiveKind kind;

    @Column(nullable = false, updatable = false)
    private String statement;

    @Column(name = "domain_code", nullable = false, updatable = false, length = 64)
    private String domainCode;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "in_scope", nullable = false, updatable = false)
    private List<String> inScope;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "out_of_scope", nullable = false, updatable = false)
    private List<String> outOfScope;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "focus_components", nullable = false, updatable = false)
    private List<String> focusComponents;

    @Enumerated(EnumType.STRING)
    @Column(name = "classification_ceiling", nullable = false, updatable = false, length = 32)
    private Classification classificationCeiling;

    @Column(name = "expert_function", nullable = false, updatable = false, length = 64)
    private String expertFunction;

    @Column(name = "expert_expertise", updatable = false)
    private String expertExpertise;

    @Column(name = "expert_language", nullable = false, updatable = false, length = 16)
    private String expertLanguage;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "exit_criteria", nullable = false, updatable = false)
    private List<Map<String, Object>> exitCriteria;

    @Column(name = "budget_max_minutes", nullable = false, updatable = false)
    private int budgetMaxMinutes;

    @Column(name = "budget_max_turns", nullable = false, updatable = false)
    private int budgetMaxTurns;

    @Column(name = "budget_max_directives_per_minute", nullable = false, updatable = false)
    private int budgetMaxDirectivesPerMinute;

    @Column(name = "carries_forward", updatable = false, length = 32)
    private String carriesForward;

    @Column(name = "drafted_by", nullable = false, updatable = false, length = 160)
    private String draftedBy;

    @Column(name = "drafted_by_function", updatable = false, length = 64)
    private String draftedByFunction;

    @Column(name = "drafted_by_actor", nullable = false, updatable = false, length = 16)
    private String draftedByActor;

    @Column(name = "drafted_at", nullable = false, updatable = false)
    private Instant draftedAt;

    @Column(name = "approved_by", length = 160)
    private String approvedBy;

    @Column(name = "approved_by_function", length = 64)
    private String approvedByFunction;

    @Column(name = "approved_at")
    private Instant approvedAt;

    @Column(name = "approval_reason")
    private String approvalReason;

    @Column(name = "eoc_ref", length = 32)
    private String eocRef;

    @Column(name = "eoc_sha256", length = 64)
    private String eocSha256;

    @Column(name = "active_since")
    private Instant activeSince;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "sessions", nullable = false)
    private List<String> sessions;

    @Column(name = "ended_at")
    private Instant endedAt;

    @Column(name = "ended_by", length = 160)
    private String endedBy;

    @Column(name = "end_reason")
    private String endReason;

    @Column(name = "superseded_by_version")
    private Integer supersededByVersion;

    @Version
    @Column(name = "record_version", nullable = false)
    private long recordVersion;

    protected InteractionObjective() {
    }

    InteractionObjective(String publicId, int version, DraftObjectiveCommand draft,
                         List<Map<String, Object>> exitCriteria, String draftedBy, String draftedByFunction,
                         String draftedByActor, Instant draftedAt) {
        this.id = UUID.randomUUID();
        this.publicId = publicId;
        this.version = version;
        this.state = ObjectiveState.DRAFT;
        this.movement = draft.movement();
        this.kind = draft.kind();
        this.statement = draft.statement();
        this.domainCode = draft.domain();
        this.inScope = List.copyOf(draft.inScope());
        this.outOfScope = List.copyOf(draft.outOfScope());
        this.focusComponents = List.copyOf(draft.focusComponents());
        this.classificationCeiling = draft.classificationCeiling();
        this.expertFunction = draft.expertFunction();
        this.expertExpertise = draft.expertExpertise();
        this.expertLanguage = draft.expertLanguage();
        this.exitCriteria = List.copyOf(exitCriteria);
        this.budgetMaxMinutes = draft.budgetMaxMinutes();
        this.budgetMaxTurns = draft.budgetMaxTurns();
        this.budgetMaxDirectivesPerMinute = draft.budgetMaxDirectivesPerMinute();
        this.carriesForward = draft.carriesForward();
        this.draftedBy = draftedBy;
        this.draftedByFunction = draftedByFunction;
        this.draftedByActor = draftedByActor;
        this.draftedAt = draftedAt;
        this.sessions = new ArrayList<>();
    }

    void approve(String by, String function, String reason, String eocRef, String eocSha256, Instant at) {
        transitionTo(ObjectiveState.APPROVED);
        this.approvedBy = by;
        this.approvedByFunction = function;
        this.approvalReason = reason;
        this.approvedAt = at;
        this.eocRef = eocRef;
        this.eocSha256 = eocSha256;
    }

    void activate(String session, Instant at) {
        if (state == ObjectiveState.APPROVED) {
            transitionTo(ObjectiveState.ACTIVE);
            this.activeSince = at;
        }
        if (session != null && !sessions.contains(session)) {
            var next = new ArrayList<>(sessions);
            next.add(session);
            this.sessions = next;
        }
    }

    void end(ObjectiveState target, String by, String reason, Instant at) {
        transitionTo(target);
        this.endedBy = by;
        this.endReason = reason;
        this.endedAt = at;
    }

    void supersede(int byVersion, String by, Instant at) {
        end(ObjectiveState.SUPERSEDED, by, "Superseded by version " + byVersion + ", approved by its owner.", at);
        this.supersededByVersion = byVersion;
    }

    private void transitionTo(ObjectiveState target) {
        if (!state.canTransitionTo(target)) {
            throw new com.isc.edrak.governance.RefusedException("OBJECTIVE_TRANSITION_REFUSED", 409,
                    "%s v%d is %s and cannot become %s.".formatted(publicId, version, state, target),
                    "Read the objective's current state; an ended version stays ended, and a change is a new version.");
        }
        this.state = target;
    }

    public UUID getId() { return id; }
    public String getPublicId() { return publicId; }
    public int getVersion() { return version; }
    public ObjectiveState getState() { return state; }
    public ObjectiveMovement getMovement() { return movement; }
    public ObjectiveKind getKind() { return kind; }
    public String getStatement() { return statement; }
    public String getDomainCode() { return domainCode; }
    public List<String> getInScope() { return inScope; }
    public List<String> getOutOfScope() { return outOfScope; }
    public List<String> getFocusComponents() { return focusComponents; }
    public Classification getClassificationCeiling() { return classificationCeiling; }
    public String getExpertFunction() { return expertFunction; }
    public String getExpertExpertise() { return expertExpertise; }
    public String getExpertLanguage() { return expertLanguage; }
    public List<Map<String, Object>> getExitCriteria() { return exitCriteria; }
    public int getBudgetMaxMinutes() { return budgetMaxMinutes; }
    public int getBudgetMaxTurns() { return budgetMaxTurns; }
    public int getBudgetMaxDirectivesPerMinute() { return budgetMaxDirectivesPerMinute; }
    public String getCarriesForward() { return carriesForward; }
    public String getDraftedBy() { return draftedBy; }
    public String getDraftedByFunction() { return draftedByFunction; }
    public String getDraftedByActor() { return draftedByActor; }
    public Instant getDraftedAt() { return draftedAt; }
    public String getApprovedBy() { return approvedBy; }
    public String getApprovedByFunction() { return approvedByFunction; }
    public Instant getApprovedAt() { return approvedAt; }
    public String getApprovalReason() { return approvalReason; }
    public String getEocRef() { return eocRef; }
    public String getEocSha256() { return eocSha256; }
    public Instant getActiveSince() { return activeSince; }
    public List<String> getSessions() { return sessions; }
    public Instant getEndedAt() { return endedAt; }
    public String getEndedBy() { return endedBy; }
    public String getEndReason() { return endReason; }
    public Integer getSupersededByVersion() { return supersededByVersion; }
}
