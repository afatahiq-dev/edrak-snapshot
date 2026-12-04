package com.isc.edrak.episode;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface EpisodeRepository extends JpaRepository<Episode, UUID> {

    // Every read pulls the measurements, the outcome definitions they were
    // judged against, and the identities behind those definitions (CC-3).
    // Without the definition a measurement is a number with no unit and no
    // direction; without the identity it has no metric code. Open-in-view is
    // off, so leaving any of it to lazy loading fails wherever a response is
    // mapped after the transaction closes — the defect this project has
    // shipped most, and the retry path caught this one.

    @EntityGraph(attributePaths = {"measurements", "measurements.outcome",
            "measurements.definition", "measurements.definition.outcome"})
    Optional<Episode> findByPublicId(String publicId);

    /**
     * Idempotent recording: the runtime's own id is the natural key.
     *
     * <p>Fetched with its measurements, because the caller returns this
     * episode to whoever retried. Leaving it lazy made the retry path fail
     * where the create path worked — the same request, answered twice, one of
     * them a 500.
     */
    @EntityGraph(attributePaths = {"measurements", "measurements.outcome",
            "measurements.definition", "measurements.definition.outcome"})
    Optional<Episode> findByExternalReference(String externalReference);

    @EntityGraph(attributePaths = {"measurements", "measurements.outcome",
            "measurements.definition", "measurements.definition.outcome"})
    List<Episode> findByExperienceIdOrderByStartedAtDesc(UUID experienceId);

    /**
     * Evidence about one exact assembly version.
     *
     * <p>The unit a learning is drawn from: episodes of different compositions
     * pooled together would produce a signal about nothing in particular.
     */
    @EntityGraph(attributePaths = {"measurements", "measurements.outcome",
            "measurements.definition", "measurements.definition.outcome"})
    List<Episode> findByAssemblyVersionIdOrderByStartedAtAsc(UUID assemblyVersionId);

    @Query("select count(e) from Episode e where e.assemblyVersionId = :assemblyVersionId")
    long countForAssemblyVersion(@Param("assemblyVersionId") UUID assemblyVersionId);
}
