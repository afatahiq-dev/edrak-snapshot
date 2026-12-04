package com.isc.edrak.activity;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * The log as it is written, to whoever is watching it.
 *
 * <p>Polled, not pushed. The audit record is written from sixty-odd places in
 * as many transactions, and hooking each of them would put the watcher on the
 * path of the act it records; reading the table every two seconds from the
 * last row sent changes nothing about what is being recorded.
 *
 * <p>Each poll looks back {@link #LOOK_BACK} before the newest row it has sent
 * and skips the rows it already sent. Rows are stamped when they are made and
 * become visible when their transaction commits, so a row stamped a moment
 * before one already sent can appear after it; a strict "after the cursor"
 * tail would miss it for ever.
 *
 * <p>Watching is audited once, when the watch opens (by the controller), and
 * never per row pushed: a watcher whose own reads were pushed back to it as
 * new activity would flood the log with itself.
 */
@Component
public class ActivityWatch implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(ActivityWatch.class);

    public static final String EVENT = "activity";
    static final Duration POLL = Duration.ofSeconds(2);
    static final Duration HEARTBEAT = Duration.ofSeconds(15);
    static final Duration LOOK_BACK = Duration.ofSeconds(10);
    /** Rows pushed to one watcher per poll at most; the rest follow on the next. */
    private static final int BATCH = 500;

    private final ActivityLog activity;
    private final ObjectMapper json;
    private final Clock clock;
    private final CopyOnWriteArrayList<Watcher> watching = new CopyOnWriteArrayList<>();
    private final ScheduledExecutorService poller = Executors.newSingleThreadScheduledExecutor(r -> {
        var t = new Thread(r, "activity-watch");
        t.setDaemon(true);
        return t;
    });

    public ActivityWatch(ActivityLog activity, ObjectMapper json, Clock clock) {
        this.activity = activity;
        this.json = json;
        this.clock = clock;
        poller.scheduleWithFixedDelay(this::poll, POLL.toMillis(), POLL.toMillis(), TimeUnit.MILLISECONDS);
    }

    private static final class Watcher {
        final SseEmitter emitter;
        final ActivityLog.Filter filter;
        /** Ids already sent (or already held by the reader), with their instants, inside the look-back window. */
        final Map<UUID, Instant> seen = new HashMap<>();
        Instant newest;
        Instant lastWritten;
        volatile boolean open = true;

        Watcher(SseEmitter emitter, ActivityLog.Filter filter, Instant newest, Instant now) {
            this.emitter = emitter;
            this.filter = filter;
            this.newest = newest;
            this.lastWritten = now;
        }
    }

    /**
     * Follows the log from {@code after}: the reader holds every row up to it.
     * With no cursor, from the newest row there is now.
     */
    public SseEmitter open(SseEmitter emitter, ActivityLog.Filter filter, ActivityLog.Cursor after) {
        var now = clock.instant();
        var from = after != null ? after : activity.newest(now);
        var watcher = new Watcher(emitter, filter, from.at(), now);
        // What the reader already has inside the window is not sent again.
        for (var row : activity.since(filter, from.at().minus(LOOK_BACK), BATCH)) {
            var at = row.occurredAt();
            var id = UUID.fromString(row.id());
            if (at.isBefore(from.at()) || (at.equals(from.at()) && id.compareTo(from.id()) <= 0)) {
                watcher.seen.put(id, at);
            }
        }
        watching.add(watcher);
        Runnable gone = () -> {
            watcher.open = false;
            watching.remove(watcher);
        };
        emitter.onCompletion(gone);
        emitter.onTimeout(gone);
        emitter.onError(e -> gone.run());
        try {
            emitter.send(SseEmitter.event().comment("following"));
        } catch (Exception closed) {
            gone.run();
        }
        return emitter;
    }

    public int watchers() {
        return watching.size();
    }

    void poll() {
        if (watching.isEmpty()) {
            return;
        }
        for (var watcher : watching) {
            try {
                if (!pollOne(watcher)) {
                    watcher.open = false;
                    watching.remove(watcher);
                }
            } catch (RuntimeException failed) {
                // The database blinked; the next poll tries again from the same place.
                log.debug("An activity watch could not be polled: {}", failed.getMessage());
            }
        }
    }

    private synchronized boolean pollOne(Watcher watcher) {
        if (!watcher.open) {
            return false;
        }
        var now = clock.instant();
        for (var row : activity.since(watcher.filter, watcher.newest.minus(LOOK_BACK), BATCH)) {
            var id = UUID.fromString(row.id());
            if (watcher.seen.containsKey(id)) {
                continue;
            }
            try {
                watcher.emitter.send(SseEmitter.event().name(EVENT).id(row.cursor()).data(json.writeValueAsString(row)));
            } catch (Exception gone) {
                return false;
            }
            watcher.seen.put(id, row.occurredAt());
            if (row.occurredAt().isAfter(watcher.newest)) {
                watcher.newest = row.occurredAt();
            }
            watcher.lastWritten = now;
        }
        var horizon = watcher.newest.minus(LOOK_BACK);
        watcher.seen.values().removeIf(at -> at.isBefore(horizon));
        if (Duration.between(watcher.lastWritten, now).compareTo(HEARTBEAT) >= 0) {
            try {
                watcher.emitter.send(SseEmitter.event().comment("keep-alive"));
            } catch (Exception gone) {
                return false;
            }
            watcher.lastWritten = now;
        }
        return true;
    }

    @Override
    public void destroy() {
        poller.shutdownNow();
        for (var watcher : watching) {
            try {
                watcher.emitter.complete();
            } catch (RuntimeException ignored) {
                // Already gone.
            }
        }
        watching.clear();
    }
}
