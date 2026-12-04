package com.isc.edrak.graph;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings for {@link ProjectionConsistencyMonitor}.
 *
 * <p>Disabled in the test profile, where a scheduled consistency check would
 * race the fixtures it is counting and report drift that a passing test then
 * has to explain away.
 *
 * @param enabledValue null means on; the monitor is a production control and
 *                     defaulting it off would make it something someone has to
 *                     remember to switch on
 */
@ConfigurationProperties(prefix = "edrak.projection.monitor")
public record ProjectionMonitorProperties(Boolean enabledValue) {

    public boolean enabled() {
        return enabledValue == null || enabledValue;
    }
}
