package com.isc.edrak.negotiation;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The timer that moves negotiations nobody else moves (fix 4, ADR-074):
 * first it goes on without the parties no session heard within the wait
 * ({@link NegotiationService#goOnWithoutTheAbsent}), then it expires the ones
 * nobody moved at all. Separate from the acts, as the wind-down's timer is, so
 * a test runs the acts without a timer racing it.
 */
@Component
@ConditionalOnProperty(prefix = "edrak.negotiation.expiry", name = "enabled", havingValue = "true",
        matchIfMissing = true)
public class ScheduledNegotiationExpiry {

    private final NegotiationService service;

    public ScheduledNegotiationExpiry(NegotiationService service) {
        this.service = service;
    }

    @Scheduled(fixedDelayString = "${edrak.negotiation.expiry.interval:PT1H}",
            initialDelayString = "${edrak.negotiation.expiry.initial-delay:PT10M}")
    void run() {
        service.goOnWithoutTheAbsent();
        service.expireStale();
    }
}
