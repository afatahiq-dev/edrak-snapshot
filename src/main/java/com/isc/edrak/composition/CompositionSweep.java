package com.isc.edrak.composition;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;

/**
 * When EdrakQi composes (ADR-107, A): on a timer, for every core pain whose composition is missing or no longer
 * matches what it is made of. A pain ruled core, an ingredient confirmed, a draft revised: each changes the
 * fingerprint, and the next run composes again. Composing again with nothing changed writes nothing.
 *
 * <p>Two switches, both off by default (owner's go for each): {@code edrak.composition.enabled} composes for pains
 * ruled core from {@code edrak.composition.since} on (this start, when not set); {@code edrak.composition.backlog}
 * reaches every core pain on the record. At most {@code per-run} compositions are written a run; the run walks the
 * core pains from where the last one stopped, so none is starved. A pain already in another core pain's composed
 * cluster is not composed around itself.
 */
@Component
public class CompositionSweep {

    private static final Logger log = LoggerFactory.getLogger(CompositionSweep.class);

    /** How many core pains one run reads for each composition it may write. */
    static final int READ_PER_WRITE = 10;

    private final KernelComposer composer;
    private final JdbcTemplate jdbc;
    private final boolean enabled;
    private final boolean backlog;
    private final int perRun;
    private final Instant since;
    private String cursor = "";

    public CompositionSweep(KernelComposer composer, JdbcTemplate jdbc, Clock clock,
                            @Value("${edrak.composition.enabled:false}") boolean enabled,
                            @Value("${edrak.composition.backlog:false}") boolean backlog,
                            @Value("${edrak.composition.per-run:10}") int perRun,
                            @Value("${edrak.composition.since:}") String since) {
        this.composer = composer;
        this.jdbc = jdbc;
        this.enabled = enabled;
        this.backlog = backlog;
        this.perRun = Math.max(1, perRun);
        this.since = since == null || since.isBlank() ? clock.instant() : Instant.parse(since.strip());
    }

    public boolean enabled() {
        return enabled || backlog;
    }

    @Scheduled(fixedDelayString = "${edrak.composition.interval:PT15M}",
            initialDelayString = "${edrak.composition.initial-delay:PT9M}")
    void onTimer() {
        if (!enabled()) {
            return;
        }
        try {
            var written = run();
            if (written > 0) {
                log.info("EdrakQi composed {} experience(s) from its kernels.", written);
            }
        } catch (RuntimeException failure) {
            log.warn("The composition run stopped: {}", failure.getMessage());
        }
    }

    /** One run: the compositions written. */
    public synchronized int run() {
        var candidates = candidates(cursor, perRun * READ_PER_WRITE);
        if (candidates.isEmpty() && !cursor.isEmpty()) {
            cursor = "";
            candidates = candidates(cursor, perRun * READ_PER_WRITE);
        }
        var written = 0;
        for (var pain : candidates) {
            cursor = pain;
            if (written >= perRun) {
                break;
            }
            try {
                var composition = composer.compose(pain, backlog ? "BACKLOG" : "SWEEP");
                if (!composition.unchanged()) {
                    written++;
                }
            } catch (RuntimeException failure) {
                log.info("{} was not composed: {}", pain, failure.getMessage());
            }
        }
        return written;
    }

    /** The core pains after {@code after}, in order, that are not in another core pain's composed cluster. */
    List<String> candidates(String after, int most) {
        return jdbc.queryForList("""
                select p.public_id from pain p
                where p.archived_at is null and p.merged_into is null and p.public_id > ?
                  and exists (select 1 from pain_version v where v.pain_id = p.id and v.state = 'CONFIRMED')
                  and exists (select 1 from pain_core_ruling r where r.pain_id = p.id and r.superseded_at is null
                              and r.core and (? or r.ruled_at >= ?))
                  and not exists (select 1 from experience_composition c where c.core_pain_id <> p.id
                                  and c.state = 'COMPOSED'
                                  and c.cluster @> jsonb_build_array(jsonb_build_object('pain', p.public_id)))
                order by p.public_id limit ?""", String.class, after, backlog, Timestamp.from(since), most);
    }
}
