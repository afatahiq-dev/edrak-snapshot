package com.isc.edrak.session.winddown;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The timer that drives the wind-down (ADR-067). Separate from the run, as the
 * outbox drain is, so switching the schedule off leaves the run available to a
 * person (the admin route's dry run) and to tests without a timer racing them.
 * Several instances may each hold this timer: the run's advisory lock lets one
 * of them work and the others say so.
 */
@Component
@ConditionalOnProperty(prefix = "edrak.session.wind-down", name = "enabled", havingValue = "true", matchIfMissing = true)
public class ScheduledSessionWindDown {

    private final SessionWindDown windDown;

    public ScheduledSessionWindDown(SessionWindDown windDown) {
        this.windDown = windDown;
    }

    @Scheduled(fixedDelayString = "${edrak.session.wind-down.interval:PT1H}",
            initialDelayString = "${edrak.session.wind-down.initial-delay:PT5M}")
    void run() {
        windDown.run("schedule");
    }
}
