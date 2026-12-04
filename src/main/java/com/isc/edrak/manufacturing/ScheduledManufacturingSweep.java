package com.isc.edrak.manufacturing;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The manufacturing engine's timer (ADR-093): every confirmed experience not yet handed over is walked again, so
 * nothing that should have woken the engine — an event missed across a restart, a task that has waited long enough to
 * be raised again — leaves an experience standing still. Separate from the engine, as the opportunity sweep is, so a
 * test walks one experience without a timer racing it.
 *
 * <p>On by default ({@code EDRAK_MANUFACTURING_ENABLED}): it drafts and asks, and confirms nothing.
 */
@Component
@ConditionalOnProperty(prefix = "edrak.manufacturing.sweep", name = "enabled", havingValue = "true",
        matchIfMissing = true)
public class ScheduledManufacturingSweep {

    private final ManufacturingEngineTrigger trigger;
    private final ManufacturingProperties properties;

    public ScheduledManufacturingSweep(ManufacturingEngineTrigger trigger, ManufacturingProperties properties) {
        this.trigger = trigger;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${edrak.manufacturing.interval:PT1H}",
            initialDelayString = "${edrak.manufacturing.initial-delay:PT5M}")
    void run() {
        if (properties.on()) {
            trigger.requestSweep("scheduled sweep");
        }
    }
}
