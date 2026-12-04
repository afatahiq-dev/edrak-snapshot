package com.isc.edrak.outbox;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * How long a failing projection is retried before it is set aside.
 *
 * <p>A failure waits {@code initialBackoff} before the next scheduled attempt,
 * doubling each time up to {@code maxBackoff}. After {@code maxAttempts}
 * failures the event is parked: still unpublished, still counted as lag, no
 * longer retried until a validator puts it back. With the defaults that is ten
 * attempts over roughly forty minutes, long enough to ride out a store restart
 * and short enough that a poison event is noticed the same day.
 *
 * @param maxAttempts    failures before an event is parked; at least 1
 * @param initialBackoff the wait after the first failure
 * @param maxBackoff     the longest wait between attempts
 */
@ConfigurationProperties(prefix = "edrak.projection.retry")
public record OutboxRetryProperties(Integer maxAttempts, Duration initialBackoff, Duration maxBackoff) {

    public OutboxRetryProperties {
        maxAttempts = maxAttempts == null || maxAttempts < 1 ? 10 : maxAttempts;
        initialBackoff = initialBackoff == null || initialBackoff.isNegative() || initialBackoff.isZero()
                ? Duration.ofSeconds(2) : initialBackoff;
        maxBackoff = maxBackoff == null || maxBackoff.compareTo(initialBackoff) < 0
                ? max(initialBackoff, Duration.ofMinutes(15)) : maxBackoff;
    }

    /** The wait after the given number of failures (1 for the first). */
    public Duration backoffAfter(int failures) {
        var wait = initialBackoff;
        for (var i = 1; i < failures && wait.compareTo(maxBackoff) < 0; i++) {
            wait = wait.multipliedBy(2);
        }
        return wait.compareTo(maxBackoff) > 0 ? maxBackoff : wait;
    }

    private static Duration max(Duration a, Duration b) {
        return a.compareTo(b) >= 0 ? a : b;
    }
}
