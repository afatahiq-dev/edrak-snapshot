package com.isc.edrak.acquisition;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AcquisitionRequestRepository extends JpaRepository<AcquisitionRequest, UUID> {

    Optional<AcquisitionRequest> findByPublicId(String publicId);

    Optional<AcquisitionRequest> findByProposedPublicIdAndStateIn(String proposedPublicId, List<AcquisitionState> states);

    /** §6.2 materiality: is this exact gap already asked and unanswered? */
    @Query("""
           select r from AcquisitionRequest r
           where r.forCycle = ?1 and r.checkRule = ?2
             and (?3 is null or r.facetCode = ?3)
             and r.state in (com.isc.edrak.acquisition.AcquisitionState.OPEN,
                             com.isc.edrak.acquisition.AcquisitionState.PROPOSED)
           """)
    List<AcquisitionRequest> liveFor(String forCycle, String checkRule, String facetCode);

    List<AcquisitionRequest> findByForCycleOrderByOpenedAtDesc(String forCycle);

    List<AcquisitionRequest> findByStateInOrderByOpenedAtDesc(List<AcquisitionState> states);

    long countByState(AcquisitionState state);
}
