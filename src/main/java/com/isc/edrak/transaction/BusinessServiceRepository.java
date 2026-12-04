package com.isc.edrak.transaction;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface BusinessServiceRepository extends JpaRepository<BusinessService, UUID> {

    Optional<BusinessService> findByPublicId(String publicId);

    /** The live service holding this identity: the domain and the name in its normal form. */
    @Query("select s from BusinessService s where s.domainCode = :domain and s.normalizedName = :name "
            + "and s.archivedAt is null")
    Optional<BusinessService> findLive(@Param("domain") String domainCode, @Param("name") String normalizedName);
}
