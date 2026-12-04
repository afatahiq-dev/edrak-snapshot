package com.isc.edrak.enrichment;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface EnrichmentSuggestionRepository extends JpaRepository<EnrichmentSuggestion, UUID> {

    List<EnrichmentSuggestion> findByRequestIdOrderByObjectKindAscPositionAsc(UUID requestId);
}
