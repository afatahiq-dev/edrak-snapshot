package com.isc.edrak.ingestion;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntSupplier;

/**
 * The series the acquisition pipeline owns: queue depth, jobs by state, stage
 * durations, retries, failures, refusals. Registered at zero, so the series
 * exist before the first upload and a dashboard need not wait for one.
 */
@Component
public class IngestionMetrics {

    /** How stale the per-state job counts may be: one scrape, not one query per scrape. */
    private static final Duration JOBS_CACHE = Duration.ofSeconds(5);

    private final MeterRegistry registry;
    private final IngestionJobRepository jobs;
    private final Counter retries;
    private final Counter failed;
    private final Counter rejected;
    private final Counter undeliverable;
    private final Map<IngestionStage, Timer> stageTimers = new EnumMap<>(IngestionStage.class);
    private final Map<IngestionState, AtomicInteger> jobsByState = new EnumMap<>(IngestionState.class);
    private volatile Instant jobsCountedAt = Instant.EPOCH;
    private volatile IntSupplier queueDepthSource = () -> 0;

    public IngestionMetrics(MeterRegistry registry, IngestionJobRepository jobs) {
        this.registry = registry;
        this.jobs = jobs;
        this.retries = Counter.builder("edrak.ingestion.retries")
                .description("Stage attempts retried after a transient failure").register(registry);
        this.failed = Counter.builder("edrak.ingestion.failed")
                .description("Jobs that ended FAILED after their last retry").register(registry);
        this.rejected = Counter.builder("edrak.ingestion.rejected")
                .description("Uploads refused with 503 because the queue was full").register(registry);
        this.undeliverable = Counter.builder("edrak.ingestion.undeliverable")
                .description("Jobs the queue route could not hand to an actor; the sweep re-queues them")
                .register(registry);
        Gauge.builder("edrak.ingestion.queue.depth", this, m -> m.queueDepthSource.getAsInt())
                .description("Jobs accepted and waiting for a pipeline consumer").register(registry);
        for (var stage : IngestionStage.values()) {
            stageTimers.put(stage, Timer.builder("edrak.ingestion.stage.seconds").tag("stage", stage.name())
                    .description("Duration of one attempt of a pipeline stage").register(registry));
        }
        for (var state : IngestionState.values()) {
            var count = new AtomicInteger();
            jobsByState.put(state, count);
            Gauge.builder("edrak.ingestion.jobs", this, m -> m.jobCount(state)).tag("state", state.name())
                    .description("Ingestion jobs on the record, by state").register(registry);
        }
    }

    /** The queue tells the gauge where to look once the routes are up. */
    public void queueDepthFrom(IntSupplier source) {
        this.queueDepthSource = source;
    }

    Timer.Sample stageStarted() {
        return Timer.start(registry);
    }

    void stageFinished(Timer.Sample sample, IngestionStage stage) {
        sample.stop(stageTimers.get(stage));
    }

    public void retried() {
        retries.increment();
    }

    void failed() {
        failed.increment();
    }

    public void rejected() {
        rejected.increment();
    }

    public void undeliverable() {
        undeliverable.increment();
    }

    private double jobCount(IngestionState state) {
        var now = Instant.now();
        if (Duration.between(jobsCountedAt, now).compareTo(JOBS_CACHE) > 0) {
            synchronized (jobsByState) {
                if (Duration.between(jobsCountedAt, now).compareTo(JOBS_CACHE) > 0) {
                    jobsByState.values().forEach(count -> count.set(0));
                    for (var row : jobs.countByState()) {
                        jobsByState.get(row.getState()).set((int) row.getCount());
                    }
                    jobsCountedAt = now;
                }
            }
        }
        return jobsByState.get(state).get();
    }
}
