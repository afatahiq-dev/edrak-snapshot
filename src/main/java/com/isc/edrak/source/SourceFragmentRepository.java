package com.isc.edrak.source;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SourceFragmentRepository extends JpaRepository<SourceFragment, UUID> {

    List<SourceFragment> findByArtifactIdOrderByCreatedAtAsc(UUID artifactId);

    Optional<SourceFragment> findByArtifactIdAndLocatorTypeAndLocator(
            UUID artifactId, LocatorType locatorType, String locator);
}
