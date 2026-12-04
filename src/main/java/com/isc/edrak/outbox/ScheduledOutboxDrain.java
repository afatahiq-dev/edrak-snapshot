package com.isc.edrak.outbox;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The timer that drives projection.
 *
 * <p>Separated from the draining logic so that switching the schedule off does
 * not remove the ability to drain: an operator running a rebuild, and a test
 * asserting on a projection, both need to drain on demand without a timer
 * racing them.
 */
@Component
@ConditionalOnProperty(prefix = "edrak.projection", name = "enabled", havingValue = "true",
        matchIfMissing = true)
public class ScheduledOutboxDrain {

    private final OutboxProjectionRunner runner;

    public ScheduledOutboxDrain(OutboxProjectionRunner runner) {
        this.runner = runner;
    }

    @Scheduled(fixedDelayString = "${edrak.projection.poll-interval-ms:1000}")
    void drain() {
        runner.drain();
    }
}
