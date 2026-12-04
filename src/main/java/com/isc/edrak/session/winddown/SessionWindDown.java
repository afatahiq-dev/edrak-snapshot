package com.isc.edrak.session.winddown;

import com.isc.edrak.directed.DirectedSessionService;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.retention.RetentionProperties;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.AgentSessionService;
import com.isc.edrak.session.SessionState;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Idle sessions wind down (ADR-067).
 *
 * <p>Production on 15 October 2026 held 308 labeeb relationship sessions
 * ACTIVE, 256 of them with no turn for 14–30 days, and 203 SUSPENDED that
 * nothing would ever expire. ARP-001 §13 says a suspension expires; nothing
 * expired one, and nothing stood an abandoned conversation down.
 *
 * <p>The rule, per run:
 * <ul>
 *   <li>an ACTIVE relationship session with no conversation for {@code idle-after} is SUSPENDED, reason
 *       {@code idle}. Its agent resumes it as it resumes any suspension;</li>
 *   <li>a SUSPENDED session whose suspension is older than {@code suspended-expiry} is closed through the
 *       ordinary close path: CLOSED with no testimony, CLOSING awaiting a validator's seal with testimony.
 *       Nothing is sealed — sealing is a person's act (ADR-036);</li>
 *   <li>a directed interview (BAIP-001) PAUSES after its own idle threshold and is closed, consent honoured,
 *       when the pause expires;</li>
 *   <li>a CLOSING session is settled (fix 5): with nothing a seal could bind it is CLOSED at once — the
 *       seal would refuse it and the close path cannot move it, so it waited for an act nobody could
 *       perform; with testimony nobody has sealed for {@code closing-expiry} it is CLOSED with the reason
 *       "seal lapsed", its transcript kept and still sealable by a person. Never sealed;</li>
 *   <li>CLOSED is never touched; console chats are not relationship work and are left to the
 *       console.</li>
 * </ul>
 *
 * <p>"Conversation" is the last turn on the record (spoken or recorded, whichever is later), or the last
 * event the agent itself acknowledged; the session's open when it has neither. Never the last connection:
 * a resume is not activity (ADR-066), and on production last_activity_at was refreshed by every resume
 * before that.
 *
 * <p>One run at a time across every instance: the run holds a transaction-scoped Postgres advisory lock,
 * and a second run that cannot take it does nothing and says so. Each transition commits on its own, after
 * re-reading the session under its row lock, so a conversation that resumed between the plan and the act
 * is left alone.
 */
@Component
public class SessionWindDown {

    private static final Logger log = LoggerFactory.getLogger(SessionWindDown.class);

    /** The advisory lock key; {@code hashtext} of it is the lock. */
    public static final String LOCK_KEY = "edrak.session.wind-down";
    public static final String REASON_IDLE = "idle";
    public static final String REASON_EXPIRED = "wind-down: suspension expired (ADR-067)";
    public static final String REASON_DIRECTED_EXPIRED = "wind-down: paused interview expired (ADR-067)";
    static final String ACTION_RUN = "SESSION_WIND_DOWN_RUN";
    private static final int IDS_LISTED = 300;
    private static final Set<String> CONSOLE_VERSIONS = Set.of("console/1", "conversation/1");

    /** What one session would become. */
    public enum Target {
        /** ACTIVE → SUSPENDED (idle). */
        SUSPEND,
        /** SUSPENDED → CLOSED: expired, no testimony. */
        CLOSE,
        /** SUSPENDED → CLOSING: expired, testimony awaits a validator's seal. */
        CLOSING,
        /** Directed BRIEFED/ACTIVE → PAUSED (idle). */
        DIRECTED_PAUSE,
        /** Directed PAUSED/CLOSING → AWAITING_SEAL or CLOSED. */
        DIRECTED_CLOSE,
        /** CLOSING → CLOSED: nothing a seal could bind, so nothing to wait for. */
        CLOSING_EMPTY,
        /** CLOSING → CLOSED, seal lapsed: testimony nobody sealed within the closing expiry; still sealable. */
        SEAL_LAPSED;

        boolean closes() {
            return this == CLOSE || this == CLOSING || this == DIRECTED_CLOSE;
        }
    }

    /** The thresholds one run uses. */
    public record Settings(boolean dryRun, Duration idleAfter, Duration suspendedExpiry, int maxSuspendPerRun,
                           int maxClosePerRun, int maxClosingPerDay, Duration directedIdleAfter,
                           Duration directedPausedExpiry, Duration closingExpiry) {

        /** Without a closing expiry: no seal lapses, and only a CLOSING session with nothing to seal is settled. */
        public Settings(boolean dryRun, Duration idleAfter, Duration suspendedExpiry, int maxSuspendPerRun,
                        int maxClosePerRun, int maxClosingPerDay, Duration directedIdleAfter,
                        Duration directedPausedExpiry) {
            this(dryRun, idleAfter, suspendedExpiry, maxSuspendPerRun, maxClosePerRun, maxClosingPerDay,
                    directedIdleAfter, directedPausedExpiry, null);
        }

        public Map<String, Object> asMap() {
            var m = new LinkedHashMap<String, Object>();
            m.put("idleAfter", iso(idleAfter));
            m.put("suspendedExpiry", iso(suspendedExpiry));
            m.put("directedIdleAfter", iso(directedIdleAfter));
            m.put("directedPausedExpiry", iso(directedPausedExpiry));
            m.put("closingExpiry", closingExpiry == null ? null : iso(closingExpiry));
            m.put("maxSuspendPerRun", maxSuspendPerRun);
            m.put("maxClosePerRun", maxClosePerRun);
            m.put("maxClosingPerDay", maxClosingPerDay);
            return m;
        }
    }

    /** One open session as the sweep reads it. */
    record Row(String publicId, String agentId, String agentVersion, SessionState state, String profile,
               String directedState, String consent, boolean console, Instant openedAt, Instant suspendedAt,
               Instant woundDownAt, Instant pausedAt, Instant closingAt, Instant lastConversation,
               boolean testimony, boolean unacknowledged, boolean granted, boolean acquisitionOwed,
               Instant closedAt) {

        Row(String publicId, String agentId, String agentVersion, SessionState state, String profile,
            String directedState, String consent, boolean console, Instant openedAt, Instant suspendedAt,
            Instant woundDownAt, Instant pausedAt, Instant closingAt, Instant lastConversation,
            boolean testimony, boolean unacknowledged, boolean granted, boolean acquisitionOwed) {
            this(publicId, agentId, agentVersion, state, profile, directedState, consent, console, openedAt, suspendedAt,
                    woundDownAt, pausedAt, closingAt, lastConversation, testimony, unacknowledged, granted,
                    acquisitionOwed, null);
        }

        boolean directed() {
            return directedState != null || "BAIP-001".equals(profile);
        }

        boolean consoleChat() {
            return console || (agentVersion != null && CONSOLE_VERSIONS.contains(agentVersion));
        }

        /**
         * When this stand-down began, for the expiry clock: the first wind-down of the current idle
         * stretch when there has been no conversation since it, else the state's own time.
         */
        Instant clockStart(Instant stateSince) {
            if (woundDownAt != null && lastConversation.isBefore(woundDownAt)) {
                return stateSince == null || woundDownAt.isBefore(stateSince) ? woundDownAt : stateSince;
            }
            return stateSince;
        }
    }

    /** A session the run decided on. */
    record Decision(Row row, Target target, Instant since) {
    }

    /**
     * What one run found and did.
     *
     * @param outcome   RAN, LOCKED (another run held the lock) or FAILED
     * @param planned   by target, what the rule selects after guards and caps
     * @param done      by target, what was changed (always empty in a dry run)
     * @param byAgent   agent → target → planned
     * @param excluded  guard → sessions the rule would have selected and a guard held back
     * @param deferred  target → sessions held for a later run by a cap
     * @param noted     facts that did not stop a transition (an acquisition request owed to a session suspended)
     * @param sessions  target → the public ids planned (at most 300 each)
     */
    public record Report(String outcome, boolean dryRun, String trigger, String startedAt, String finishedAt,
                         Map<String, Object> thresholds, Map<String, Integer> planned, Map<String, Integer> done,
                         Map<String, Map<String, Integer>> byAgent, Map<String, Integer> excluded,
                         Map<String, Integer> deferred, Map<String, Integer> noted, int failed,
                         Map<String, List<String>> sessions) {

        Map<String, Object> asMap() {
            var m = new LinkedHashMap<String, Object>();
            m.put("outcome", outcome);
            m.put("dryRun", dryRun);
            m.put("trigger", trigger);
            m.put("startedAt", startedAt);
            m.put("finishedAt", finishedAt);
            m.put("thresholds", thresholds);
            m.put("planned", planned);
            m.put("done", done);
            m.put("byAgent", byAgent);
            m.put("excluded", excluded);
            m.put("deferred", deferred);
            m.put("noted", noted);
            m.put("failed", failed);
            m.put("sessions", sessions);
            return m;
        }
    }

    private final SessionWindDownProperties properties;
    private final RetentionProperties retention;
    private final JdbcTemplate jdbc;
    private final AgentSessionService sessions;
    private final ObjectProvider<DirectedSessionService> directed;
    private final ObjectProvider<ConsoleCarriedSessions> console;
    private final AuditService audit;
    private final Clock clock;
    private final TransactionTemplate outer;
    private final TransactionTemplate each;
    private final MeterRegistry registry;
    private final Map<String, Counter> transitions = new ConcurrentHashMap<>();
    private final AtomicLong lastRunEpoch;
    private final AtomicReference<Report> lastReport = new AtomicReference<>();
    private final Map<String, AtomicLong> idleBeyond = new ConcurrentHashMap<>();

    public SessionWindDown(SessionWindDownProperties properties, RetentionProperties retention, JdbcTemplate jdbc,
                           AgentSessionService sessions, ObjectProvider<DirectedSessionService> directed,
                           ObjectProvider<ConsoleCarriedSessions> console, AuditService audit, Clock clock, PlatformTransactionManager transactions,
                           MeterRegistry registry) {
        this.properties = properties;
        this.retention = retention;
        this.jdbc = jdbc;
        this.sessions = sessions;
        this.directed = directed;
        this.console = console;
        this.audit = audit;
        this.clock = clock;
        this.outer = new TransactionTemplate(transactions);
        this.each = new TransactionTemplate(transactions);
        this.each.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.registry = registry;
        // Start-up counts as the last run, so the stalled alert measures from
        // the first moment a run was owed rather than from the epoch.
        this.lastRunEpoch = new AtomicLong(clock.instant().getEpochSecond());
        Gauge.builder("edrak.session.winddown.last.run.timestamp", lastRunEpoch, AtomicLong::get).baseUnit("seconds")
                .description("When the session wind-down last completed a run, dry or live (ADR-067); start-up until the first")
                .register(registry);
        Gauge.builder("edrak.session.winddown.interval", properties, p -> p.interval().toSeconds()).baseUnit("seconds")
                .description("The configured time between wind-down runs (ADR-067); the stalled alert is on twice this")
                .register(registry);
        Gauge.builder("edrak.session.winddown.enabled", properties, p -> p.enabled() ? 1 : 0)
                .description("1 when the wind-down schedule runs (ADR-067)").register(registry);
        Gauge.builder("edrak.session.winddown.dry.run", properties, p -> p.dryRun() ? 1 : 0)
                .description("1 when the wind-down schedule only plans and audits (ADR-067)").register(registry);
        for (var kind : List.of("active_idle", "suspended_expired", "directed_idle", "directed_expired", "closing_unsealed")) {
            var holder = new AtomicLong();
            idleBeyond.put(kind, holder);
            Gauge.builder("edrak.sessions.idle.beyond.threshold", holder, AtomicLong::get).tag("kind", kind)
                    .description("Open sessions past a wind-down threshold at the last run, whether or not a guard or "
                            + "cap held them back (ADR-067)")
                    .register(registry);
        }
        for (var target : Target.values()) {
            for (var mode : List.of("live", "dry_run")) {
                counter(target, mode);
            }
        }
        for (var outcome : List.of("RAN", "LOCKED", "FAILED")) {
            Counter.builder("edrak.session.winddown.runs").tag("outcome", outcome)
                    .description("Wind-down runs by outcome (ADR-067)").register(registry);
        }
    }

    private Counter counter(Target target, String mode) {
        return transitions.computeIfAbsent(target.name() + "/" + mode, k -> Counter.builder("edrak.session.winddown.transitions")
                .tag("kind", target.name().toLowerCase()).tag("mode", mode)
                .description("Sessions the wind-down changed (live) or would have changed (dry_run), by kind (ADR-067)")
                .register(registry));
    }

    /** The thresholds the configuration says, with the retention window standing in for an unset expiry. */
    public Settings configured() {
        return configured(properties.dryRun());
    }

    public Settings configured(boolean dryRun) {
        var expiry = properties.suspendedExpiry() != null ? properties.suspendedExpiry()
                : Duration.ofDays(retention.suspendedSessionDays());
        var directedExpiry = properties.directed().pausedExpiry() != null ? properties.directed().pausedExpiry() : expiry;
        return new Settings(dryRun, properties.idleAfter(), expiry, properties.maxSuspendPerRun(),
                properties.maxClosePerRun(), properties.maxClosingPerDay(), properties.directed().idleAfter(),
                directedExpiry, properties.closingExpiry());
    }

    public Report lastReport() {
        return lastReport.get();
    }

    /** One run with the configured thresholds. */
    public Report run(String trigger) {
        return run(configured(), trigger);
    }

    /** One run. Never throws: a failure is the report's outcome, and is logged. */
    public Report run(Settings settings, String trigger) {
        var started = clock.instant();
        Report report;
        try {
            report = outer.execute(status -> {
                var locked = Boolean.TRUE.equals(jdbc.queryForObject("select pg_try_advisory_xact_lock(hashtext(?))",
                        Boolean.class, LOCK_KEY));
                if (!locked) {
                    return null;
                }
                return sweep(settings, trigger, started);
            });
            if (report == null) {
                log.info("Session wind-down ({}): another run holds the lock; nothing done.", trigger);
                report = empty("LOCKED", settings, trigger, started);
            }
        } catch (RuntimeException failure) {
            log.warn("Session wind-down ({}) failed: {}", trigger, failure.toString(), failure);
            report = empty("FAILED", settings, trigger, started);
        }
        registry.counter("edrak.session.winddown.runs", "outcome", report.outcome()).increment();
        if (!"LOCKED".equals(report.outcome())) {
            lastReport.set(report);
        }
        return report;
    }

    private Report empty(String outcome, Settings settings, String trigger, Instant started) {
        return new Report(outcome, settings.dryRun(), trigger, started.toString(), clock.instant().toString(),
                settings.asMap(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), 0, Map.of());
    }

    private Report sweep(Settings settings, String trigger, Instant now) {
        var carried = carried();
        var rows = jdbc.query(SELECT + " where s.state in ('ACTIVE','INTERVENTION_PENDING','GOVERNANCE_PENDING',"
                + "'CAPABILITY_NEGOTIATION','SUSPENDED')", (rs, n) -> row(rs, carried));
        var excluded = new TreeMap<String, Integer>();
        var noted = new TreeMap<String, Integer>();
        var beyond = new LinkedHashMap<String, Long>(Map.of("active_idle", 0L, "suspended_expired", 0L,
                "directed_idle", 0L, "directed_expired", 0L, "closing_unsealed", 0L));
        var stands = new ArrayList<Decision>();
        for (var row : rows) {
            var decision = decide(row, settings, now);
            if (decision == null) {
                if (!row.directed() && !row.consoleChat() && row.state() != SessionState.ACTIVE
                        && row.state() != SessionState.SUSPENDED
                        && row.lastConversation().isBefore(now.minus(settings.idleAfter()))) {
                    // A pending sub-state waits on something; it is reported, not suspended.
                    excluded.merge("pending:" + row.state().name(), 1, Integer::sum);
                }
                continue;
            }
            beyond.merge(switch (decision.target()) {
                case SUSPEND -> "active_idle";
                case CLOSE, CLOSING -> "suspended_expired";
                case DIRECTED_PAUSE -> "directed_idle";
                case DIRECTED_CLOSE -> "directed_expired";
                case CLOSING_EMPTY, SEAL_LAPSED -> "closing_unsealed";
            }, 1L, Long::sum);
            var guard = guard(decision);
            if (guard != null) {
                excluded.merge(guard, 1, Integer::sum);
                continue;
            }
            if (decision.target() == Target.SUSPEND && row.acquisitionOwed()) {
                noted.merge("suspendedWithAcquisitionOwed", 1, Integer::sum);
            }
            stands.add(decision);
        }
        // CLOSING sessions: settled, never sealed. Their own budget of closes, so a
        // backlog of them never holds back a suspension's expiry, nor the reverse.
        var settles = new ArrayList<Decision>();
        for (var row : jdbc.query(SELECT + " where s.state = 'CLOSING'", (rs, n) -> row(rs, carried))) {
            var decision = decideClosing(row, settings, now);
            if (decision != null) {
                beyond.merge("closing_unsealed", 1L, Long::sum);
                settles.add(decision);
            }
        }
        beyond.forEach((k, v) -> idleBeyond.get(k).set(v));

        // Caps: the longest idle first; closures with nothing to seal before those a validator must seal.
        var deferred = new TreeMap<String, Integer>();
        var downs = stands.stream().filter(d -> !d.target().closes())
                .sorted(Comparator.comparing((Decision d) -> d.row().lastConversation())).toList();
        var closes = stands.stream().filter(d -> d.target().closes())
                .sorted(Comparator.comparing((Decision d) -> sealable(d) ? 1 : 0).thenComparing(Decision::since)).toList();
        var chosen = new ArrayList<Decision>();
        for (var d : downs) {
            if (chosen.size() < settings.maxSuspendPerRun()) {
                chosen.add(d);
            } else {
                deferred.merge(d.target().name(), 1, Integer::sum);
            }
        }
        var closingRoom = Math.max(0, settings.maxClosingPerDay() - closingInLastDay(now));
        var closed = 0;
        for (var d : closes) {
            if (closed >= settings.maxClosePerRun()) {
                deferred.merge(d.target().name(), 1, Integer::sum);
                continue;
            }
            if (sealable(d)) {
                if (closingRoom <= 0) {
                    deferred.merge(d.target().name() + ":dailyClosingCap", 1, Integer::sum);
                    continue;
                }
                closingRoom--;
            }
            chosen.add(d);
            closed++;
        }

        // Nothing to seal first (it costs no one anything), then the oldest lapse.
        settles.sort(Comparator.comparing((Decision d) -> d.target() == Target.CLOSING_EMPTY ? 0 : 1)
                .thenComparing(Decision::since));
        var settled = 0;
        for (var d : settles) {
            if (settled >= settings.maxClosePerRun()) {
                deferred.merge(d.target().name(), 1, Integer::sum);
                continue;
            }
            chosen.add(d);
            settled++;
        }

        var planned = new TreeMap<String, Integer>();
        var byAgent = new TreeMap<String, Map<String, Integer>>();
        var ids = new TreeMap<String, List<String>>();
        for (var d : chosen) {
            var t = d.target().name();
            planned.merge(t, 1, Integer::sum);
            byAgent.computeIfAbsent(d.row().agentId(), a -> new TreeMap<>()).merge(t, 1, Integer::sum);
            var list = ids.computeIfAbsent(t, k -> new ArrayList<>());
            if (list.size() < IDS_LISTED) {
                list.add(d.row().publicId());
            }
        }

        var done = new TreeMap<String, Integer>();
        var failed = 0;
        for (var d : chosen) {
            if (settings.dryRun()) {
                counter(d.target(), "dry_run").increment();
                continue;
            }
            try {
                var changed = Boolean.TRUE.equals(each.execute(status -> act(d, settings)));
                if (changed) {
                    done.merge(d.target().name(), 1, Integer::sum);
                    counter(d.target(), "live").increment();
                }
            } catch (RuntimeException failure) {
                failed++;
                log.warn("Session wind-down: {} → {} failed: {}", d.row().publicId(), d.target(), failure.toString());
            }
        }
        var report = new Report("RAN", settings.dryRun(), trigger, now.toString(), clock.instant().toString(),
                settings.asMap(), planned, done, byAgent, excluded, deferred, noted, failed, ids);
        each.executeWithoutResult(status -> audit.recordAllowed(CallerIdentity.system("edrakqi"), ACTION_RUN,
                "AGENT_SESSION", null, null, null, report.asMap()));
        lastRunEpoch.set(clock.instant().getEpochSecond());
        log.info("Session wind-down ({}{}): planned {}, done {}, excluded {}, deferred {}, noted {}, failed {}; by agent {}",
                trigger, settings.dryRun() ? ", DRY RUN" : "", planned, done, excluded, deferred, noted, failed, byAgent);
        return report;
    }

    /** Would this close send the session to a validator (CLOSING / AWAITING_SEAL)? */
    private static boolean sealable(Decision d) {
        return d.target() == Target.CLOSING
                || (d.target() == Target.DIRECTED_CLOSE && d.row().testimony() && "GIVEN".equals(d.row().consent()));
    }

    /** What the rule makes of one session, before guards and caps; null for nothing. */
    static Decision decide(Row row, Settings s, Instant now) {
        if (row.consoleChat()) {
            return null;
        }
        if (row.directed()) {
            if (row.directedState() == null) {
                return null;
            }
            switch (row.directedState()) {
                case "BRIEFED", "ACTIVE" -> {
                    if (row.state().isLive() && row.lastConversation().isBefore(now.minus(s.directedIdleAfter()))) {
                        return new Decision(row, Target.DIRECTED_PAUSE, row.lastConversation());
                    }
                }
                case "PAUSED", "CLOSING" -> {
                    var since = "PAUSED".equals(row.directedState()) ? row.clockStart(row.pausedAt()) : row.closingAt();
                    var cutoff = now.minus(s.directedPausedExpiry());
                    if (since != null && since.isBefore(cutoff) && row.lastConversation().isBefore(cutoff)) {
                        return new Decision(row, Target.DIRECTED_CLOSE, since);
                    }
                }
                default -> {
                }
            }
            return null;
        }
        if (row.state() == SessionState.ACTIVE && row.lastConversation().isBefore(now.minus(s.idleAfter()))) {
            return new Decision(row, Target.SUSPEND, row.lastConversation());
        }
        if (row.state() == SessionState.SUSPENDED) {
            var since = row.clockStart(row.suspendedAt());
            var cutoff = now.minus(s.suspendedExpiry());
            if (since != null && since.isBefore(cutoff) && row.lastConversation().isBefore(cutoff)) {
                return new Decision(row, row.testimony() ? Target.CLOSING : Target.CLOSE, since);
            }
        }
        return null;
    }

    /**
     * What becomes of a CLOSING session (fix 5); null for nothing. A directed interview's seal is its own
     * (BAIP-001) and a console chat's is the console's, so neither is touched. Nothing to seal settles at
     * once; testimony settles only once the session has waited {@code closingExpiry} since it closed, and
     * only when a closing expiry is set.
     */
    static Decision decideClosing(Row row, Settings s, Instant now) {
        if (row.state() != SessionState.CLOSING || row.consoleChat() || row.directed()) {
            return null;
        }
        var since = row.closedAt() == null ? row.lastConversation() : row.closedAt();
        if (!row.testimony()) {
            return new Decision(row, Target.CLOSING_EMPTY, since);
        }
        if (s.closingExpiry() != null && since.isBefore(now.minus(s.closingExpiry()))) {
            return new Decision(row, Target.SEAL_LAPSED, since);
        }
        return null;
    }

    /** The guard that holds a decision back, or null. */
    static String guard(Decision d) {
        var row = d.row();
        if (d.target() == Target.DIRECTED_PAUSE) {
            return null;
        }
        if (row.unacknowledged()) {
            return "unacknowledgedAsk";
        }
        if (row.granted()) {
            return "activeExecutionGrant";
        }
        if (d.target().closes() && row.acquisitionOwed()) {
            return "acquisitionOwed";
        }
        return null;
    }

    /** One transition, re-decided on the locked row: what was planned stands only if it still holds. */
    private boolean act(Decision planned, Settings settings) {
        var publicId = planned.row().publicId();
        var detail = new LinkedHashMap<String, Object>();
        detail.put("rule", "ADR-067");
        detail.put("target", planned.target().name());
        detail.put("lastConversation", planned.row().lastConversation().toString());
        detail.put("thresholds", settings.asMap());
        if (planned.target() == Target.DIRECTED_PAUSE || planned.target() == Target.DIRECTED_CLOSE) {
            var service = directed.getIfAvailable();
            if (service == null) {
                return false;
            }
            var fresh = reread(publicId);
            var now = clock.instant();
            var again = fresh == null ? null : decide(fresh, settings, now);
            if (again == null || again.target() != planned.target() || guard(again) != null) {
                return false;
            }
            return planned.target() == Target.DIRECTED_PAUSE
                    ? service.windDownPause(publicId, fresh.lastConversation(),
                            "nobody has spoken in the interview for " + human(settings.directedIdleAfter()), detail)
                    : service.windDownClose(publicId, REASON_DIRECTED_EXPIRED, detail);
        }
        if (planned.target() == Target.CLOSING_EMPTY || planned.target() == Target.SEAL_LAPSED) {
            var session = sessions.lockForWindDown(publicId);
            var fresh = reread(publicId);
            var again = fresh == null ? null : decideClosing(fresh, settings, clock.instant());
            if (again == null || again.target() != planned.target()) {
                return false;
            }
            detail.put("closedSince", again.since().toString());
            return sessions.settleClosing(session, detail);
        }
        var session = sessions.lockForWindDown(publicId);
        var fresh = reread(publicId);
        var now = clock.instant();
        var again = fresh == null ? null : decide(fresh, settings, now);
        if (again == null || guard(again) != null || again.target().closes() != planned.target().closes()) {
            return false;
        }
        if (again.target() == Target.SUSPEND) {
            sessions.suspendIdle(session, REASON_IDLE, fresh.lastConversation(), detail);
        } else {
            detail.put("target", again.target().name());
            detail.put("suspendedSince", again.since().toString());
            sessions.closeBySystem(session, REASON_EXPIRED, detail);
        }
        return true;
    }

    private Row reread(String publicId) {
        var carried = carried();
        var rows = jdbc.query(SELECT + " where s.public_id = ?", (rs, n) -> row(rs, carried), publicId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private int closingInLastDay(Instant now) {
        var n = jdbc.queryForObject("select count(*) from agent_session s where s.close_reason in (?, ?) "
                        + "and s.closed_at > ? and (s.state = 'CLOSING' or s.sealed_artifact_id is not null)",
                Integer.class, REASON_EXPIRED, REASON_DIRECTED_EXPIRED, Timestamp.from(now.minus(Duration.ofDays(1))));
        return n == null ? 0 : n;
    }

    /** P7D rather than PT168H, so a reader of the audit row sees the configured number. */
    static String iso(Duration d) {
        return !d.isZero() && d.toSeconds() % 86_400 == 0 ? "P" + d.toDays() + "D" : d.toString();
    }

    private static String human(Duration d) {
        return d.toHours() >= 48 ? d.toDays() + " days" : d.toHours() >= 1 ? d.toHours() + " hours" : d.toMinutes() + " minutes";
    }

    /**
     * Every open session with what the rule and its guards read. Last conversation: the later of the last
     * turn (spoken or recorded) and the last event the agent itself acknowledged (ACK, or lastAckSequence on
     * resume — never DELIVERED or POLICY, which are EdrakQi's), the open when there is neither.
     */
    static final String SELECT = """
            select s.public_id, s.agent_id, s.agent_version, s.state, s.context->>'profile' as profile,
                   d.state as directed_state, d.consent, d.paused_at, d.closing_at,
                   s.opened_at, s.suspended_at, s.wound_down_at, s.closed_at,
                   greatest(s.opened_at,
                            coalesce((select max(greatest(t.spoken_at, t.recorded_at)) from agent_session_turn t
                                      where t.session_id = s.id), s.opened_at),
                            coalesce((select max(e.acknowledged_at) from agent_session_event e
                                      where e.session_id = s.id and e.acknowledged_by in ('ACK', 'RESUME')), s.opened_at))
                       as last_conversation,
                   exists (select 1 from agent_session_turn t where t.session_id = s.id and t.role = 'HUMAN'
                           and t.composed_by is null) as testimony,
                   exists (select 1 from agent_session_event e where e.session_id = s.id and e.requires_ack
                           and e.acknowledged_at is null) as unacknowledged,
                   exists (select 1 from session_execution_grant g where g.session_id = s.id and g.revoked_at is null
                           and g.expires_at > now()) as granted,
                   exists (select 1 from acquisition_request r where r.state in ('OPEN', 'PROPOSED') and (
                              exists (select 1 from acquisition_delivery ad where ad.session_public_id = s.public_id
                                      and ad.request_public_id = r.public_id)
                              or exists (select 1 from agent_session_event e where e.session_id = s.id
                                      and e.event_type = 'INTERVENTION' and e.payload->>'type' = 'ACQUISITION_REQUEST'
                                      and (e.payload->'institutionalContext'->'knowledgeRefs') @> jsonb_build_array(r.public_id))))
                       as acquisition_owed
            from agent_session s
            left join directed_session d on d.session_id = s.id
            """;

    /** The sessions console chats carry, asked of the console (it owns its tables); none without a console. */
    private Set<String> carried() {
        var port = console.getIfAvailable();
        return port == null ? Set.of() : port.sessionIds();
    }

    private static Row row(ResultSet rs, Set<String> carried) throws SQLException {
        return new Row(rs.getString("public_id"), rs.getString("agent_id"), rs.getString("agent_version"),
                SessionState.valueOf(rs.getString("state")), rs.getString("profile"), rs.getString("directed_state"),
                rs.getString("consent"), carried.contains(rs.getString("public_id")), instant(rs, "opened_at"), instant(rs, "suspended_at"),
                instant(rs, "wound_down_at"), instant(rs, "paused_at"), instant(rs, "closing_at"),
                instant(rs, "last_conversation"), rs.getBoolean("testimony"), rs.getBoolean("unacknowledged"),
                rs.getBoolean("granted"), rs.getBoolean("acquisition_owed"), instant(rs, "closed_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        var ts = rs.getTimestamp(column);
        return ts == null ? null : ts.toInstant();
    }
}
