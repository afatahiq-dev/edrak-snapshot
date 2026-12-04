package com.isc.edrak.solution;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface SolutionRepository extends JpaRepository<Solution, UUID> {

    Optional<Solution> findByPublicId(String publicId);

    /** The live solution holding this identity: the pain and the title in its normal form. */
    @Query("select s from Solution s where s.painRef = :pain and s.normalizedTitle = :title and s.archivedAt is null")
    Optional<Solution> findLive(@Param("pain") String painRef, @Param("title") String normalizedTitle);
}
