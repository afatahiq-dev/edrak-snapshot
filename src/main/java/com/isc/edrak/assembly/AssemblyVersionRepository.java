package com.isc.edrak.assembly;

import com.isc.edrak.governance.LifecycleState;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AssemblyVersionRepository extends JpaRepository<AssemblyVersion, UUID> {

    Optional<AssemblyVersion> findByAssemblyIdAndVersion(UUID assemblyId, long version);

    /**
     * The version with its derivation loaded.
     *
     * <p>Nodes and edges are part of the assembly aggregate — an assembly
     * without its steps is not an assembly — so a caller that receives one
     * legitimately expects to read them, including after the transaction has
     * closed. Leaving them lazy makes that an exception rather than an answer.
     */
    @EntityGraph(attributePaths = {"assembly", "nodes", "edges"})
    Optional<AssemblyVersion> findByAssemblyIdAndState(UUID assemblyId, LifecycleState state);

    @EntityGraph(attributePaths = {"assembly", "nodes", "edges"})
    Optional<AssemblyVersion> findWithDerivedByAssemblyIdAndVersion(UUID assemblyId, long version);

    /**
     * The whole history, derivations included.
     *
     * <p>Fetched rather than lazy because every caller of this renders a step
     * count: leaving it lazy makes the history endpoint fail the moment the
     * transaction closes, which is precisely the defect the API tests exist to
     * catch.
     */
    @EntityGraph(attributePaths = {"assembly", "nodes", "edges"})
    List<AssemblyVersion> findByAssemblyIdOrderByVersionAsc(UUID assemblyId);

    @EntityGraph(attributePaths = {"assembly", "nodes", "edges"})
    List<AssemblyVersion> findByState(LifecycleState state);

    @Query("select coalesce(max(v.version), 0) from AssemblyVersion v "
            + "where v.assembly.id = :assemblyId")
    long highestVersion(@Param("assemblyId") UUID assemblyId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select v from AssemblyVersion v "
            + "where v.assembly.id = :assemblyId and v.state = :state")
    Optional<AssemblyVersion> findAndLockByAssemblyIdAndState(
            @Param("assemblyId") UUID assemblyId, @Param("state") LifecycleState state);
}
