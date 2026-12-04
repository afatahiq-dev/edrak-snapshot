package com.isc.edrak.enrichment.actor;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Collection;

/**
 * A rolling hour of automatic requests. Not thread-safe, and not meant to be:
 * it belongs to the intake actor, which reads and writes it one message at a
 * time. A restart seeds it from the record, so a restart does not reset the
 * allowance.
 */
public final class RateWindow {

    static final Duration HOUR = Duration.ofHours(1);

    private final int perHour;
    private final Clock clock;
    private final ArrayDeque<Instant> taken = new ArrayDeque<>();

    public RateWindow(int perHour, Clock clock) {
        this.perHour = perHour;
        this.clock = clock;
    }

    /** Takes one from the allowance if any is left in the last hour. */
    public boolean tryTake() {
        var now = clock.instant();
        expire(now);
        if (taken.size() >= perHour) {
            return false;
        }
        taken.addLast(now);
        return true;
    }

    /** Whether one more could be taken now, without taking it. */
    public boolean hasRoom() {
        expire(clock.instant());
        return taken.size() < perHour;
    }

    /** What the record says was taken in the last hour, before this process started. */
    public void seed(Collection<Instant> earlier) {
        var now = clock.instant();
        earlier.stream().sorted().forEach(taken::addLast);
        expire(now);
    }

    public int used() {
        expire(clock.instant());
        return taken.size();
    }

    public int perHour() {
        return perHour;
    }

    private void expire(Instant now) {
        var since = now.minus(HOUR);
        while (!taken.isEmpty() && !taken.peekFirst().isAfter(since)) {
            taken.removeFirst();
        }
    }
}
