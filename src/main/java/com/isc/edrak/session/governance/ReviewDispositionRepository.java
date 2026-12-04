package com.isc.edrak.session.governance;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ReviewDispositionRepository extends JpaRepository<ReviewDisposition, UUID> {
    Optional<ReviewDisposition> findByObjectTypeAndObjectIdAndVersionAndClearedAtIsNull(String objectType, UUID objectId, Long version);
    List<ReviewDisposition> findByObjectTypeAndObjectIdAndClearedAtIsNull(String objectType, UUID objectId);
    List<ReviewDisposition> findByClearedAtIsNullOrderByDecidedAtDesc();
    Optional<ReviewDisposition> findFirstByPublicIdAndClearedAtIsNullOrderByDecidedAtDesc(String publicId);
}
