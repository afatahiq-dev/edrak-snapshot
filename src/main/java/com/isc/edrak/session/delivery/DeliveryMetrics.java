package com.isc.edrak.session.delivery;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** The §16 series the delivery layer owns: delivered by channel, delivery lag, pending, undeliverable. */
@Component
public class DeliveryMetrics {

    private final MeterRegistry registry;
    private final Timer lag;
    private final Counter undeliverable;
    private final Map<String, Integer> pendingBySession = new ConcurrentHashMap<>();

    public DeliveryMetrics(MeterRegistry registry) {
        this.registry = registry;
        // Buckets as well as count/sum: the EdrakDeliveryLagHigh rule and the dashboard read a p95
        // with histogram_quantile, and a summary-only timer answers neither.
        this.lag = Timer.builder("edrak.session.event.delivery.lag")
                .description("From an event's record to its first write to an open stream, not its receipt (ARP-001 §16 event_delivery_lag_ms)")
                .publishPercentileHistogram()
                .register(registry);
        this.undeliverable = Counter.builder("edrak.session.events.undeliverable").description("Events the delivery route could not hand to a session actor").register(registry);
        // Was edrak.session.events.pending until ADR-066. It counts what this
        // JVM's delivery actors hold in memory, so it reset on every restart and
        // knew nothing of the log: on production it read 1 while 7,197
        // interventions sat unacknowledged in the database. The name now belongs
        // to the database count (RelationshipMetrics); this keeps its own meaning
        // under a name that says what it is.
        Gauge.builder("edrak.session.events.untaken", pendingBySession, m -> m.values().stream().mapToInt(Integer::intValue).sum())
                .description("Events written but not yet taken by any sink, held by this instance's delivery actors (in memory; resets on restart)").register(registry);
        // Registered at zero per channel, so the series exist before the first delivery (§16).
        for (var channel : java.util.List.of(McpNotificationSink.CHANNEL, SseSink.CHANNEL)) {
            Counter.builder("edrak.session.events.delivered").tag("channel", channel)
                    .description("Session events written to an open stream, by channel; receipt is an acknowledgement or a resume").register(registry);
        }
    }

    void delivered(String channel, EdrakEvent event) {
        Counter.builder("edrak.session.events.delivered").tag("channel", channel).register(registry).increment();
        try {
            lag.record(Duration.between(Instant.parse(event.createdAt()), Instant.now()));
        } catch (RuntimeException ignored) {
            // A malformed timestamp is not a delivery failure.
        }
    }

    void pending(String sessionId, int count) {
        if (count == 0) {
            pendingBySession.remove(sessionId);
        } else {
            pendingBySession.put(sessionId, count);
        }
    }

    void undeliverable() {
        undeliverable.increment();
    }

    public int pendingOf(String sessionId) {
        return pendingBySession.getOrDefault(sessionId, 0);
    }
}
