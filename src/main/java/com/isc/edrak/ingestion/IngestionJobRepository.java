package com.isc.edrak.ingestion;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface IngestionJobRepository extends JpaRepository<IngestionJob, UUID> {

    /*
     * open-in-view is off, so anything a caller reads after the transaction
     * closes must be fetched inside it. Every response built from a job names
     * the source artifact's public id and its SHA-256 — that is the whole point
     * of an ingestion record, since the artifact is the evidence the extraction
     * is grounded in — so the artifact is part of every read path here rather
     * than a lazy proxy that fails at serialisation time.
     */

    @EntityGraph(attributePaths = "sourceArtifact")
    Optional<IngestionJob> findByPublicId(String publicId);

    /**
     * The most recent uploads, newest first.
     *
     * <p>Bounded by the method name rather than by a caller-supplied limit: this
     * feeds an operator view, and an unbounded list over a table that grows with
     * every upload is a slow page today and an incident later. A pilot that
     * outgrows fifty visible jobs wants filters, not a longer list.
     */
    @EntityGraph(attributePaths = "sourceArtifact")
    List<IngestionJob> findTop50ByOrderByCreatedAtDesc();

    /** Jobs by state, for the {@code edrak.ingestion.jobs} gauge. */
    @Query("select j.state as state, count(j) as count from IngestionJob j group by j.state")
    List<StateCount> countByState();

    /**
     * Queued jobs that have made no progress since {@code idleBefore}: the ones
     * a restart, or a hand-off that failed after the record was written, left
     * without an actor. The sweep re-queues them; a job whose actor is alive
     * is refused by the supervisor, so a false positive costs nothing.
     */
    @Query("""
            select j from IngestionJob j
            where j.mode = com.isc.edrak.ingestion.IngestionMode.ASYNC
              and j.state not in (com.isc.edrak.ingestion.IngestionState.COMPLETED,
                                  com.isc.edrak.ingestion.IngestionState.FAILED,
                                  com.isc.edrak.ingestion.IngestionState.QUARANTINED)
              and j.updatedAt < :idleBefore
            order by j.updatedAt asc""")
    List<IngestionJob> findOpenAsyncJobsIdleSince(@Param("idleBefore") Instant idleBefore);

    interface StateCount {
        IngestionState getState();

        long getCount();
    }
}
