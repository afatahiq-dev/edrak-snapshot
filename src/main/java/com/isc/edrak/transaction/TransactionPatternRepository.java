package com.isc.edrak.transaction;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface TransactionPatternRepository extends JpaRepository<TransactionPattern, UUID> {

    Optional<TransactionPattern> findByPublicId(String publicId);

    /** The live pattern holding this identity: the first domain and the name in its normal form. */
    @Query("select p from TransactionPattern p where p.domainCode = :domain and p.normalizedName = :name "
            + "and p.archivedAt is null")
    Optional<TransactionPattern> findLive(@Param("domain") String domainCode, @Param("name") String normalizedName);
}
