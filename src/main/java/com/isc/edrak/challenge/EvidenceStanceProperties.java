package com.isc.edrak.challenge;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

/**
 * Whether, and where, a model judges the records a challenge's memory check found related (ADR-102 part B).
 *
 * @param model       {@code EDRAK_EVIDENCE_STANCE_MODEL}, default on: the model's stances are advisory until a person
 *                    with authority over the area validates them, and it is inert without a configured model. Off, only
 *                    rule and person stances are recorded
 * @param areas       {@code EDRAK_EVIDENCE_STANCE_AREAS}, comma-separated area codes: the scoped launch. Empty (the
 *                    default here) is every area; production's compose files default it to {@code food-surplus} when
 *                    it is unset
 * @param mostRecords the most related records one assessment sends to the model (default 5)
 * @param timeout     how long one judgement may take (default PT60S)
 * @param maxTokens   the output ceiling of one judgement (default 1200)
 * @param maxAttempts how many times the sweep asks about one assessment that got no answer (default 3)
 * @param sweepCap    the most assessments one sweep submits (default 50); the interval is
 *                    {@code edrak.evidence-stance.sweep-interval} (default PT15M)
 * @param facetMinShared  ADR-103 E (A-5): the fewest significant words Helix's text must share with a facet to touch it
 *                    (default 2; at least 2 — one shared word is a topic, not a claim about the facet)
 * @param facetMinOverlap ADR-103 E (A-5): the share of the facet's own significant words those must cover (default
 *                    0.25: a quarter of what the facet is about, i.e. 2 of a typical 6–8-word facet, 3 of a 12-word one)
 * @param recallRetries ADR-103 E (A-12): how many times the sweep re-runs a check whose recall failed (default 5)
 */
@ConfigurationProperties(prefix = "edrak.evidence-stance")
public record EvidenceStanceProperties(Boolean model, List<String> areas, Integer mostRecords, Duration timeout,
                                       Integer maxTokens, Integer maxAttempts, Integer sweepCap,
                                       Integer facetMinShared, Double facetMinOverlap, Integer recallRetries) {

    /** The shape before ADR-103 E: the facet threshold and the recall retries at their defaults. */
    public EvidenceStanceProperties(Boolean model, List<String> areas, Integer mostRecords, Duration timeout,
                                    Integer maxTokens, Integer maxAttempts, Integer sweepCap) {
        this(model, areas, mostRecords, timeout, maxTokens, maxAttempts, sweepCap, null, null, null);
    }

    @ConstructorBinding
    public EvidenceStanceProperties {
        facetMinShared = facetMinShared == null || facetMinShared < 2 ? 2 : facetMinShared;
        facetMinOverlap = facetMinOverlap == null || facetMinOverlap.isNaN() || facetMinOverlap <= 0
                ? 0.25 : Math.min(1.0, facetMinOverlap);
        recallRetries = recallRetries == null || recallRetries < 1 ? 5 : recallRetries;
        model = model == null || model;
        areas = areas == null ? List.of() : areas.stream().filter(a -> a != null && !a.isBlank())
                .map(a -> a.strip().toLowerCase(Locale.ROOT)).distinct().toList();
        mostRecords = mostRecords == null || mostRecords < 1 ? 5 : Math.min(mostRecords, 20);
        timeout = timeout == null || timeout.isNegative() || timeout.isZero() ? Duration.ofSeconds(60) : timeout;
        maxTokens = maxTokens == null || maxTokens < 200 ? 1200 : maxTokens;
        maxAttempts = maxAttempts == null || maxAttempts < 1 ? 3 : maxAttempts;
        sweepCap = sweepCap == null || sweepCap < 1 ? 50 : sweepCap;
    }

    /** Whether the model judges in one of {@code areaCodes}: on, and every area or one of these listed. */
    public boolean judgesIn(Collection<String> areaCodes) {
        if (!model) {
            return false;
        }
        if (areas.isEmpty()) {
            return true;
        }
        return areaCodes != null && areaCodes.stream().filter(a -> a != null)
                .anyMatch(a -> areas.contains(a.strip().toLowerCase(Locale.ROOT)));
    }
}
