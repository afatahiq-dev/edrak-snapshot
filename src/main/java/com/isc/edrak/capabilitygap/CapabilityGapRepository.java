package com.isc.edrak.capabilitygap;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CapabilityGapRepository extends JpaRepository<CapabilityGap, UUID> {

    Optional<CapabilityGap> findByPublicId(String publicId);

    Optional<CapabilityGap> findByExperienceIdAndStepKey(UUID experienceId, String stepKey);

    List<CapabilityGap> findByExperienceIdOrderByCreatedAtAsc(UUID experienceId);

    List<CapabilityGap> findByStateOrderByCreatedAtAsc(CapabilityGap.State state);

    List<CapabilityGap> findAllByOrderByCreatedAtAsc();
}
