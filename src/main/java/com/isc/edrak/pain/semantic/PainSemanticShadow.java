package com.isc.edrak.pain.semantic;

import com.isc.edrak.common.Classification;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.sql.Timestamp;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * ADR-046 amendment 4, in shadow. After an intake commits ({@link PainIntakeHeard}), the pain index is asked which live
 * pain of the area is nearest the same words, and what it would therefore have done: MATCHED at
 * {@code edrak.pain.semantic-intake.match} or above, RESEMBLES at {@code resembles} or above, otherwise NOT_ON_LIST.
 * Both answers are kept side by side in {@code pain_semantic_shadow}. Intake's own verdict, the pain it proposed and
 * Helix's weighing are never changed here.
 *
 * <p>On this component's own thread, never in the committing thread: a failure is logged and never fails the intake.
 * The sweep that keeps the index level with the register runs here as well.
 */
@Component
public class PainSemanticShadow {

    private static final Logger log = LoggerFactory.getLogger(PainSemanticShadow.class);

    private final PainSemanticIndex index;
    private final PainSemanticProperties properties;
    private final JdbcTemplate jdbc;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        var t = new Thread(r, "pain-semantic-shadow");
        t.setDaemon(true);
        return t;
    });

    public PainSemanticShadow(PainSemanticIndex index, PainSemanticProperties properties, JdbcTemplate jdbc) {
        this.index = index;
        this.properties = properties;
        this.jdbc = jdbc;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onHeard(PainIntakeHeard heard) {
        if (heard == null || !index.enabled()) {
            return;
        }
        worker.execute(() -> {
            try {
                record(heard);
            } catch (RuntimeException failure) {
                log.warn("The pain index's shadow of {} was not recorded; intake stands: {}", heard.pain(),
                        failure.getMessage());
            }
        });
    }

    /** Keeps the index level with the register, on the shadow's thread so it never races a shadow lookup. */
    @Scheduled(fixedDelayString = "${edrak.pain.semantic-intake.sweep-every:PT5M}",
            initialDelayString = "${edrak.pain.semantic-intake.sweep-initial-delay:PT4M}")
    public void sweep() {
        // Handed to the worker and not waited for: the scheduler's thread is shared with every other sweep. One sweep
        // at a time is queued.
        if (!index.enabled() || !sweeping.compareAndSet(false, true)) {
            return;
        }
        worker.execute(() -> {
            try {
                syncQuietly();
            } finally {
                sweeping.set(false);
            }
        });
    }

    private final java.util.concurrent.atomic.AtomicBoolean sweeping = new java.util.concurrent.atomic.AtomicBoolean();

    /** Runs one sweep now and waits for it (tests, and the console's rebuild). */
    public PainSemanticIndex.Synced syncNow() {
        try {
            return worker.submit(index::sync).get(30, TimeUnit.MINUTES);
        } catch (Exception failure) {
            throw new IllegalStateException("The pain index sweep failed: " + failure.getMessage(), failure);
        }
    }

    private void syncQuietly() {
        try {
            index.sync();
        } catch (RuntimeException failure) {
            log.warn("The pain index sweep failed; tried again next time: {}", failure.getMessage());
        }
    }

    void record(PainIntakeHeard heard) {
        String wouldBe;
        PainSemanticIndex.Nearest nearest = null;
        var classification = heard.classification() == null ? Classification.INTERNAL : heard.classification();
        if (!index.available() || !index.admits(classification)) {
            wouldBe = "UNAVAILABLE";
        } else {
            // A pain just proposed is not its own twin; a matched pain may well be the nearest, and should be.
            var except = "NOT_ON_LIST".equals(heard.verdict()) ? heard.pain() : null;
            nearest = index.nearest(heard.statement(), heard.area(), Classification.RESTRICTED, except);
            wouldBe = properties.wouldBe(nearest == null ? null : nearest.cosine());
        }
        jdbc.update("""
                insert into pain_semantic_shadow (id, heard_at, session_ref, pain_public_id, pain_version, area_code,
                    verdict, lexical_best, weighed, semantic_pain_public_id, semantic_cosine, would_be, profile)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                UUID.randomUUID(), Timestamp.from(heard.at()), heard.sessionRef(), heard.pain(), heard.version(),
                heard.area(), heard.verdict(), PainSemanticIndex.cosine(heard.lexicalBest()), heard.weighed(),
                nearest == null ? null : nearest.pain(),
                nearest == null ? null : PainSemanticIndex.cosine(nearest.cosine()), wouldBe, index.profile());
        if ("MATCHED".equals(wouldBe) && "NOT_ON_LIST".equals(heard.verdict())) {
            log.info("Pain index shadow: {} was proposed new, but is {} at {}{}.", heard.pain(), nearest.pain(),
                    String.format("%.3f", nearest.cosine()), heard.weighed() ? "; Helix weighs it" : "");
        }
    }

    /** For tests: waits until everything handed to the worker so far is done. */
    public void awaitIdle() {
        try {
            worker.submit(() -> { }).get(60, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @PreDestroy
    void stop() {
        worker.shutdown();
    }
}
