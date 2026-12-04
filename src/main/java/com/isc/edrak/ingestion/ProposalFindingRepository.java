package com.isc.edrak.ingestion;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ProposalFindingRepository extends JpaRepository<ProposalFinding, UUID> {

    List<ProposalFinding> findByProposalIdOrderByDetectedAtAsc(UUID proposalId);
}
