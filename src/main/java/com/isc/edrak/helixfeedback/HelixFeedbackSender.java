package com.isc.edrak.helixfeedback;

import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.AuditService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Sends what is QUEUED, when the owner allows it: {@code edrak.helix.feedback.send-enabled} on, a {@link HelixIngest}
 * that is available (Helix configured), at most {@link #PER_RUN} a run and {@code max-per-hour} in any rolling hour. HELD and DISCARDED
 * items are never sent; the ceiling is checked again at the door, so an item queued under a higher ceiling than
 * today's stays where it is, and so is EOC-001 Article 11 (ADR-090): an expert's pain that may not go now is held by
 * EdrakQi, and an expert's pain statement inside another item is left out.
 *
 * <p>An item Helix does not take stays QUEUED, and the refusal is audited as FAILED ({@link #ACTION_NOT_TAKEN}).
 * Sending then backs off: no run sends for {@link #BACKOFF_FIRST}, doubled after each further refusal up to
 * {@link #BACKOFF_MAX}, so a refused key (21 October 2026: a 403 at every five-minute run) is tried a few times an
 * hour, not twelve. The first item taken ends the backoff. It is kept in memory: a restart tries again at once.
 */
@Component
public class HelixFeedbackSender {

    private static final Logger log = LoggerFactory.getLogger(HelixFeedbackSender.class);

    public static final String ACTION_SENT = "HELIX_FEEDBACK_SENT";
    public static final String ACTION_NOT_TAKEN = "HELIX_FEEDBACK_NOT_TAKEN";
    /** No run sends for this long after Helix refuses an item; doubled after each further refusal. */
    static final Duration BACKOFF_FIRST = Duration.ofMinutes(10);
    /** The longest wait between tries while Helix keeps refusing. */
    static final Duration BACKOFF_MAX = Duration.ofHours(1);
    private static final int REASON_LENGTH = 300;
    /**
     * Items sent per run: each is a Helix message answered over a stream, so a run is kept short. Every five minutes, that is still more than the hourly allowance.
     */
    static final int PER_RUN = 3;
    /** Items read past the run's share, for those held back at the door. */
    static final int HELD_LOOKAHEAD = 20;

    private final HelixFeedbackStore store;
    private final HelixFeedbackProperties properties;
    private final HelixIngest ingest;
    private final AuditService audit;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final AtomicBoolean running = new AtomicBoolean();
    /** Refusals in a row, and when sending may be tried again; guarded by this. */
    private int refusals;
    private Instant notBefore;
    private final ExecutorService own = Executors.newSingleThreadExecutor(r -> {
        var t = new Thread(r, "helix-feedback");
        t.setDaemon(true);
        return t;
    });

    public HelixFeedbackSender(HelixFeedbackStore store, HelixFeedbackProperties properties, HelixIngest ingest,
                               AuditService audit, PlatformTransactionManager transactions, Clock clock) {
        this.store = store;
        this.properties = properties;
        this.ingest = ingest;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactions);
        this.clock = clock;
    }

    /** EOC-001 art. 11 checked again at the door (ADR-090); null in a test built by hand. */
    private HelixFeedbackQueue gate;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setGate(HelixFeedbackQueue gate) {
        this.gate = gate;
    }

    /**
     * Hands the run to a thread of its own and returns at once: a run waits on Helix (up to five minutes a message), and
     * the scheduler's one thread is shared by every scheduled job. A run still going when the next is due is not
     * doubled.
     */
    @Scheduled(fixedDelayString = "${edrak.helix.feedback.send-every:PT5M}",
            initialDelayString = "${edrak.helix.feedback.send-initial-delay:PT5M}")
    void scheduled() {
        if (!properties.sendEnabled() || !running.compareAndSet(false, true)) {
            return;
        }
        try {
            own.execute(() -> {
                try {
                    sendDue();
                } catch (RuntimeException failure) {
                    log.warn("Sending feedback to Helix stopped: {}", failure.getMessage());
                } finally {
                    running.set(false);
                }
            });
        } catch (RuntimeException rejected) {
            running.set(false);
        }
    }

    @PreDestroy
    void stop() {
        own.shutdownNow();
    }

    /**
     * Sends what may be sent now; returns how many left. No transaction is open while Helix is asked: the items are
     * read, each is sent, and each is then marked SENT in a short transaction of its own — only if it is still QUEUED
     * and unchanged, so counts refreshed while it was on its way stay queued and go next.
     */
    public synchronized int sendDue() {
        if (!properties.sendEnabled() || !ingest.available()) {
            return 0;
        }
        if (notBefore != null && clock.instant().isBefore(notBefore)) {
            return 0;
        }
        var room = properties.maxPerHour() - store.sentSince(clock.instant().minus(Duration.ofHours(1)));
        if (room <= 0) {
            return 0;
        }
        var admitted = Arrays.stream(Classification.values()).filter(properties::admits).toList();
        var n = 0;
        var tried = 0;
        var allowance = Math.min(room, PER_RUN);
        // Read a little past the run's share: an item held back at the door must not stand in front of what may go.
        for (var due : store.dueForSending(allowance + HELD_LOOKAHEAD, admitted)) {
            if (tried >= allowance) {
                break;
            }
            // EOC-001 art. 11 again, whatever was true when it was queued: an expert's pain is held, or its statement
            // left out of what is sent (HelixFeedbackQueue#asItMayGoNow).
            var item = gate == null ? due : gate.asItMayGoNow(due).orElse(null);
            if (item == null) {
                continue;
            }
            tried++;
            try {
                ingest.send(item);
            } catch (RuntimeException notTaken) {
                refused(item, notTaken);
                break;
            }
            if (refusals > 0) {
                log.info("Helix took {} after {} refusals; sending resumes.", item.publicId(), refusals);
                refusals = 0;
                notBefore = null;
            }
            var marked = tx.execute(status -> {
                if (!store.markSentIfUnchanged(item.id(), item.updatedAt(), ingest.name(), clock.instant())) {
                    return false;
                }
                audit.recordAllowed(HelixFeedbackQueue.system(), ACTION_SENT, HelixFeedbackQueue.OBJECT, item.id(),
                        item.publicId(), item.subjectVersion(), Map.of("kind", item.kind().name(),
                                "subject", item.subjectRef(), "via", ingest.name()));
                return true;
            });
            if (Boolean.TRUE.equals(marked)) {
                n++;
            }
        }
        return n;
    }

    /** Audits the refusal as FAILED and backs off; the item stays QUEUED. */
    private void refused(HelixFeedbackStore.Row item, RuntimeException notTaken) {
        refusals++;
        var wait = BACKOFF_FIRST.multipliedBy(1L << Math.min(refusals - 1, 10));
        if (wait.compareTo(BACKOFF_MAX) > 0) {
            wait = BACKOFF_MAX;
        }
        notBefore = clock.instant().plus(wait);
        var reason = String.valueOf(notTaken.getMessage());
        if (reason.length() > REASON_LENGTH) {
            reason = reason.substring(0, REASON_LENGTH);
        }
        log.warn("{} was not taken by {}: {}; it stays queued, and sending waits {} (refusal {} in a row).",
                item.publicId(), ingest.name(), reason, wait, refusals);
        try {
            audit.recordFailed(HelixFeedbackQueue.system(), ACTION_NOT_TAKEN, HelixFeedbackQueue.OBJECT, item.id(),
                    item.publicId(), item.subjectVersion(), Map.of("kind", item.kind().name(),
                            "subject", item.subjectRef(), "via", ingest.name(), "reason", reason,
                            "refusalsInARow", refusals, "retryAfter", notBefore.toString()));
        } catch (RuntimeException unrecorded) {
            log.warn("The refusal of {} was not audited: {}", item.publicId(), unrecorded.getMessage());
        }
    }

    /** When sending may be tried again after a refusal; empty when it is not backing off. */
    public synchronized Optional<Instant> backingOffUntil() {
        return Optional.ofNullable(notBefore);
    }
}
