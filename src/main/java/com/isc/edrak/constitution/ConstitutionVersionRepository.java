package com.isc.edrak.constitution;

import com.isc.edrak.governance.LifecycleState;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ConstitutionVersionRepository extends JpaRepository<ConstitutionVersion, UUID> {

    Optional<ConstitutionVersion> findByPrincipleIdAndVersion(UUID principleId, long version);

    Optional<ConstitutionVersion> findByPrincipleIdAndState(UUID principleId, LifecycleState state);

    List<ConstitutionVersion> findByState(LifecycleState state);

    /**
     * Versions in a state with their principle loaded.
     *
     * <p>The proposed list is serialised after its transaction has closed, and
     * open-in-view is off, so a principle left as a lazy proxy failed the whole
     * request the moment there was anything to list. {@link #findByState} is
     * for callers that read within a transaction.
     */
    @Query("select v from ConstitutionVersion v join fetch v.principle p where v.state = :state")
    List<ConstitutionVersion> findByStateWithPrinciple(@Param("state") LifecycleState state);

    @Query("select coalesce(max(v.version), 0) from ConstitutionVersion v "
            + "where v.principle.id = :principleId")
    long highestVersion(@Param("principleId") UUID principleId);

    /**
     * What {@link ConstitutionInForce} chooses from: every CONFIRMED version, and the SUPERSEDED versions of a
     * principle whose CONFIRMED version has not taken effect by {@code on} (ADR-095 ruling 2: in its notice, the
     * version it replaced still governs). A superseded version of a principle whose confirmed one is in force is never
     * read. The queries that read CONFIRMED as in force are gone, so none is called by mistake.
     */
    String STANDING = "select v from ConstitutionVersion v join fetch v.principle p "
            + "where (v.state = com.isc.edrak.governance.LifecycleState.CONFIRMED "
            + "or (v.state = com.isc.edrak.governance.LifecycleState.SUPERSEDED and exists ("
            + "select c from ConstitutionVersion c where c.principle = v.principle "
            + "and c.state = com.isc.edrak.governance.LifecycleState.CONFIRMED "
            + "and c.effectiveFrom > :on and c.version > v.version))) ";

    @Query(STANDING + "and p.scope = :scope")
    List<ConstitutionVersion> findStandingInScope(@Param("scope") String scope, @Param("on") java.time.LocalDate on);

    @Query(STANDING + "and p.scope = :scope and p.code in :codes")
    List<ConstitutionVersion> findStandingByCodes(@Param("scope") String scope, @Param("codes") List<String> codes,
                                                  @Param("on") java.time.LocalDate on);

    @Query(STANDING + "and p.code = :code")
    List<ConstitutionVersion> findStandingByCode(@Param("code") String code, @Param("on") java.time.LocalDate on);
}
