package com.isc.edrak.assembly;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.util.List;
import java.util.UUID;

/**
 * One step of an assembly, normalized out of the EAL (section 6.1).
 *
 * <p>Derived from the document, never authored directly. It exists so that
 * "which experiences use this capability" and "what still has no capability
 * behind it" are index lookups rather than a parse of every document in the
 * repository.
 *
 * <p>{@code capabilityGap} is section 14.1's "explicitly marked as a Capability
 * Gap", and it is the useful half of that rule: an experience needing something
 * nobody has built is what the Factory most wants to discover, and a marked gap
 * is a queryable statement of it rather than a plausible-looking invented id.
 */
@Entity
@Table(name = "assembly_node")
public class AssemblyNode {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "assembly_version_id", nullable = false, updatable = false)
    private AssemblyVersion assemblyVersion;

    @Column(name = "node_key", nullable = false, length = 64, updatable = false)
    private String nodeKey;

    @Column(name = "ordinal", nullable = false, updatable = false)
    private int ordinal;

    @Column(name = "capability_ref", nullable = false, length = 160, updatable = false)
    private String capabilityRef;

    @Column(name = "capability_gap", nullable = false, updatable = false)
    private boolean capabilityGap;

    @Column(name = "capability_id", updatable = false)
    private UUID capabilityId;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "requires_outcomes", nullable = false, updatable = false)
    private List<String> requiresOutcomes;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "produces_outcomes", nullable = false, updatable = false)
    private List<String> producesOutcomes;

    /** The pains this step says it removes (V173; ADR-103 amendment 2, P5). */
    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "removes_pains", nullable = false, updatable = false)
    private List<String> removesPains = List.of();

    /** How the step removes them: the mechanism its author claims (V174). An intention, not a measurement. */
    @Column(name = "removes_how", updatable = false)
    private String removesHow;

    /**
     * Deliberate actions this step asks of the person, or null when the step
     * declares no interaction at all (section 12's interaction budget).
     */
    @Column(name = "interaction_cost", updatable = false)
    private Integer interactionCost;

    @Enumerated(EnumType.STRING)
    @Column(name = "interaction_justification", length = 32, updatable = false)
    private EalDocument.Justification interactionJustification;

    protected AssemblyNode() {
    }

    AssemblyNode(AssemblyVersion assemblyVersion, EalDocument.Step step, int ordinal,
                 UUID capabilityId) {
        this.id = UUID.randomUUID();
        this.assemblyVersion = assemblyVersion;
        this.nodeKey = step.id();
        this.ordinal = ordinal;
        this.capabilityRef = step.capability();
        this.capabilityGap = step.gap();
        this.capabilityId = capabilityId;
        this.requiresOutcomes = List.copyOf(step.requires());
        this.producesOutcomes = List.copyOf(step.produces());
        this.removesPains = List.copyOf(step.removes());
        this.removesHow = step.removesHow();
        this.interactionCost = step.interaction() == null
                ? null : step.interaction().cost();
        this.interactionJustification = step.interaction() == null
                ? null : step.interaction().justification();
    }

    public UUID getId() {
        return id;
    }

    public String getNodeKey() {
        return nodeKey;
    }

    public int getOrdinal() {
        return ordinal;
    }

    public String getCapabilityRef() {
        return capabilityRef;
    }

    public boolean isCapabilityGap() {
        return capabilityGap;
    }

    public UUID getCapabilityId() {
        return capabilityId;
    }

    public List<String> getRequiresOutcomes() {
        return requiresOutcomes;
    }

    public List<String> getProducesOutcomes() {
        return producesOutcomes;
    }

    public List<String> getRemovesPains() {
        return removesPains;
    }

    public String getRemovesHow() {
        return removesHow;
    }

    /** Null when the step declares no interaction; zero means it declares none is needed. */
    public Integer getInteractionCost() {
        return interactionCost;
    }

    public EalDocument.Justification getInteractionJustification() {
        return interactionJustification;
    }

    public boolean declaresInteraction() {
        return interactionCost != null;
    }
}
