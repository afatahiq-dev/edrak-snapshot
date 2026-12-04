package com.isc.edrak.component;

import com.isc.edrak.experience.Experience;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * COMPOSES: an evidenced edge saying an experience is lived in a component
 * (BAIP-001 §5.1; D-2; V079).
 *
 * <p>Its own row and its own decision, as an {@code isc.pain} edge is: an
 * experience may be named in a component by one session and in another
 * component by the next, and the claim is a person's to confirm, not a
 * property of either end. The ends never change; a wrong edge is rejected and
 * another proposed.
 *
 * <p>{@code affectedAreaCodes} is the component's domain followed by the
 * experience's domains, fixed when the edge is proposed so the bar cannot move
 * under it. The person who decides holds validate authority over all of them.
 */
@Entity
@Table(name = "component_composition")
public class ComponentComposition {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "component_id", nullable = false, updatable = false)
    private Component component;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "experience_id", nullable = false, updatable = false)
    private Experience experience;

    @Column(name = "experience_public_id", nullable = false, length = 32, updatable = false)
    private String experiencePublicId;

    @Enumerated(EnumType.STRING)
    @Column(name = "state", nullable = false, length = 32)
    private ComponentCompositionState state;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "evidence", nullable = false, updatable = false)
    private Map<String, Object> evidence;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "affected_area_codes", nullable = false, updatable = false)
    private List<String> affectedAreaCodes;

    @Enumerated(EnumType.STRING)
    @Column(name = "origin", nullable = false, length = 32, updatable = false)
    private ComponentOrigin origin;

    @Column(name = "origin_ref", nullable = false, length = 128, updatable = false)
    private String originRef;

    @Column(name = "proposed_by", nullable = false, length = 160, updatable = false)
    private String proposedBy;

    @Column(name = "proposed_at", nullable = false, updatable = false)
    private Instant proposedAt;

    @Column(name = "decided_by", length = 160)
    private String decidedBy;

    @Column(name = "decided_at")
    private Instant decidedAt;

    @Column(name = "decision_reason")
    private String decisionReason;

    @Version
    @Column(name = "record_version", nullable = false)
    private long recordVersion;

    protected ComponentComposition() {
    }

    ComponentComposition(Component component, Experience experience, Map<String, Object> evidence,
                         List<String> affectedAreaCodes, ComponentOrigin origin, String originRef,
                         String proposedBy, Instant proposedAt) {
        this.id = UUID.randomUUID();
        this.component = component;
        this.experience = experience;
        this.experiencePublicId = experience.getPublicId();
        this.evidence = Map.copyOf(evidence);
        this.affectedAreaCodes = List.copyOf(affectedAreaCodes);
        this.origin = origin;
        this.originRef = originRef;
        this.proposedBy = proposedBy;
        this.proposedAt = proposedAt;
        this.state = ComponentCompositionState.PROPOSED;
    }

    void decide(ComponentCompositionState to, String by, Instant at, String reason) {
        var allowed = state == ComponentCompositionState.PROPOSED
                ? to != ComponentCompositionState.PROPOSED
                : state == ComponentCompositionState.CONFIRMED && to == ComponentCompositionState.ARCHIVED;
        if (!allowed) {
            throw new IllegalStateException("The composition of %s in %s is %s; it cannot become %s."
                    .formatted(experiencePublicId, component.getPublicId(), state, to));
        }
        this.state = to;
        this.decidedBy = by;
        this.decidedAt = at;
        this.decisionReason = reason;
    }

    public UUID getId() {
        return id;
    }

    public Component getComponent() {
        return component;
    }

    public Experience getExperience() {
        return experience;
    }

    public String getExperiencePublicId() {
        return experiencePublicId;
    }

    public ComponentCompositionState getState() {
        return state;
    }

    public Map<String, Object> getEvidence() {
        return evidence;
    }

    public List<String> getAffectedAreaCodes() {
        return affectedAreaCodes;
    }

    public ComponentOrigin getOrigin() {
        return origin;
    }

    public String getOriginRef() {
        return originRef;
    }

    public String getProposedBy() {
        return proposedBy;
    }

    public Instant getProposedAt() {
        return proposedAt;
    }

    public String getDecidedBy() {
        return decidedBy;
    }

    public Instant getDecidedAt() {
        return decidedAt;
    }

    public String getDecisionReason() {
        return decisionReason;
    }
}
