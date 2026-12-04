package com.isc.edrak.observability;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.util.function.Supplier;

/**
 * Timers for the section 25 latency targets.
 *
 * <p>Percentiles are published, not just counts and means. A mean latency
 * cannot show whether a p95 target is met, and section 25 states both of its
 * latency targets as p95 — a build reporting a healthy average while one call
 * in twenty takes four seconds has met nothing.
 *
 * <p>The service-level rule is measured rather than the HTTP one. An HTTP timer
 * includes serialisation and the servlet stack, which are real costs but not
 * the thing section 25 is about, and it misses every call that arrives over
 * MCP.
 */
@Component
public class LatencyMetrics {

    public static final String CANONICAL_READ = "edrak.canonical.read";
    public static final String HYBRID_RECALL = "edrak.recall.hybrid";

    private final Timer canonicalRead;
    private final Timer hybridRecall;

    public LatencyMetrics(MeterRegistry registry) {
        this.canonicalRead = timer(registry, CANONICAL_READ,
                "Canonical object read, against the section 25 p95 target of 500 ms.");
        this.hybridRecall = timer(registry, HYBRID_RECALL,
                "Governed hybrid recall, against the section 25 p95 target of 3 s.");
    }

    private static Timer timer(MeterRegistry registry, String name, String description) {
        return Timer.builder(name)
                .description(description)
                .publishPercentiles(0.5, 0.95, 0.99)
                .publishPercentileHistogram()
                .register(registry);
    }

    public <T> T timeCanonicalRead(Supplier<T> read) {
        return canonicalRead.record(read);
    }

    public <T> T timeRecall(Supplier<T> recall) {
        return hybridRecall.record(recall);
    }

    /** The recorded p95, for a readiness check that has to assert on it. */
    public java.time.Duration percentile95(String meter) {
        var timer = CANONICAL_READ.equals(meter) ? canonicalRead : hybridRecall;
        var snapshot = timer.takeSnapshot();
        for (var value : snapshot.percentileValues()) {
            if (Math.abs(value.percentile() - 0.95) < 0.0001) {
                return java.time.Duration.ofNanos(
                        (long) value.value(java.util.concurrent.TimeUnit.NANOSECONDS));
            }
        }
        return java.time.Duration.ZERO;
    }

    public long count(String meter) {
        return (CANONICAL_READ.equals(meter) ? canonicalRead : hybridRecall).count();
    }
}
