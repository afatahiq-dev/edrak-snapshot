package com.isc.edrak.opportunity;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The sweep (ADR-076): the candidate rule applied again on a timer, so nothing
 * that should have woken it — an event missed across a restart, a pain whose
 * settling time ran out with no event at all — leaves a pain or an experience
 * waiting. Each run is one evaluation on the evaluator's actor, coalesced with
 * any already asked for, and carries forward at most the cap of pains.
 *
 * <p>On by default ({@code EDRAK_OPPORTUNITY_SWEEP_ENABLED}): it only proposes
 * — a candidate, a draft, a negotiation — and confirms nothing. Separate from
 * the act, as the negotiation's expiry timer is, so a test runs the act
 * without a timer racing it.
 */
@Component
@ConditionalOnProperty(prefix = "edrak.opportunity.sweep", name = "enabled", havingValue = "true",
        matchIfMissing = true)
public class ScheduledOpportunitySweep {

    private final OpportunityEvaluator evaluator;

    public ScheduledOpportunitySweep(OpportunityEvaluator evaluator) {
        this.evaluator = evaluator;
    }

    @Scheduled(fixedDelayString = "${edrak.opportunity.sweep.interval:PT1H}",
            initialDelayString = "${edrak.opportunity.sweep.initial-delay:PT5M}")
    void run() {
        evaluator.request("sweep");
    }
}
