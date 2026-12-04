package com.isc.edrak.assembly;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import java.util.UUID;

/**
 * One semantic dependency between two steps (section 6.1).
 *
 * <p>Computed rather than authored: the document declares outcomes, and an edge
 * exists exactly where one step requires an outcome another step produces.
 *
 * <p>The outcome is carried on the edge because it is the reason the dependency
 * exists. Two steps can depend on each other through more than one outcome, and
 * collapsing that to a single unlabelled arrow would lose which one broke when
 * a capability stops producing it.
 */
@Entity
@Table(name = "assembly_edge")
public class AssemblyEdge {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "assembly_version_id", nullable = false, updatable = false)
    private AssemblyVersion assemblyVersion;

    @Column(name = "from_node_key", nullable = false, length = 64, updatable = false)
    private String fromNodeKey;

    @Column(name = "to_node_key", nullable = false, length = 64, updatable = false)
    private String toNodeKey;

    @Column(name = "outcome", nullable = false, length = 160, updatable = false)
    private String outcome;

    protected AssemblyEdge() {
    }

    AssemblyEdge(AssemblyVersion assemblyVersion, String fromNodeKey, String toNodeKey,
                 String outcome) {
        this.id = UUID.randomUUID();
        this.assemblyVersion = assemblyVersion;
        this.fromNodeKey = fromNodeKey;
        this.toNodeKey = toNodeKey;
        this.outcome = outcome;
    }

    public UUID getId() {
        return id;
    }

    public String getFromNodeKey() {
        return fromNodeKey;
    }

    public String getToNodeKey() {
        return toNodeKey;
    }

    public String getOutcome() {
        return outcome;
    }
}
