package com.isc.edrak.knowledge;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface KnowledgeEntryRepository extends JpaRepository<KnowledgeEntry, UUID> {

    Optional<KnowledgeEntry> findByPublicId(String publicId);

    /** Locks the entry row, so a withdrawal and a decision of the same knowledge serialise (ADR-081). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select e from KnowledgeEntry e where e.id = :id")
    Optional<KnowledgeEntry> lockById(@Param("id") UUID id);
}
