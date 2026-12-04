package com.isc.edrak.component;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface ComponentRepository extends JpaRepository<Component, UUID> {

    Optional<Component> findByPublicId(String publicId);

    /** The live component holding this identity: the domain and the name in its normal form. */
    @Query("select c from Component c where c.domainCode = :domain and c.normalizedName = :name and c.archivedAt is null")
    Optional<Component> findLive(@Param("domain") String domainCode, @Param("name") String normalizedName);
}
