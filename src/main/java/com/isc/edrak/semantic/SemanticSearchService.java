package com.isc.edrak.semantic;

import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.knowledge.KnowledgeVersion;
import com.isc.edrak.knowledge.KnowledgeVersionRepository;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

/**
 * Semantic candidate generation (specification section 9.4).
 *
 * <p>The sequence is the whole point, and it is the same one the Recall Engine
 * of section 11 will follow at M4:
 *
 * <ol>
 *   <li>Qdrant returns candidate canonical IDs, filtered inside the index by
 *       lifecycle, classification and domain.</li>
 *   <li>Each canonical record is fetched from PostgreSQL.</li>
 *   <li>Governance, security and temporal gates are applied to the canonical
 *       record — not to the payload copy.</li>
 * </ol>
 *
 * <p>Step 3 is not redundant with step 1. The payload is a projection and can be
 * stale; the canonical record cannot. If a claim was superseded a second ago,
 * the index may still nominate it, and this is where that is caught. Similarity
 * discovers candidates and never decides what a caller may see (section 2).
 */
@Service
public class SemanticSearchService {

    private final SemanticIndex index;
    private final EmbeddingModel embeddingModel;
    private final KnowledgeVersionRepository versionRepository;
    private final QdrantProperties properties;
    private final Clock clock;

    public SemanticSearchService(SemanticIndex index,
                                 EmbeddingModel embeddingModel,
                                 KnowledgeVersionRepository versionRepository,
                                 QdrantProperties properties,
                                 Clock clock) {
        this.index = index;
        this.embeddingModel = embeddingModel;
        this.versionRepository = versionRepository;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * @param query   natural-language question
     * @param domains optional domain restriction
     * @param limit   maximum candidates, defaulting to the configured top-k
     */
    @Transactional(readOnly = true)
    public List<SemanticResult> search(String query, List<String> domains, Integer limit,
                                       CallerIdentity caller) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        var today = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
        var filter = new SemanticSearchFilter(
                List.of(com.isc.edrak.governance.LifecycleState.CONFIRMED),
                caller.clearance(),
                domains == null ? List.of() : domains,
                today);

        var candidates = index.search(
                embeddingModel.embedQuery(query),
                filter,
                limit == null || limit <= 0 ? properties.searchLimit() : limit);

        var results = new ArrayList<SemanticResult>(candidates.size());
        for (var candidate : candidates) {
            var current = versionRepository.findByEntryIdAndState(
                    candidate.canonicalObjectId(),
                    com.isc.edrak.governance.LifecycleState.CONFIRMED);
            if (current.isEmpty()) {
                // The index nominated something canonical memory no longer
                // confirms: projection lag, and the canonical record wins.
                continue;
            }
            var version = current.get();
            if (!caller.mayRead(version.getClassification()) || !version.isEffectiveOn(today)) {
                continue;
            }
            results.add(toResult(version, candidate.score()));
        }
        return results;
    }

    private SemanticResult toResult(KnowledgeVersion version, double score) {
        return new SemanticResult(
                version.getEntry().getId().toString(),
                version.getEntry().getPublicId(),
                version.getVersion(),
                version.getTitle(),
                version.getState().name(),
                version.getAuthorityLevel(),
                version.getDomainCodes(),
                version.getClassification().name(),
                version.getContentHash(),
                score);
    }

    /**
     * A grounded candidate: canonical identity and version, resolved from
     * PostgreSQL, with the similarity that surfaced it.
     *
     * <p>Section 16.2 requires the canonical ID and version on every
     * knowledge-bearing response, and section 25 puts that at 100%. The score is
     * reported for transparency and carries no authority.
     */
    public record SemanticResult(
            String canonicalObjectId,
            String canonicalPublicId,
            long version,
            String title,
            String state,
            int authorityLevel,
            List<String> domainCodes,
            String classification,
            String contentHash,
            double score) {
    }
}
