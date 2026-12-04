package com.isc.edrak.ingestion;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ExtractionProposalRepository extends JpaRepository<ExtractionProposal, UUID> {

    /*
     * open-in-view is off, so the job and the evidence spans are fetched inside
     * the read transaction: a proposal without its grounding is not reviewable.
     */

    @EntityGraph(attributePaths = {"job", "sourceRefs", "sourceRefs.artifact"})
    Optional<ExtractionProposal> findByPublicId(String publicId);

    @EntityGraph(attributePaths = {"job", "sourceRefs", "sourceRefs.artifact"})
    List<ExtractionProposal> findByJobIdOrderByCreatedAtAsc(UUID jobId);

    /**
     * The validation queue (M2 deliverable). Both filters are optional so one
     * query serves "everything waiting" and "everything waiting on my function".
     *
     * <p>The graph includes the evidence, not only the job: the queue is
     * rendered outside the transaction, and a proposal whose grounding cannot
     * be read is not reviewable anyway.
     */
    @EntityGraph(attributePaths = {"job", "sourceRefs", "sourceRefs.artifact"})
    @Query("""
            select p from ExtractionProposal p
            where (:state is null or p.state = :state)
              and (:ownerFunction is null or p.assignedOwnerFunction = :ownerFunction)
            order by p.createdAt asc
            """)
    List<ExtractionProposal> queue(@Param("state") ProposalState state,
                                   @Param("ownerFunction") String ownerFunction);
}
