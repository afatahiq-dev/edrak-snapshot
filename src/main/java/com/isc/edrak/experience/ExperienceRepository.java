package com.isc.edrak.experience;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface ExperienceRepository extends JpaRepository<Experience, UUID> {

    Optional<Experience> findByPublicId(String publicId);

    /** Experiences are cited by business code in EAL and by agents (section 14). */
    Optional<Experience> findByCode(String code);

    /** Locks the identity row, so a withdrawal and a decision of the same experience serialise (ADR-081). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from Experience e where e.id = :id")
    Optional<Experience> lockById(@Param("id") UUID id);
}
