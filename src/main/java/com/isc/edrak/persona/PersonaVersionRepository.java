package com.isc.edrak.persona;

import com.isc.edrak.governance.LifecycleState;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PersonaVersionRepository extends JpaRepository<PersonaVersion, UUID> {

    Optional<PersonaVersion> findByPersonaIdAndVersion(UUID personaId, long version);

    Optional<PersonaVersion> findByPersonaIdAndState(UUID personaId, LifecycleState state);

    /** The newest version in a state that may hold several, such as PROPOSED. */
    Optional<PersonaVersion> findFirstByPersonaIdAndStateOrderByVersionDesc(UUID personaId, LifecycleState state);

    List<PersonaVersion> findByState(LifecycleState state);

    @Query("select coalesce(max(v.version), 0) from PersonaVersion v "
            + "where v.persona.id = :personaId")
    long highestVersion(@Param("personaId") UUID personaId);

    /**
     * The confirmed definitions behind a list of codes.
     *
     * <p>Joins the identity in so a caller can read the code without a second
     * query per row, and orders by it so a refusal listing what was missing
     * reads the same way twice.
     */
    @Query("select v from PersonaVersion v join fetch v.persona p "
            + "where v.state = com.isc.edrak.governance.LifecycleState.CONFIRMED "
            + "and p.code in :codes order by p.code asc")
    List<PersonaVersion> findConfirmedByCodes(@Param("codes") List<String> codes);

    @Query("select v from PersonaVersion v join fetch v.persona p "
            + "where v.state = com.isc.edrak.governance.LifecycleState.CONFIRMED "
            + "order by p.code asc")
    List<PersonaVersion> findAllConfirmed();

    /**
     * Everything waiting on a decision, identity joined in.
     *
     * <p>The join matters: a caller renders the code and the public id, and
     * {@link #findByState} leaves {@code persona} a lazy proxy, so reading
     * either outside the transaction throws. The route that lists these for the
     * console did exactly that on its first run.
     */
    @Query("select v from PersonaVersion v join fetch v.persona p "
            + "where v.state = com.isc.edrak.governance.LifecycleState.PROPOSED "
            + "order by p.code asc")
    List<PersonaVersion> findAllProposed();

    List<PersonaVersion> findByPersonaIdOrderByVersionDesc(UUID personaId);
}
