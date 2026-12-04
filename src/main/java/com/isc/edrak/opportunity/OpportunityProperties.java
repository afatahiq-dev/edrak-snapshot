package com.isc.edrak.opportunity;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * From demand to business (BAIP-001 §12A; ADR-057).
 *
 * @param minExperts    D-10: experts, from separate sealed directed sessions, a demanded experience needs to be a
 *                      candidate ({@code EDRAK_OPPORTUNITY_MIN_EXPERTS}, default 2). Configuration, not governed:
 *                      the owner will later have an authority in the enterprise confirm it
 * @param matchMinScore the similarity at or above which a demanded experience is the same demand as one already
 *                      captured, in another domain or the same one, and folds into its opportunity
 *                      ({@code EDRAK_OPPORTUNITY_MATCH_MIN_SCORE}, default 0.8)
 * @param addressedTo   the agent opportunities are offered to: Labeeb, the builder
 *                      ({@code edrak.console.builder-agent}, default {@code labeeb})
 * @param minCustomers  ADR-072: the other path to the demand check — distinct persons Labeeb observed with a confirmed
 *                      pain related to the experience ({@code EDRAK_OPPORTUNITY_MIN_CUSTOMERS}, default 3, ordered by
 *                      the owner on 17 October 2026). Configuration, not governed: the owner may change it
 */
@ConfigurationProperties(prefix = "edrak.opportunity")
public record OpportunityProperties(Integer minExperts, Double matchMinScore, String addressedTo,
                                    Integer minCustomers) {

    public OpportunityProperties {
        minExperts = minExperts == null || minExperts < 1 ? 2 : minExperts;
        minCustomers = minCustomers == null || minCustomers < 1 ? 3 : minCustomers;
        matchMinScore = matchMinScore == null || matchMinScore <= 0 || matchMinScore > 1 ? 0.8 : matchMinScore;
        addressedTo = addressedTo == null || addressedTo.isBlank() ? "labeeb" : addressedTo.trim();
    }
}
