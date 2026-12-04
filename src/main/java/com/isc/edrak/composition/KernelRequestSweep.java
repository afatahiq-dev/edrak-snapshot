package com.isc.edrak.composition;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

/**
 * The kernel requests' timer (ADR-107, B). Each run, in order:
 * <ol>
 *   <li>composes again for core pains answered since their newest composition (occasion {@code ANSWER});</li>
 *   <li>reads the compositions written since the last run and opens or settles what each leaves to ask;</li>
 *   <li>delivers open requests to Nawaar's sessions, within each session's daily allowance;</li>
 *   <li>lapses delivered requests past their time.</li>
 * </ol>
 * Switch {@code edrak.kernel-requests.enabled} ({@code EDRAK_KERNEL_REQUESTS}), off by default. After a restart the
 * first runs read every composition again; opening is idempotent, so nothing is asked twice.
 */
@Component
public class KernelRequestSweep {

    private static final Logger log = LoggerFactory.getLogger(KernelRequestSweep.class);

    public static final String OCCASION = "ANSWER";
    static final int READ_PER_RUN = 200;

    /** What one run did. */
    public record Run(int recomposed, int opened, int delivered, int lapsed) {
    }

    private final KernelRequests requests;
    private final KernelComposer composer;
    private final JdbcTemplate jdbc;
    private final boolean enabled;
    private final int deliverPerRun;
    private Instant seenAt = Instant.EPOCH;
    private String seenRef = "";

    public KernelRequestSweep(KernelRequests requests, KernelComposer composer, JdbcTemplate jdbc,
                              @Value("${edrak.kernel-requests.enabled:false}") boolean enabled,
                              @Value("${edrak.kernel-requests.deliver-per-run:10}") int deliverPerRun) {
        this.requests = requests;
        this.composer = composer;
        this.jdbc = jdbc;
        this.enabled = enabled;
        this.deliverPerRun = Math.max(1, deliverPerRun);
    }

    public boolean enabled() {
        return enabled;
    }

    @Scheduled(fixedDelayString = "${edrak.kernel-requests.interval:PT15M}",
            initialDelayString = "${edrak.kernel-requests.initial-delay:PT13M}")
    void onTimer() {
        if (!enabled) {
            return;
        }
        try {
            var run = run();
            if (run.recomposed() + run.opened() + run.delivered() + run.lapsed() > 0) {
                log.info("Kernel requests: {} re-composed on an answer, {} opened, {} delivered, {} lapsed.",
                        run.recomposed(), run.opened(), run.delivered(), run.lapsed());
            }
        } catch (RuntimeException failure) {
            log.warn("The kernel request run stopped: {}", failure.getMessage());
        }
    }

    /** One run. */
    public synchronized Run run() {
        var recomposed = 0;
        for (var core : requests.answeredSinceComposed(deliverPerRun)) {
            try {
                if (!composer.compose(core, OCCASION).unchanged()) {
                    recomposed++;
                }
            } catch (RuntimeException failure) {
                log.info("{} was not composed on its answer: {}", core, failure.getMessage());
            }
        }
        var opened = 0;
        for (var c : sinceLastRun()) {
            try {
                opened += requests.openFor(c).size();
            } catch (RuntimeException failure) {
                log.info("Nothing was asked for {}: {}", c, failure.getMessage());
            }
        }
        var delivered = requests.deliver(deliverPerRun);
        var lapsed = requests.lapse();
        return new Run(recomposed, opened, delivered, lapsed);
    }

    /** The compositions written since the last run, oldest first; the cursor moves past them. */
    List<String> sinceLastRun() {
        var rows = jdbc.query("""
                select public_id, composed_at from experience_composition
                where state in ('OPEN', 'COMPOSED') and (composed_at, public_id) > (?, ?)
                order by composed_at, public_id limit ?""", (rs, i) -> new Object[]{rs.getString(1),
                rs.getTimestamp(2).toInstant()}, Timestamp.from(seenAt), seenRef, READ_PER_RUN);
        if (!rows.isEmpty()) {
            var last = rows.getLast();
            seenRef = (String) last[0];
            seenAt = (Instant) last[1];
        }
        return rows.stream().map(r -> (String) r[0]).toList();
    }
}
