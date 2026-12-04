package com.isc.edrak.opportunity;

import com.isc.edrak.experience.ExperienceRecallService;
import com.isc.edrak.experience.SimilarExperienceQuery;
import com.isc.edrak.security.CallerIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/**
 * Across domains (BAIP-001 §12A.3; ADR-057): a demanded experience matched
 * against the whole repository with the existing similarity search
 * ({@code find_similar_experiences}, working memory included). A match that is
 * itself a demand already captured, in another domain or this one, at or above
 * {@code EDRAK_OPPORTUNITY_MATCH_MIN_SCORE}, is the same demand: it folds into
 * the same opportunity with wider demand signals, not a duplicate.
 *
 * <p>Without the semantic index the search scores on lexical factors only, as
 * it does for every caller; nothing here is weaker than the tool agents use.
 */
@Component
public class DemandMatcher {

    private static final Logger log = LoggerFactory.getLogger(DemandMatcher.class);
    private static final int LIMIT = 20;

    private final ExperienceRecallService recall;

    public DemandMatcher(ExperienceRecallService recall) {
        this.recall = recall;
    }

    /** The demanded experiences among {@code demanded} that are the same demand as {@code v}. */
    public List<String> matches(OpportunityEvidence.Version v, Set<String> demanded, double minScore) {
        if (demanded.size() < 2) {
            return List.of();
        }
        var question = (v.name() == null ? "" : v.name()) + ". " + (v.intent() == null ? "" : v.intent());
        try {
            return recall.findSimilar(new SimilarExperienceQuery(question, null, List.of(), List.of(), List.of(),
                            List.of(), LIMIT, true), CallerIdentity.system("edrakqi-opportunity")).stream()
                    .filter(s -> s.score() >= minScore)
                    .map(ExperienceRecallService.SimilarExperience::canonicalPublicId)
                    .filter(ref -> !ref.equals(v.publicId()) && demanded.contains(ref))
                    .distinct().toList();
        } catch (RuntimeException unavailable) {
            log.info("Demand for {} was not matched across the repository this time: {}", v.publicId(),
                    unavailable.getMessage());
            return List.of();
        }
    }
}
