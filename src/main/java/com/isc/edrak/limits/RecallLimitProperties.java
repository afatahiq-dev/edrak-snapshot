package com.isc.edrak.limits;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * The per-credential rate of recall (threat-model gap 6; decisions §1: peak
 * 10 recalls a second, per agent, with a burst of 20).
 *
 * @param enabled          off, and recall is unthrottled — the test profile's
 *                         default, so the suite is not shaped by a limit it is
 *                         not testing
 * @param permitsPerSecond the sustained rate one credential subject may recall at
 * @param burst            how many permits a quiet subject can bank
 * @param askTimeout       how long a request waits for its subject's bucket
 *                         before recall proceeds anyway: a limiter that cannot
 *                         answer must not become the outage
 * @param idleStop         how long a subject's bucket outlives its last recall
 */
@ConfigurationProperties(prefix = "edrak.limits.recall")
public record RecallLimitProperties(Boolean enabled, Double permitsPerSecond, Integer burst,
                                    Duration askTimeout, Duration idleStop) {

    public RecallLimitProperties {
        enabled = enabled == null || enabled;
        permitsPerSecond = permitsPerSecond == null || permitsPerSecond <= 0 ? 10.0 : permitsPerSecond;
        burst = burst == null || burst < 1 ? 20 : burst;
        askTimeout = askTimeout == null ? Duration.ofMillis(250) : askTimeout;
        idleStop = idleStop == null ? Duration.ofMinutes(10) : idleStop;
    }
}
