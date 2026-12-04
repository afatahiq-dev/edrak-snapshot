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
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * A capability's confirmation or retirement re-draws the designs it touches (ADR-107, D).
 *
 * <p>A change is a capability's {@code confirmed_at} or {@code retired_at}, whichever is later. A design is touched
 * when its newest composition names the capability among its capabilities, by registry id, {@code CAP-} id or any
 * alias, and was composed before the change. That covers a step resting on it and a step a gap held because its owner
 * had not confirmed it. Each touched design is composed again (occasion {@code REDRAW}). The composer's fingerprint
 * holds every capability's standing, so a real change writes a new composition, and with it new proposed versions of
 * the experience and its journey. Nothing is confirmed here, and a confirmed design stays until its successor is.
 *
 * <p>Each change is re-drawn once and recorded in {@code capability_redraw}, so a change that alters nothing is not
 * tried again. A run re-composes at most {@code per-run} designs. A change it could not finish is left unrecorded
 * and taken up first next run, and the designs already redrawn are not touched again.
 *
 * <p>Switch {@code edrak.composition.redraw} ({@code EDRAK_COMPOSE_REDRAW}), off by default.
 */
@Component
public class CompositionRedraw {

    private static final Logger log = LoggerFactory.getLogger(CompositionRedraw.class);

    public static final String OCCASION = "REDRAW";
    static final int CHANGES_PER_RUN = 20;

    /** One capability's change of standing. */
    record Change(UUID id, String ref, String state, Instant at, List<String> names) {
    }

    /** What one run did. */
    public record Run(int changes, int recomposed) {
    }

    private final KernelComposer composer;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final boolean enabled;
    private final int perRun;

    public CompositionRedraw(KernelComposer composer, JdbcTemplate jdbc, Clock clock,
                             @Value("${edrak.composition.redraw:false}") boolean enabled,
                             @Value("${edrak.composition.per-run:10}") int perRun) {
        this.composer = composer;
        this.jdbc = jdbc;
        this.clock = clock;
        this.enabled = enabled;
        this.perRun = Math.max(1, perRun);
    }

    public boolean enabled() {
        return enabled;
    }

    @Scheduled(fixedDelayString = "${edrak.composition.interval:PT15M}",
            initialDelayString = "${edrak.composition.redraw-initial-delay:PT11M}")
    void onTimer() {
        if (!enabled) {
            return;
        }
        try {
            var run = run();
            if (run.recomposed() > 0) {
                log.info("EdrakQi re-drew {} design(s) for {} capability change(s).", run.recomposed(), run.changes());
            }
        } catch (RuntimeException failure) {
            log.warn("The re-draw run stopped: {}", failure.getMessage());
        }
    }

    /** One run over the changes not yet re-drawn, oldest first. */
    public synchronized Run run() {
        var changes = changes();
        var recomposed = 0;
        var done = 0;
        for (var change : changes) {
            var designs = touched(change);
            var finished = true;
            var mine = 0;
            for (var core : designs) {
                if (recomposed >= perRun) {
                    finished = false;
                    break;
                }
                try {
                    var c = composer.compose(core, OCCASION);
                    if (!c.unchanged()) {
                        recomposed++;
                        mine++;
                    }
                } catch (RuntimeException failure) {
                    log.info("{} was not re-drawn for {}: {}", core, change.ref(), failure.getMessage());
                }
            }
            if (!finished) {
                break;
            }
            jdbc.update("""
                    insert into capability_redraw (capability_id, capability_ref, changed_at, standing, redrawn_at,
                        compositions, recomposed) values (?, ?, ?, ?, ?, ?, ?) on conflict do nothing""",
                    change.id(), change.ref(), Timestamp.from(change.at()), change.state(),
                    Timestamp.from(clock.instant()), designs.size(), mine);
            done++;
        }
        return new Run(done, recomposed);
    }

    /** Capabilities confirmed or retired, whose latest change has not been re-drawn. */
    List<Change> changes() {
        var rows = jdbc.query("""
                select c.id, c.registry_id, c.public_id, c.state,
                       greatest(coalesce(c.confirmed_at, '-infinity'::timestamptz),
                                coalesce(c.retired_at, '-infinity'::timestamptz)) as changed
                from capability_reference c
                where (c.confirmed_at is not null or c.retired_at is not null)
                  and not exists (select 1 from capability_redraw r where r.capability_id = c.id
                                  and r.changed_at = greatest(coalesce(c.confirmed_at, '-infinity'::timestamptz),
                                                              coalesce(c.retired_at, '-infinity'::timestamptz)))
                order by changed, c.public_id limit ?""",
                (rs, i) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getTimestamp(5).toInstant()}, CHANGES_PER_RUN);
        var out = new ArrayList<Change>();
        for (var r : rows) {
            var id = (UUID) r[0];
            var names = new ArrayList<String>();
            names.add((String) r[1]);
            names.add((String) r[2]);
            names.addAll(jdbc.queryForList("select alias from capability_alias where capability_id = ?",
                    String.class, id));
            out.add(new Change(id, (String) r[1], (String) r[3], (Instant) r[4], List.copyOf(names)));
        }
        return out;
    }

    /** The core pains whose newest composition names the capability and was composed before it changed. */
    List<String> touched(Change change) {
        return jdbc.queryForList("""
                select l.core_pain_ref from (
                    select distinct on (c.core_pain_id) c.core_pain_ref, c.state, c.composed_at, c.ingredients
                    from experience_composition c
                    order by c.core_pain_id, c.composed_at desc, c.public_id desc) l
                where l.state in ('COMPOSED', 'OPEN') and l.composed_at < ?
                  and exists (select 1 from jsonb_array_elements(coalesce(l.ingredients -> 'capabilities',
                                                                          '[]'::jsonb)) x
                              where x ->> 'ref' = any(?))
                order by l.core_pain_ref""", String.class, Timestamp.from(change.at()),
                change.names().toArray(String[]::new));
    }
}
