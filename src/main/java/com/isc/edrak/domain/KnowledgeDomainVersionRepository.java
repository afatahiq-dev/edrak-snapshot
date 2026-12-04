package com.isc.edrak.domain;

import com.isc.edrak.governance.LifecycleState;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Versions of a domain definition. */
public interface KnowledgeDomainVersionRepository
        extends JpaRepository<KnowledgeDomainVersion, UUID> {

    Optional<KnowledgeDomainVersion> findByDomainIdAndState(UUID domainId, LifecycleState state);

    @Query("select v from KnowledgeDomainVersion v join fetch v.domain "
            + "where v.state = com.isc.edrak.governance.LifecycleState.CONFIRMED "
            + "order by v.domain.code")
    List<KnowledgeDomainVersion> findAllConfirmed();

    List<KnowledgeDomainVersion> findByState(LifecycleState state);

    /** Every version with its domain, for reading outside a transaction (the console's waiting list). */
    @Query("select v from KnowledgeDomainVersion v join fetch v.domain")
    List<KnowledgeDomainVersion> findAllWithDomain();

    @Query("select coalesce(max(v.version), 0) from KnowledgeDomainVersion v "
            + "where v.domain.id = :domainId")
    long highestVersion(@Param("domainId") UUID domainId);
}
