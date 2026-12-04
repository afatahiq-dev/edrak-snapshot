package com.isc.edrak.episode;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface EpisodeStepRepository extends JpaRepository<EpisodeStep, UUID> {

    /**
     * The steps of one run.
     *
     * <p>Ordered by key and then by pass rather than by the assembly's
     * ordinal: the ordinal lives on {@code assembly_node}, and ordering a
     * single run's records by it would mean a join whose only purpose is
     * presentation. A caller showing a run beside its assembly has the
     * assembly already.
     */
    List<EpisodeStep> findByEpisodeIdOrderByNodeKeyAscAttemptAsc(UUID episodeId);

    /**
     * Whether these steps of this run have already been reported.
     *
     * <p>The unique index refuses a repeat anyway. This exists so the refusal
     * says which step was already there, rather than surfacing a constraint
     * name to someone appending to a run they thought they had not touched.
     */
    List<EpisodeStep> findByEpisodeIdAndNodeKeyIn(UUID episodeId, List<String> nodeKeys);

    /**
     * Where runs of one assembly version actually fail or stop.
     *
     * <p>Counted in the database rather than in Java, unlike
     * {@code EvidenceAggregator}, and for a reason that has nothing to do with
     * taste: this counts step records, of which one run can produce a dozen,
     * and the set grows with every instrumented run of a long-lived
     * composition. A read that has to load all of them to count them stops
     * working at exactly the point the counting becomes worth doing.
     *
     * <p>The assembly's steps lead and the evidence joins to them, so a step
     * no run ever reached appears with zeroes. That is a finding rather than
     * an absence: "nothing ever got past the third step" is invisible in a
     * list of only the steps something reached.
     *
     * <p>Evidence from a run the caller may not read is not counted. A tally
     * is a read of episodes, and a count that silently includes runs the
     * reader has no clearance for tells them something about those runs.
     *
     * <p>Columns, in order — the caller maps them by position:
     * node key, ordinal, capability ref, capability gap, records, succeeded,
     * failed, abandoned, skipped, reached-only, distinct runs, timed records,
     * mean milliseconds, longest milliseconds.
     */
    @Query(value = """
            SELECT n.node_key,
                   n.ordinal,
                   n.capability_ref,
                   n.capability_gap,
                   count(s.id),
                   count(s.id) FILTER (WHERE s.outcome = 'SUCCEEDED'),
                   count(s.id) FILTER (WHERE s.outcome = 'FAILED'),
                   count(s.id) FILTER (WHERE s.outcome = 'ABANDONED'),
                   count(s.id) FILTER (WHERE s.outcome = 'SKIPPED'),
                   count(s.id) FILTER (WHERE s.outcome = 'REACHED'),
                   count(DISTINCT s.episode_id),
                   count(s.id) FILTER (
                       WHERE s.entered_at IS NOT NULL AND s.exited_at IS NOT NULL),
                   CAST(avg(EXTRACT(EPOCH FROM (s.exited_at - s.entered_at)) * 1000)
                        AS numeric(18, 0)),
                   CAST(max(EXTRACT(EPOCH FROM (s.exited_at - s.entered_at)) * 1000)
                        AS bigint)
            FROM assembly_node n
            LEFT JOIN episode_step s
                   ON s.assembly_version_id = n.assembly_version_id
                  AND s.node_key = n.node_key
                  AND EXISTS (SELECT 1 FROM episode e
                              WHERE e.id = s.episode_id
                                AND e.classification
                                    = ANY(CAST(:classifications AS text[])))
            WHERE n.assembly_version_id = :assemblyVersionId
            GROUP BY n.node_key, n.ordinal, n.capability_ref, n.capability_gap
            ORDER BY n.ordinal
            """, nativeQuery = true)
    List<Object[]> tallyByStep(@Param("assemblyVersionId") UUID assemblyVersionId,
                               @Param("classifications") String[] classifications);

    /**
     * Step records naming a step the current derivation no longer has.
     *
     * <p>There is no foreign key into {@code assembly_node} — those rows are a
     * derivation of the canonical EAL and are replaced wholesale whenever a
     * version is validated, and evidence must not be able to veto that (V046).
     * The consequence is that a step renamed or dropped from a not-yet-
     * confirmed assembly leaves evidence the tally above cannot place. Saying
     * so out loud is the alternative to losing it silently.
     */
    @Query(value = """
            SELECT s.node_key, count(s.id)
            FROM episode_step s
            WHERE s.assembly_version_id = :assemblyVersionId
              AND EXISTS (SELECT 1 FROM episode e
                          WHERE e.id = s.episode_id
                            AND e.classification = ANY(CAST(:classifications AS text[])))
              AND NOT EXISTS (
                  SELECT 1 FROM assembly_node n
                  WHERE n.assembly_version_id = s.assembly_version_id
                    AND n.node_key = s.node_key)
            GROUP BY s.node_key
            ORDER BY s.node_key
            """, nativeQuery = true)
    List<Object[]> unplaceableSteps(@Param("assemblyVersionId") UUID assemblyVersionId,
                                    @Param("classifications") String[] classifications);

    /**
     * How many runs of this version were recorded, and how many of them said
     * anything about their steps.
     *
     * <p>The second number is what keeps the tally honest. Three instrumented
     * runs out of three hundred is a tally of three, and a reader who cannot
     * see that will read it as a statement about the experience.
     */
    @Query(value = """
            SELECT count(*),
                   count(*) FILTER (WHERE EXISTS (
                       SELECT 1 FROM episode_step s WHERE s.episode_id = e.id))
            FROM episode e
            WHERE e.assembly_version_id = :assemblyVersionId
              AND e.classification = ANY(CAST(:classifications AS text[]))
            """, nativeQuery = true)
    List<Object[]> episodeCoverage(@Param("assemblyVersionId") UUID assemblyVersionId,
                                   @Param("classifications") String[] classifications);
}
