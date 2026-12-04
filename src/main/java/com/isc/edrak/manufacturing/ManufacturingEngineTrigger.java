package com.isc.edrak.manufacturing;

import com.isc.edrak.outbox.EventType;
import com.isc.edrak.outbox.OutboxEventRecorded;
import com.isc.edrak.suggestion.HelixSuggestionsLanded;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * When the manufacturing engine walks (ADR-093): after anything that may move a confirmed experience toward ready —
 * the experience confirmed, its journey proposed or confirmed, knowledge filed for it confirmed, a transaction
 * pattern, an outcome, a persona, a principle or a decision confirmed, Helix's drafts landing — and on its timer
 * ({@link ScheduledManufacturingSweep}). Asynchronously, on a thread of its own: nothing a person or an agent waits on
 * runs here.
 *
 * <p>Requests are coalesced: the experiences asked for while a walk runs are walked once by the next, and a change
 * that bears on many (a principle confirmed) asks for one sweep. Off with {@code EDRAK_MANUFACTURING_ENABLED=false}.
 */
@Component
public class ManufacturingEngineTrigger implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(ManufacturingEngineTrigger.class);

    /** Changes of one experience, or of what bears on one: the experiences they name are walked. */
    static final Set<EventType> TARGETED = Set.of(EventType.EXPERIENCE_CONFIRMED, EventType.ASSEMBLY_PROPOSED,
            EventType.ASSEMBLY_CONFIRMED, EventType.KNOWLEDGE_CONFIRMED, EventType.KNOWLEDGE_PROPOSED);
    /** Changes any experience may rest on: a sweep. */
    static final Set<EventType> SWEEPING = Set.of(EventType.TRANSACTION_PATTERN_CONFIRMED, EventType.OUTCOME_CONFIRMED,
            EventType.PERSONA_CONFIRMED, EventType.PRINCIPLE_CONFIRMED, EventType.DECISION_CONFIRMED);

    private final ManufacturingEngine engine;
    private final ManufacturingProperties properties;
    private final JdbcTemplate jdbc;
    private final Set<String> pending = new LinkedHashSet<>();
    private final AtomicBoolean sweep = new AtomicBoolean();
    private final AtomicBoolean draining = new AtomicBoolean();
    private final AtomicInteger completed = new AtomicInteger();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        var t = new Thread(r, "edrak-manufacturing");
        t.setDaemon(true);
        return t;
    });

    public ManufacturingEngineTrigger(ManufacturingEngine engine, ManufacturingProperties properties,
                                      JdbcTemplate jdbc) {
        this.engine = engine;
        this.properties = properties;
        this.jdbc = jdbc;
    }

    /** Walks finished since start: what a test waits on. */
    public int completed() {
        return completed.get();
    }

    /**
     * Waits until every walk queued before this call has finished (the worker is a single thread, so a no-op queued
     * now runs after them). What a test waits on before it takes its fixtures back; false on timeout.
     */
    public boolean awaitIdle(java.time.Duration timeout) {
        try {
            worker.submit(() -> { }).get(timeout.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException
                 | java.util.concurrent.RejectedExecutionException e) {
            return false;
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onRecorded(OutboxEventRecorded changed) {
        if (!properties.on()) {
            return;
        }
        if (SWEEPING.contains(changed.eventType())) {
            requestSweep(changed.eventType().name().toLowerCase());
        } else if (TARGETED.contains(changed.eventType())) {
            var refs = experiencesOf(changed);
            if (!refs.isEmpty()) {
                request(refs);
            }
        }
    }

    /** Helix's drafts landed: the experience they were asked for is walked, so the expert sees them. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onLanded(HelixSuggestionsLanded landed) {
        if (!properties.on() || landed.enrichmentRef() == null) {
            return;
        }
        var refs = jdbc.queryForList("SELECT e.public_id FROM enrichment_request r JOIN experience e "
                + "ON e.id = r.experience_id WHERE r.public_id = ?", String.class, landed.enrichmentRef());
        if (!refs.isEmpty()) {
            request(refs);
        }
    }

    /** The experiences a change names: itself, the journey's, or the knowledge's {@code experience:} tags. */
    List<String> experiencesOf(OutboxEventRecorded changed) {
        var ref = changed.aggregatePublicId();
        if (ref == null) {
            return List.of();
        }
        return switch (changed.eventType()) {
            case EXPERIENCE_CONFIRMED -> List.of(ref);
            case ASSEMBLY_PROPOSED, ASSEMBLY_CONFIRMED -> jdbc.queryForList("SELECT e.public_id FROM assembly a "
                    + "JOIN experience e ON e.id = a.experience_id WHERE a.public_id = ?", String.class, ref);
            case KNOWLEDGE_CONFIRMED, KNOWLEDGE_PROPOSED -> jdbc.queryForList("SELECT DISTINCT substring(c FROM 12) "
                    + "FROM knowledge_version kv JOIN knowledge_entry k ON k.id = kv.knowledge_id, "
                    + "unnest(kv.concept_codes) c WHERE k.public_id = ? AND c LIKE 'experience:EXP-%'", String.class,
                    ref);
            default -> List.of();
        };
    }

    public void request(List<String> experienceRefs) {
        synchronized (pending) {
            pending.addAll(experienceRefs);
        }
        drain();
    }

    public void requestSweep(String because) {
        sweep.set(true);
        drain();
    }

    private void drain() {
        if (!draining.compareAndSet(false, true)) {
            return;
        }
        worker.execute(() -> {
            try {
                while (true) {
                    List<String> refs;
                    synchronized (pending) {
                        refs = List.copyOf(pending);
                        pending.clear();
                    }
                    var full = sweep.getAndSet(false);
                    if (refs.isEmpty() && !full) {
                        break;
                    }
                    for (var ref : refs) {
                        try {
                            engine.walk(ref);
                        } catch (RuntimeException failed) {
                            log.warn("The manufacturing engine could not walk {}: {}", ref, failed.getMessage());
                        } finally {
                            completed.incrementAndGet();
                        }
                    }
                    if (full) {
                        try {
                            engine.sweep("a change any experience may rest on");
                        } catch (RuntimeException failed) {
                            log.warn("The manufacturing sweep failed: {}", failed.getMessage());
                        } finally {
                            completed.incrementAndGet();
                        }
                    }
                }
            } finally {
                draining.set(false);
                // Asked for while the loop was closing: run again.
                synchronized (pending) {
                    if (!pending.isEmpty() || sweep.get()) {
                        drain();
                    }
                }
            }
        });
    }

    @Override
    public void destroy() {
        worker.shutdownNow();
    }
}
