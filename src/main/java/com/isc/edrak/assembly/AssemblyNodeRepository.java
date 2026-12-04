package com.isc.edrak.assembly;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface AssemblyNodeRepository extends JpaRepository<AssemblyNode, UUID> {

    /**
     * Confirmed assemblies that compose a given capability — "where has this
     * been used before", the question section 15 says Edrak exists to answer
     * about a capability the registry owns.
     */
    @Query("select n from AssemblyNode n join fetch n.assemblyVersion v join fetch v.assembly "
            + "where n.capabilityRef = :capabilityRef "
            + "and v.state = com.isc.edrak.governance.LifecycleState.CONFIRMED")
    List<AssemblyNode> findConfirmedUsesOf(@Param("capabilityRef") String capabilityRef);

    /**
     * Every declared capability gap in confirmed assemblies (section 14.1):
     * what the enterprise has committed to needing but has not built.
     */
    @Query("select n from AssemblyNode n join fetch n.assemblyVersion v join fetch v.assembly "
            + "where n.capabilityGap = true "
            + "and v.state = com.isc.edrak.governance.LifecycleState.CONFIRMED")
    List<AssemblyNode> findConfirmedCapabilityGaps();

    /**
     * The step keys of one version, in document order — the vocabulary a
     * report about a run of that version is allowed to use (V046).
     *
     * <p>Keys rather than nodes, because the caller is checking membership and
     * listing the alternatives in a refusal. Loading the whole derivation to
     * do that would pull capability references and outcome arrays nobody is
     * going to look at.
     */
    @Query("select n.nodeKey from AssemblyNode n "
            + "where n.assemblyVersion.id = :assemblyVersionId order by n.ordinal")
    List<String> findNodeKeys(@Param("assemblyVersionId") UUID assemblyVersionId);
}
