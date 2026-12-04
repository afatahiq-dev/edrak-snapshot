package com.isc.edrak.pattern;

import com.isc.edrak.governance.LifecycleState;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ExperiencePatternVersionRepository
        extends JpaRepository<ExperiencePatternVersion, UUID> {

    Optional<ExperiencePatternVersion> findByPatternIdAndVersion(UUID patternId, long version);

    Optional<ExperiencePatternVersion> findByPatternIdAndState(UUID patternId, LifecycleState state);

    List<ExperiencePatternVersion> findByState(LifecycleState state);

    @Query("select coalesce(max(v.version), 0) from ExperiencePatternVersion v "
            + "where v.pattern.id = :patternId")
    long highestVersion(@Param("patternId") UUID patternId);

    @Query("select v from ExperiencePatternVersion v join fetch v.pattern p "
            + "where v.state = com.isc.edrak.governance.LifecycleState.CONFIRMED "
            + "and p.code in :codes order by p.code asc")
    List<ExperiencePatternVersion> findConfirmedByCodes(@Param("codes") List<String> codes);
}
