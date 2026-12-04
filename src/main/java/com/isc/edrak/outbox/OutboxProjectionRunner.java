package com.isc.edrak.outbox;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Drains the outbox into the projections (specification section 18).
 *
 * <p>Always available, whether or not the scheduled trigger is switched on, so
 * that an operator can drain on demand and tests can drain deterministically
 * rather than waiting on a timer.
 *
 * <p>Projection lag is published as a metric because section 25 sets a p95
 * target of 10 seconds on it, and a target nobody can measure is a wish.
 */
@Service
public class OutboxProjectionRunner {

    private static final Logger log = LoggerFactory.getLogger(OutboxProjectionRunner.class);
    private static final int BATCH_SIZE = 100;

    /** A ceiling on one {@link #drainPending()} call: 20 batches, 2,000 events. */
    private static final int MAXIMUM_BATCHES = 20;

    private final OutboxEventRepository outboxRepository;
    private final OutboxEventHandler eventHandler;
    private final Clock clock;
    private final MeterRegistry meterRegistry;
    private final AtomicLong pendingGauge = new AtomicLong();
    private final AtomicLong lagSecondsGauge = new AtomicLong();
    private final AtomicLong parkedGauge = new AtomicLong();

    public OutboxProjectionRunner(OutboxEventRepository outboxRepository,
                                  OutboxEventHandler eventHandler,
                                  MeterRegistry meterRegistry,
                                  Clock clock) {
        this.outboxRepository = outboxRepository;
        this.eventHandler = eventHandler;
        this.clock = clock;
        this.meterRegistry = meterRegistry;
        meterRegistry.gauge("edrak.projection.pending.events", pendingGauge, AtomicLong::get);
        meterRegistry.gauge("edrak.projection.lag.seconds", lagSecondsGauge, AtomicLong::get);
        // Parked events are still pending and still lag; this says how many of
        // them nothing will retry until someone looks.
        meterRegistry.gauge("edrak.projection.parked.events", parkedGauge, AtomicLong::get);
    }

    /** One scheduled pass. Survives anything a projection target does to it. */
    public void drain() {
        try {
            drainOnce();
        } catch (RuntimeException exception) {
            log.warn("Projection pass failed; the outbox is unchanged and will be retried.",
                    exception);
        }
        recordLag();
    }

    /**
     * Processes one batch of what is ready now, oldest first: events waiting
     * out a backoff, and parked ones, are left for later.
     *
     * @return how many events were published
     */
    public int drainOnce() {
        var pending = outboxRepository.findReady(clock.instant(),
                org.springframework.data.domain.PageRequest.of(0, BATCH_SIZE));
        var published = 0;
        for (var event : pending) {
            if (eventHandler.handle(event.getId())) {
                published++;
            }
        }
        recordLag();
        return published;
    }

    /**
     * Attempts every pending event once, oldest first, paging forward.
     *
     * <p>Unlike {@link #drainOnce()} this reaches the end of the queue: it
     * carries a cursor, so an event that fails does not hide the events behind
     * it. Failures stay pending with their reason recorded, exactly as section
     * 19 requires — the difference is only that they no longer block the tail.
     *
     * @return how many events were published
     */
    public int drainPending() {
        var published = 0;
        var after = Long.MIN_VALUE;
        for (var batch = 0; batch < MAXIMUM_BATCHES; batch++) {
            var pending = outboxRepository
                    .findByPublishedAtIsNullAndParkedAtIsNullAndSequenceNoGreaterThanOrderBySequenceNoAsc(
                            after, Limit.of(BATCH_SIZE));
            if (pending.isEmpty()) {
                recordLag();
                return published;
            }
            for (var event : pending) {
                if (eventHandler.handle(event.getId())) {
                    published++;
                }
                after = event.getSequenceNo();
            }
        }
        recordLag();
        log.warn("Stopped draining after {} batches with events still pending; "
                + "the queue is longer than one drain should silently absorb.", MAXIMUM_BATCHES);
        return published;
    }

    private void recordLag() {
        pendingGauge.set(outboxRepository.countByPublishedAtIsNull());
        parkedGauge.set(outboxRepository.countByPublishedAtIsNullAndParkedAtIsNotNull());
        lagSecondsGauge.set(outboxRepository.oldestPendingOccurredAt()
                .map(oldest -> Duration.between(oldest, clock.instant()).toSeconds())
                .orElse(0L));
    }

    /**
     * The registry these gauges are published to.
     *
     * <p>Exposed so a readiness check can assert that section 25's "projection
     * lag ... exposed as a metric" is actually true, rather than true when it
     * was written.
     */
    public MeterRegistry meterRegistry() {
        return meterRegistry;
    }
}
