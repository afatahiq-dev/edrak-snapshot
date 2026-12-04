package com.isc.edrak.session.winddown;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * How idle sessions wind down (ADR-067, owner decision 16 October 2026).
 *
 * @param enabled             the schedule runs; on unless set false. Off, nothing runs on a timer, and a person can
 *                            still ask for a dry run from the admin route
 * @param dryRun              the schedule plans, logs and audits what it would do, and changes nothing
 * @param interval            time between runs (fixed delay); the alert fires after twice this without a run
 * @param initialDelay        time after start-up before the first run
 * @param idleAfter           an ACTIVE relationship session with no conversation for this long is SUSPENDED, reason
 *                            {@code idle}. Seven days: the longest human return on production is 4.6 days
 * @param suspendedExpiry     a SUSPENDED session past this is closed through the ordinary close path. Null means the
 *                            retention policy's suspended-session window (ARP-001 §13, {@code edrak.retention.
 *                            suspended-session-days}, 14 days)
 * @param maxSuspendPerRun    the most suspensions one run makes, the longest idle first
 * @param maxClosePerRun      the most closures one run makes, those with no testimony (CLOSED) before those with
 *                            testimony (CLOSING, awaiting a validator's seal)
 * @param maxClosingPerDay    the most sessions the wind-down sends to CLOSING in any 24 hours, so a backlog reaches
 *                            the validators spread over days rather than at once
 * @param closingExpiry       a CLOSING session nobody has sealed for this long is CLOSED with the reason "seal lapsed"
 *                            and stays sealable by a person (fix 5); one with nothing a seal could bind is CLOSED at
 *                            once. Thirty days at first: production held 171 CLOSING on 17 October 2026, the oldest
 *                            since September, and none had ever been sealed. Twenty-four hours since 13 November 2026
 *                            (the owner): 528 were CLOSING, Labeeb's sweep was retrying six of them every hour, and an
 *                            agent should learn within a day, not a month, that a conversation is over
 * @param directed            the BAIP-001 directed interview's own thresholds
 */
@ConfigurationProperties(prefix = "edrak.session.wind-down")
public record SessionWindDownProperties(Boolean enabled, Boolean dryRun, Duration interval, Duration initialDelay,
                                        Duration idleAfter, Duration suspendedExpiry, Integer maxSuspendPerRun,
                                        Integer maxClosePerRun, Integer maxClosingPerDay, Duration closingExpiry,
                                        Directed directed) {

    public SessionWindDownProperties {
        enabled = enabled == null || enabled;
        dryRun = dryRun != null && dryRun;
        interval = positive(interval, Duration.ofHours(1));
        initialDelay = initialDelay == null || initialDelay.isNegative() ? Duration.ofMinutes(5) : initialDelay;
        idleAfter = positive(idleAfter, Duration.ofDays(7));
        suspendedExpiry = suspendedExpiry == null || suspendedExpiry.isNegative() || suspendedExpiry.isZero()
                ? null : suspendedExpiry;
        maxSuspendPerRun = maxSuspendPerRun == null || maxSuspendPerRun < 0 ? 100 : maxSuspendPerRun;
        maxClosePerRun = maxClosePerRun == null || maxClosePerRun < 0 ? 50 : maxClosePerRun;
        maxClosingPerDay = maxClosingPerDay == null || maxClosingPerDay < 0 ? 50 : maxClosingPerDay;
        closingExpiry = positive(closingExpiry, Duration.ofHours(24));
        directed = directed == null ? new Directed(null, null) : directed;
    }

    /**
     * @param idleAfter     a BRIEFED or ACTIVE directed interview with no line for this long PAUSES (§10.2), as a
     *                      media gap does; one day, since an interview is one conversation and a media gap of two
     *                      minutes already pauses it
     * @param pausedExpiry  a PAUSED (or CLOSING) interview past this is closed, consent honoured. Null means the
     *                      relationship's suspended expiry
     */
    public record Directed(Duration idleAfter, Duration pausedExpiry) {

        public Directed {
            idleAfter = positive(idleAfter, Duration.ofDays(1));
            pausedExpiry = pausedExpiry == null || pausedExpiry.isNegative() || pausedExpiry.isZero() ? null : pausedExpiry;
        }
    }

    private static Duration positive(Duration given, Duration otherwise) {
        return given == null || given.isNegative() || given.isZero() ? otherwise : given;
    }
}
