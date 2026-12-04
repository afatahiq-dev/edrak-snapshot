package com.isc.edrak.provenance;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The judging pass on a timer (ADR-036 amendment 2): a quote whose
 * conversation is over is judged within the hour, without anyone having to
 * remember to ask. On by default ({@code EDRAK_PROVENANCE_JUDGING_ENABLED}): it
 * binds what a sealed transcript holds and writes reasons on the rest, and
 * never changes an object or a confirmation. Separate from the act, as the
 * other sweeps are, so a test runs the act without a timer racing it.
 */
@Component
@ConditionalOnProperty(prefix = "edrak.provenance.judging", name = "enabled", havingValue = "true",
        matchIfMissing = true)
public class ScheduledCitationJudging {

    private static final Logger log = LoggerFactory.getLogger(ScheduledCitationJudging.class);

    private final CitationJudge judge;

    public ScheduledCitationJudging(CitationJudge judge) {
        this.judge = judge;
    }

    @Scheduled(fixedDelayString = "${edrak.provenance.judging.interval:PT1H}",
            initialDelayString = "${edrak.provenance.judging.initial-delay:PT10M}")
    void run() {
        try {
            judge.judgeOnSchedule();
        } catch (RuntimeException failed) {
            // A failed pass leaves every quote as it was; the next one tries again.
            log.warn("The citation judging pass failed; it runs again on the next tick.", failed);
        }
    }
}
