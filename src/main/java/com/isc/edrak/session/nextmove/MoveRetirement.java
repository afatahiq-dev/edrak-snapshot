package com.isc.edrak.session.nextmove;

import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.review.ExperienceFacets;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.AgentSession;
import com.isc.edrak.session.SessionEventType;
import com.isc.edrak.session.settled.ConversationDigests;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The loop ends on a recorded outcome, not by rotation (Architecture's implementation audit, 2 November 2026,
 * workstream E, item 6 part B). "In SES-00001231 HELIX_SUGGESTS rotated through SUG-00001674 to SUG-00001679 for
 * about an hour (10:26–11:25) with no person-side outcome recorded." {@link SyncNextMove}'s set-aside gives each
 * suggestion its turns and lets the next one take the slot, so one enrichment request's suggestions came round one
 * after another and nothing ever said the asking was over.
 *
 * <p><strong>A move retires.</strong> For the rotating, advisory kinds below, a move retires for the rest of the
 * conversation when it was in {@code max-shows} delivered agendas, or as soon as its outcome is on the record — and
 * the next object of its kind takes the slot. "Shown" is what the record holds of delivery: an {@code EDRAKQI_TURN}
 * event is written only for an agenda the sync answered with (the answer that carried it was its delivery; it never
 * asks for an acknowledgement), so a move's shows are the number of the session's {@code EDRAKQI_TURN} events whose
 * moves carry it.
 * <ul>
 *   <li>{@code HELIX_SUGGESTS}, per suggestion (SUG-): MAX_SHOWS; OUTCOME_AFFIRMED / OUTCOME_DECLINED /
 *       OUTCOME_NOT_HEARD when {@code edrak.suggestion_outcome} recorded one from this conversation (ADR-053
 *       amendments); SUPERSEDED when its enrichment request retired. Per enrichment request (ENR-, all its
 *       suggestions together): MAX_SHOWS ({@code helix-enrichment-max-shows}); ALL_RETIRED once every suggestion it
 *       brought has retired here.</li>
 *   <li>{@code PROPOSE_EXPERIENCE}, per object (a pain, or Helix's SUG-): MAX_SHOWS; OUTCOME_PROPOSED once an
 *       experience was proposed from this conversation after it was shown; a SUG-'s suggestion outcome.</li>
 *   <li>{@code RECOGNISE_SIMILAR_PAIN}, per pain: MAX_SHOWS (no outcome of its own is recorded).</li>
 *   <li>{@code RESOLVED_ELSEWHERE}, per pain: MAX_SHOWS (as many as RECOGNISE_SIMILAR_PAIN); once a solution from this
 *       conversation answers the pain the move is not offered.</li>
 *   <li>{@code STRENGTHEN_PAIN} (ADR-103 amendment 1), per pain: MAX_SHOWS (as many as RECOGNISE_SIMILAR_PAIN); once
 *       the pain is confirmed, or reworded and weighed again, the move is not offered.</li>
 *   <li>{@code CONFIRM_PERSONA} (ADR-103 amendment 1a), per pain and Helix's suggested version of the audience it names
 *       ({@code PAIN-…@PSN-… v<n>}): MAX_SHOWS (as many as RECOGNISE_SIMILAR_PAIN); once the audience is confirmed, or a
 *       newer definition is proposed, the move is not offered.</li>
 *   <li>{@code INVESTIGATE} (ADR-100 part A), per suggestion (SUG-), or — a steered move (ADR-102 part C) — per
 *       question ({@code SUG-…|FOCUS|evidence}, ADR-103 part A): MAX_SHOWS (as many as a Helix suggestion,
 *       {@code helix-suggests-max-shows}); OUTCOME_AFFIRMED / OUTCOME_DECLINED / OUTCOME_NOT_HEARD when the expert's
 *       answer was recorded on it from this conversation; OUTCOME_&lt;KIND&gt; when {@code edrak.record_answer}
 *       linked an answer to it here. Retiring here is per conversation; whether the question is asked in the
 *       expert's next conversation is {@link SyncNextMove}'s (answered for the pain in any conversation; NOT_HEARD and
 *       NEEDS_MORE_INVESTIGATION are no answer). "Shown" is delivery: no acknowledgement by the agent is recorded
 *       (none exists in the protocol); an answer recorded on the move is the evidence it was asked.</li>
 *   <li>{@code JUDGE_ALTERNATIVES} (ADR-100 part C), per experience's waiting alternatives (known by its first DAL-):
 *       MAX_SHOWS ({@code judge-alternatives-max-shows}). No outcome of its own is recorded here: once a person
 *       chooses, the experience no longer waits and the move is not offered.</li>
 *   <li>{@code LANDSCAPE}, per gap: MAX_SHOWS (a filled gap leaves the landscape; nothing records it as such).</li>
 *   <li>{@code FILL_FACET}, per experience and facet: OUTCOME_COVERED when the experience's readiness no longer lacks
 *       the facet; MAX_SHOWS only when configured (default 0: ADR-088's facet rounds already bound it).</li>
 *   <li>{@code RESOLVE_CONTRADICTION}, per contradiction (its first turn): MAX_SHOWS; OUTCOME_RESOLVED when the
 *       conversation's digest no longer holds it.</li>
 * </ul>
 * Never {@code CLOSE_WELL}, {@code ANSWER_INTERVENTION}, nor any move the protocol requires (a negotiation's answer,
 * a resume, an unrecorded-words ask, an expert-pain probe, a vision ask, an explanation, a solution): those keep their
 * own rules.
 *
 * <p><strong>The stop is recorded, once.</strong> Each retirement is one {@code move_retirement} row per move
 * identity per conversation (V152, idempotent on its unique key) and one {@code MOVE_RETIRED} audit row. It is
 * internal: never an {@code agent_session_event}, so the agent neither receives nor reads it back — the agent sees
 * only that the move is gone from the next agenda, as for a set-aside move, which the protocol never announced
 * either. The console's agenda trace reads it ({@link #retiredAt}).
 *
 * <p><strong>Counted from when it was installed.</strong> Only agendas delivered at or after the moment retirement
 * began on this database count as shows — when the migration that created {@code move_retirement} ran (read from
 * Flyway's history once), or {@code edrak.session.moves.retire.count-from} — so the first deploy does not retire at
 * once every move that stood in three agendas of a long-lived conversation's past. Failing both, the application's
 * start.
 *
 * <p><strong>Bounded.</strong> At most {@code max-sessions} conversations' tallies are kept (least recently used dropped
 * first); a dropped one is rebuilt from the record — the {@code move_retirement} rows and the delivered agendas — on its
 * next sync, to the same counts.
 *
 * <p>{@code edrak.session.moves.retire.enabled=false}: nothing is retired or recorded, and the moves rotate as before.
 */
@Component
public class MoveRetirement implements AgendaTraceContributor {

    private static final Logger log = LoggerFactory.getLogger(MoveRetirement.class);

    /** The audit action, and what the trace and the record call a retirement. */
    public static final String MOVE_RETIRED = "MOVE_RETIRED";
    public static final String MAX_SHOWS = "MAX_SHOWS";
    public static final String SUPERSEDED = "SUPERSEDED";
    public static final String ALL_RETIRED = "ALL_RETIRED";
    public static final String OUTCOME = "OUTCOME_";
    static final String OBJECT_AGENT_SESSION = "AGENT_SESSION";
    static final String RETIRED_BY = "edrakqi-next-move";

    /** The kinds that retire: rotating and advisory. Never CLOSE_WELL, never a move the protocol requires. */
    static final Set<String> RETIRING = Set.of(SyncNextMove.HELIX_SUGGESTS, SyncNextMove.PROPOSE_EXPERIENCE,
            SyncNextMove.RECOGNISE_SIMILAR_PAIN, SyncNextMove.RESOLVED_ELSEWHERE, SyncNextMove.STRENGTHEN_PAIN,
            SyncNextMove.CONFIRM_PERSONA,
            SyncNextMove.LANDSCAPE, SyncNextMove.FILL_FACET,
            SyncNextMove.RESOLVE_CONTRADICTION, SyncNextMove.INVESTIGATE, SyncNextMove.JUDGE_ALTERNATIVES);
    private static final String ENR = "ENR-";
    private static final String SUG = "SUG-";

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final MoveRetirementProperties properties;
    private final ObjectProvider<NextMoveGround> ground;
    private final ObjectProvider<ConversationDigests> digests;
    private final ObjectProvider<AuditService> audit;
    private final MeterRegistry meters;
    private final Clock clock;

    /** The description Flyway gives the migration that created {@code move_retirement}, whatever its number. */
    static final String INSTALLED_BY = "a move retires on a recorded outcome";

    /**
     * Per session: what its delivered agendas showed, and what retired — the most recently used
     * {@code max-sessions} of them (review finding 4); every access under the map's own lock.
     */
    private final Map<String, Tally> tallies;
    /** When this application started: the cut-off when neither the property nor Flyway's history says. */
    private final Instant started;
    /** The first moment whose delivered agendas count; worked out once. */
    private volatile Instant countFrom;

    @Autowired
    public MoveRetirement(JdbcTemplate jdbc, ObjectMapper json, MoveRetirementProperties properties,
                          ObjectProvider<NextMoveGround> ground, ObjectProvider<ConversationDigests> digests,
                          ObjectProvider<AuditService> audit, MeterRegistry meters, Clock clock) {
        this.jdbc = jdbc;
        this.json = json;
        this.properties = properties;
        this.ground = ground;
        this.digests = digests;
        this.audit = audit;
        this.meters = meters;
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.started = this.clock.instant();
        var most = properties == null || properties.maxSessions() == null
                ? MoveRetirementProperties.DEFAULT_MAX_SESSIONS : properties.maxSessions();
        this.tallies = java.util.Collections.synchronizedMap(new LinkedHashMap<>(256, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Tally> eldest) {
                return size() > most;
            }
        });
    }

    /**
     * The first moment whose delivered agendas count as shows: {@code count-from} when set; else when the migration
     * that created {@code move_retirement} was installed here; else when this application started.
     */
    Instant countFrom() {
        var known = countFrom;
        if (known != null) {
            return known;
        }
        Instant from = properties == null ? null : properties.countFrom();
        if (from == null) {
            try {
                var installed = jdbc.query("""
                                select installed_on at time zone current_setting('TimeZone') from flyway_schema_history
                                where description = ? and success order by installed_rank limit 1""",
                        (rs, n) -> rs.getTimestamp(1), INSTALLED_BY);
                from = installed.isEmpty() || installed.getFirst() == null ? null
                        : installed.getFirst().toInstant();
            } catch (RuntimeException unread) {
                log.warn("When move retirement was installed was not read; counting from this start: {}",
                        unread.getMessage());
            }
        }
        countFrom = from == null ? started : from;
        return countFrom;
    }

    /** How many sessions' tallies are held now. */
    int tallied() {
        return tallies.size();
    }

    /** One move as the record showed it. */
    static final class Shown {
        final String kind;
        final List<String> refs;
        int shows;
        Instant firstAt;

        Shown(String kind, List<String> refs) {
            this.kind = kind;
            this.refs = List.copyOf(refs);
        }
    }

    /**
     * One retirement, as recorded.
     *
     * @param agendaSequence the sequence of the last {@code EDRAKQI_TURN} read when it retired (stored in
     *                       {@code move_retirement.agenda_version}): the next agenda recorded is the first without it
     */
    record Retired(String key, String kind, List<String> refs, String reason, int shows, String outcomeRef,
                   long agendaSequence, Instant at) {
    }

    /** One session's tally: the agendas read so far, each move's shows, the suggestions per request, what retired. */
    static final class Tally {
        long after;
        final Map<String, Shown> shown = new LinkedHashMap<>();
        /** Per ENR-: the suggestions it brought (all of them, read once), and those this conversation was shown. */
        final Map<String, Set<String>> brought = new HashMap<>();
        final Map<String, Set<String>> shownOf = new HashMap<>();
        final Map<String, Retired> retired = new LinkedHashMap<>();
    }

    // ── the one call SyncNextMove makes ───────────────────────────────────

    /**
     * The pass with every retired move set aside, so the next object of its kind takes the slot; the pass as given
     * when retirement is absent, off, or could not be worked out (it never costs the sync its answer).
     */
    static SyncNextMove.Pass screen(ObjectProvider<MoveRetirement> source, AgentSession session,
                                    SyncNextMove.Pass pass) {
        var retirement = source == null ? null : source.getIfAvailable();
        return retirement == null ? pass : retirement.apply(session, pass);
    }

    SyncNextMove.Pass apply(AgentSession session, SyncNextMove.Pass pass) {
        if (!Boolean.TRUE.equals(properties.enabled()) || session == null || pass == null) {
            return pass;
        }
        try {
            var tally = tally(session.getPublicId());
            synchronized (tally) {
                read(session, tally);
                decide(session, tally);
                return widen(pass, tally);
            }
        } catch (RuntimeException failure) {
            log.warn("{}: what retired was not worked out; the moves rotate as before: {}", session.getPublicId(),
                    failure.getMessage());
            return pass;
        }
    }

    // ── what the record showed ────────────────────────────────────────────

    /** The session's tally, rebuilt from the record when it is not held (never held, or dropped). */
    private Tally tally(String sessionPublicId) {
        var held = tallies.get(sessionPublicId);
        if (held != null) {
            return held;
        }
        // Read outside the map's lock; when two syncs race, the first one kept wins.
        var loaded = load(sessionPublicId);
        synchronized (tallies) {
            var raced = tallies.get(sessionPublicId);
            if (raced != null) {
                return raced;
            }
            tallies.put(sessionPublicId, loaded);
            return loaded;
        }
    }

    private Tally load(String sessionPublicId) {
        var tally = new Tally();
        jdbc.query("""
                        select move_key, kind, refs::text as refs, reason, shows, outcome_ref, agenda_version, retired_at
                        from move_retirement where session_public_id = ? order by retired_at, move_key""",
                rs -> {
                    tally.retired.put(rs.getString("move_key"), new Retired(rs.getString("move_key"),
                            rs.getString("kind"), strings(rs.getString("refs")), rs.getString("reason"),
                            rs.getInt("shows"), rs.getString("outcome_ref"), rs.getLong("agenda_version"),
                            rs.getTimestamp("retired_at").toInstant()));
                }, sessionPublicId);
        return tally;
    }

    /**
     * The agendas delivered since the last read, from {@link #countFrom()} on: each move of a retiring kind counted
     * once per agenda.
     */
    @SuppressWarnings("unchecked")
    private void read(AgentSession session, Tally tally) {
        var rows = jdbc.queryForList("select sequence, created_at, payload -> 'moves' as moves from agent_session_event "
                        + "where session_id = ? and event_type = ? and sequence > ? and created_at >= ? "
                        + "order by sequence",
                session.getId(), SessionEventType.EDRAKQI_TURN.name(), tally.after, Timestamp.from(countFrom()));
        for (var row : rows) {
            var sequence = ((Number) row.get("sequence")).longValue();
            var at = row.get("created_at") instanceof Timestamp t ? t.toInstant() : clock.instant();
            tally.after = Math.max(tally.after, sequence);
            List<Object> moves;
            try {
                moves = row.get("moves") == null ? List.of()
                        : json.readValue(String.valueOf(row.get("moves")), List.class);
            } catch (RuntimeException unreadable) {
                continue;
            }
            var counted = new HashSet<String>();
            for (var m : moves) {
                if (!(m instanceof Map<?, ?> move) || !(move.get("kind") instanceof String kind)
                        || !RETIRING.contains(kind)) {
                    continue;
                }
                var refs = move.get("refs") instanceof List<?> l
                        ? l.stream().map(String::valueOf).toList() : List.<String>of();
                var key = identity(kind, refs, move.get("mark") instanceof String s ? s : null,
                        move.get("args") instanceof Map<?, ?> a ? (Map<String, Object>) a : null);
                if (key == null) {
                    continue;
                }
                count(tally, counted, key, kind, refs, at);
                if (SyncNextMove.HELIX_SUGGESTS.equals(kind)) {
                    var enr = refs.stream().filter(r -> r.startsWith(ENR)).findFirst().orElse(null);
                    if (enr != null) {
                        count(tally, counted, SyncNextMove.HELIX_SUGGESTS + "|" + enr, kind, List.of(enr), at);
                        tally.shownOf.computeIfAbsent(enr, k -> new LinkedHashSet<>()).add(refs.getFirst());
                    }
                }
            }
        }
    }

    private static void count(Tally tally, Set<String> counted, String key, String kind, List<String> refs,
                              Instant at) {
        if (!counted.add(key)) {
            return;
        }
        var shown = tally.shown.computeIfAbsent(key, k -> new Shown(kind, refs));
        shown.shows++;
        if (shown.firstAt == null) {
            shown.firstAt = at;
        }
    }

    /**
     * What a move is known by here: its kind and primary object, as {@link SyncNextMove#key} names it — except that a
     * Helix suggestion is one move whatever facet it is about. Null for a move with nothing to know it by.
     */
    static String identity(String kind, List<String> refs, String mark, Map<String, Object> args) {
        if (SyncNextMove.LANDSCAPE.equals(kind) && mark != null) {
            return kind + "|" + mark;
        }
        if (refs.isEmpty()) {
            return null;
        }
        // ADR-103 part A (audit A-9): a steered INVESTIGATE move retires per question (SUG-…|FOCUS|evidence), not per
        // suggestion: three shows of one focus leave the suggestion's other questions askable.
        if (SyncNextMove.INVESTIGATE.equals(kind) && args != null && args.get("rationale") instanceof Map<?, ?>
                && args.get("questionKey") instanceof String questionKey && !questionKey.isBlank()) {
            return kind + "|" + questionKey;
        }
        // ADR-103 amendment 1a: per pain and Helix's suggested version of the audience it names, as SyncNextMove.key.
        if (SyncNextMove.CONFIRM_PERSONA.equals(kind) && mark != null) {
            return kind + "|" + refs.getFirst() + "@" + mark;
        }
        if (SyncNextMove.FILL_FACET.equals(kind)) {
            var facet = mark;
            if (facet == null && args != null && args.get("concepts") instanceof List<?> concepts) {
                facet = concepts.stream().map(String::valueOf).filter(c -> c.startsWith(ExperienceFacets.TAG_PREFIX))
                        .map(c -> c.substring(ExperienceFacets.TAG_PREFIX.length())).findFirst().orElse(null);
            }
            return kind + "|" + refs.getFirst() + (facet == null ? "" : "#" + facet);
        }
        return kind + "|" + refs.getFirst();
    }

    // ── what retires ──────────────────────────────────────────────────────

    private void decide(AgentSession session, Tally tally) {
        // Shown enough.
        for (var e : List.copyOf(tally.shown.entrySet())) {
            var key = e.getKey();
            var shown = e.getValue();
            if (tally.retired.containsKey(key)) {
                continue;
            }
            var max = enrichment(key) ? properties.helixEnrichmentMaxShows() : properties.maxShows(shown.kind);
            if (max > 0 && shown.shows >= max) {
                retire(session, tally, key, shown, MAX_SHOWS, null);
            }
        }
        suggestionOutcomes(session, tally);
        experienceProposed(session, tally);
        facetsCovered(session, tally);
        contradictionsResolved(session, tally);
        // An enrichment request retired: each of its suggestions shown here retires with it.
        for (var enr : List.copyOf(tally.shownOf.keySet())) {
            var key = SyncNextMove.HELIX_SUGGESTS + "|" + enr;
            if (!tally.retired.containsKey(key)) {
                continue;
            }
            for (var sug : tally.shownOf.get(enr)) {
                var sugKey = SyncNextMove.HELIX_SUGGESTS + "|" + sug;
                if (!tally.retired.containsKey(sugKey) && tally.shown.containsKey(sugKey)) {
                    retire(session, tally, sugKey, tally.shown.get(sugKey), SUPERSEDED, enr);
                }
            }
        }
        // Every suggestion of a request retired: the request has.
        for (var enr : List.copyOf(tally.shownOf.keySet())) {
            var key = SyncNextMove.HELIX_SUGGESTS + "|" + enr;
            if (tally.retired.containsKey(key)) {
                continue;
            }
            var all = brought(tally, enr);
            if (!all.isEmpty() && all.stream()
                    .allMatch(s -> tally.retired.containsKey(SyncNextMove.HELIX_SUGGESTS + "|" + s))) {
                retire(session, tally, key, tally.shown.get(key), ALL_RETIRED, null);
            }
        }
    }

    private static boolean enrichment(String key) {
        return key.startsWith(SyncNextMove.HELIX_SUGGESTS + "|" + ENR);
    }

    /** The shown, unretired moves of one kind. */
    private static List<Map.Entry<String, Shown>> open(Tally tally, String kind) {
        return tally.shown.entrySet().stream()
                .filter(e -> e.getValue().kind.equals(kind) && !tally.retired.containsKey(e.getKey()))
                .toList();
    }

    /** ADR-053: an outcome recorded on a suggestion from this conversation ends it — AFFIRMED, DECLINED, NOT_HEARD. */
    private void suggestionOutcomes(AgentSession session, Tally tally) {
        var asking = new ArrayList<Map.Entry<String, Shown>>();
        asking.addAll(open(tally, SyncNextMove.HELIX_SUGGESTS).stream().filter(e -> !enrichment(e.getKey())).toList());
        asking.addAll(open(tally, SyncNextMove.PROPOSE_EXPERIENCE).stream()
                .filter(e -> e.getValue().refs.getFirst().startsWith(SUG)).toList());
        // ADR-100 part A: the expert's answer to Helix's challenge is recorded on the suggestion.
        asking.addAll(open(tally, SyncNextMove.INVESTIGATE).stream()
                .filter(e -> e.getValue().refs.getFirst().startsWith(SUG)).toList());
        if (asking.isEmpty()) {
            return;
        }
        var refs = asking.stream().map(e -> e.getValue().refs.getFirst()).distinct().toArray(String[]::new);
        var outcomes = new HashMap<String, String[]>();
        jdbc.query("""
                        select s.public_id, o.outcome, coalesce(o.resulting_ref, o.turn_ref) as ref
                        from helix_suggestion_outcome o join helix_suggestion s on s.id = o.suggestion_id
                        where s.public_id = any(?) and o.session_public_id = ?
                        order by o.recorded_at""",
                rs -> {
                    outcomes.putIfAbsent(rs.getString(1), new String[]{rs.getString(2), rs.getString(3)});
                }, refs, session.getPublicId());
        // ADR-100 parts A+B: the expert's revision, refinement or reaffirmation from this conversation that names the
        // challenge (its SUG- among causedBy) is the answer too, and the record it made is why the move retired.
        var answered = new HashMap<String, String[]>();
        jdbc.query("""
                        select c.ref, a.kind, a.result from (
                            select caused_by, kind, pain_public_id || '/v' || version as result, recorded_at
                            from pain_version_cause where session_public_id = ?
                            union all
                            select caused_by, 'REAFFIRMATION', public_id, recorded_at
                            from pain_reaffirmation where session_public_id = ?) a,
                        lateral jsonb_array_elements_text(a.caused_by) c(ref)
                        where c.ref = any(?)
                        order by a.recorded_at""",
                rs -> {
                    answered.putIfAbsent(rs.getString(1), new String[]{rs.getString(2), rs.getString(3)});
                }, session.getPublicId(), session.getPublicId(), refs);
        // ADR-103 part A: an answer edrak.record_answer linked to the move in this conversation retires it — its own
        // question (by key) or, for a move not steered, its suggestion. NEEDS_MORE_INVESTIGATION too, here: the
        // expert cannot answer it now; it closes nothing in the next conversation.
        var linked = new HashMap<String, String[]>();
        jdbc.query("""
                        select suggestion_ref, question_key, kind, public_id from move_answer
                        where session_public_id = ? order by recorded_at, public_id""",
                rs -> {
                    var answer = new String[]{rs.getString(3), rs.getString(4)};
                    if (rs.getString(2) != null) {
                        linked.putIfAbsent(SyncNextMove.INVESTIGATE + "|" + rs.getString(2), answer);
                    }
                    if (rs.getString(1) != null) {
                        linked.putIfAbsent(SyncNextMove.INVESTIGATE + "|" + rs.getString(1), answer);
                    }
                }, session.getPublicId());
        for (var e : asking) {
            var ref = e.getValue().refs.getFirst();
            var outcome = outcomes.get(ref);
            if (SyncNextMove.INVESTIGATE.equals(e.getValue().kind) && !answered.containsKey(ref)
                    && linked.containsKey(e.getKey())) {
                var a = linked.get(e.getKey());
                retire(session, tally, e.getKey(), e.getValue(), OUTCOME + a[0], a[1]);
                continue;
            }
            // The expert's own record (a new pain version or a PRA-) is the answer that matters to the chain: it wins
            // over an outcome noted on the suggestion in the same pass, so the retirement names what changed.
            if (SyncNextMove.INVESTIGATE.equals(e.getValue().kind) && answered.containsKey(ref)) {
                var a = answered.get(ref);
                retire(session, tally, e.getKey(), e.getValue(), OUTCOME + a[0], a[1]);
            } else if (outcome != null) {
                retire(session, tally, e.getKey(), e.getValue(), OUTCOME + outcome[0], outcome[1]);
            }
        }
    }

    /** ADR-088: an experience proposed from this conversation after the ask was shown answers it. */
    private void experienceProposed(AgentSession session, Tally tally) {
        var asking = open(tally, SyncNextMove.PROPOSE_EXPERIENCE);
        if (asking.isEmpty()) {
            return;
        }
        var since = asking.stream().map(e -> e.getValue().firstAt).min(Instant::compareTo).orElse(Instant.EPOCH);
        var proposed = jdbc.query("""
                        select result_public_id, invoked_at from tool_invocation
                        where session_public_id = ? and tool_name = 'edrak.propose_experience'
                          and result_public_id is not null and invoked_at >= ?
                        order by invoked_at limit 1""",
                (rs, n) -> new Object[]{rs.getString(1), rs.getTimestamp(2).toInstant()},
                session.getPublicId(), Timestamp.from(since));
        if (proposed.isEmpty()) {
            return;
        }
        var at = (Instant) proposed.getFirst()[1];
        for (var e : asking) {
            if (!e.getValue().firstAt.isAfter(at)) {
                retire(session, tally, e.getKey(), e.getValue(), OUTCOME + "PROPOSED", (String) proposed.getFirst()[0]);
            }
        }
    }

    /** ADR-088: a facet the experience's readiness no longer lacks is covered. Unknown readiness decides nothing. */
    private void facetsCovered(AgentSession session, Tally tally) {
        var asking = open(tally, SyncNextMove.FILL_FACET);
        var source = ground == null ? null : ground.getIfAvailable();
        if (asking.isEmpty() || source == null) {
            return;
        }
        var read = source.of(session.getPublicId());
        if (read == null) {
            return;
        }
        for (var e : asking) {
            var key = e.getKey();
            var hash = key.indexOf('#');
            if (hash < 0) {
                continue;
            }
            var experience = e.getValue().refs.getFirst();
            var code = key.substring(hash + 1);
            var missing = read.facets().get(experience);
            if (missing != null && missing.stream().noneMatch(f -> code.equals(f.code()))) {
                retire(session, tally, key, e.getValue(), OUTCOME + "COVERED", experience);
            }
        }
    }

    /** The conversation's digest no longer holds the contradiction: the person said which answer holds. */
    private void contradictionsResolved(AgentSession session, Tally tally) {
        var asking = open(tally, SyncNextMove.RESOLVE_CONTRADICTION);
        var source = digests == null ? null : digests.getIfAvailable();
        if (asking.isEmpty() || source == null) {
            return;
        }
        var settled = source.settled(session,
                session.getClearance() == null ? Classification.INTERNAL : session.getClearance(), false);
        if (settled == null) {
            return;
        }
        for (var e : asking) {
            var first = e.getValue().refs.getFirst();
            if (settled.contradictions().stream().noneMatch(c -> c.turnRefs() != null && c.turnRefs().contains(first))) {
                retire(session, tally, e.getKey(), e.getValue(), OUTCOME + "RESOLVED", null);
            }
        }
    }

    /** Every suggestion an enrichment request brought, read once per request. */
    private Set<String> brought(Tally tally, String enr) {
        return tally.brought.computeIfAbsent(enr, k -> new LinkedHashSet<>(jdbc.queryForList(
                "select public_id from helix_suggestion where enrichment_ref = ? order by public_id", String.class,
                k)));
    }

    /** Records the retirement once — the row, then its audit — and keeps it. */
    private void retire(AgentSession session, Tally tally, String key, Shown shown, String reason, String outcomeRef) {
        var refs = shown == null ? List.<String>of() : shown.refs;
        var kind = shown == null ? SyncNextMove.HELIX_SUGGESTS : shown.kind;
        var shows = shown == null ? 0 : shown.shows;
        var retired = new Retired(key, kind, refs, reason, shows, outcomeRef, tally.after, clock.instant());
        tally.retired.put(key, retired);
        int written;
        try {
            written = jdbc.update("""
                            insert into move_retirement (id, session_id, session_public_id, move_key, kind, refs, reason,
                                shows, outcome_ref, agenda_version, retired_at)
                            values (?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?, ?)
                            on conflict (session_public_id, move_key) do nothing""",
                    UUID.randomUUID(), session.getId(), session.getPublicId(), key, kind, json.writeValueAsString(refs),
                    reason, shows, outcomeRef, retired.agendaSequence(), Timestamp.from(retired.at()));
        } catch (RuntimeException failed) {
            // Kept in memory all the same: the move stays retired on this node rather than circling again.
            log.warn("{}: the retirement of {} was not recorded: {}", session.getPublicId(), key, failed.getMessage());
            return;
        }
        if (written == 0) {
            return;
        }
        if (meters != null) {
            meters.counter("edrak.sync.next_move.retired", "kind", kind,
                    "reason", reason.startsWith(OUTCOME) ? "OUTCOME" : reason).increment();
        }
        var auditor = audit == null ? null : audit.getIfAvailable();
        if (auditor == null) {
            return;
        }
        try {
            var detail = new LinkedHashMap<String, Object>();
            detail.put("session", session.getPublicId());
            detail.put("kind", kind);
            detail.put("refs", refs);
            detail.put("reason", reason);
            detail.put("shows", shows);
            if (outcomeRef != null) {
                detail.put("outcomeRef", outcomeRef);
            }
            detail.put("agendaSequence", retired.agendaSequence());
            auditor.recordRead(CallerIdentity.system(RETIRED_BY), MOVE_RETIRED, OBJECT_AGENT_SESSION, session.getId(),
                    session.getPublicId(), null, detail);
        } catch (RuntimeException unaudited) {
            log.warn("{}: the retirement of {} was not audited: {}", session.getPublicId(), key,
                    unaudited.getMessage());
        }
    }

    // ── what the moves no longer carry ────────────────────────────────────

    /** The pass with each retired move set aside — for a request, each suggestion it brought. */
    private SyncNextMove.Pass widen(SyncNextMove.Pass pass, Tally tally) {
        if (tally.retired.isEmpty()) {
            return pass;
        }
        var aside = new HashSet<>(pass.aside());
        Map<String, Integer> seen = pass.seen();
        for (var key : tally.retired.keySet()) {
            if (enrichment(key)) {
                var enr = key.substring(key.indexOf('|') + 1);
                brought(tally, enr).forEach(s -> aside.add(SyncNextMove.HELIX_SUGGESTS + "|" + s));
                tally.shownOf.getOrDefault(enr, Set.of()).forEach(s -> aside.add(SyncNextMove.HELIX_SUGGESTS + "|" + s));
                continue;
            }
            aside.add(key);
            if (key.startsWith(SyncNextMove.FILL_FACET + "|")) {
                // ADR-088's rotation brings a set-aside facet back while it has rounds left: a retired one has none.
                if (seen == pass.seen()) {
                    seen = new HashMap<>(pass.seen());
                }
                seen.put(SyncNextMove.ROUND_MARK + key, Integer.MAX_VALUE / 2);
            }
        }
        return new SyncNextMove.Pass(aside, pass.scope(), pass.topic(), seen, pass.agentTurns(), pass.initiations());
    }

    // ── the console's agenda trace ────────────────────────────────────────

    /**
     * What retired at the agenda the {@code EDRAKQI_TURN} at {@code sequence} recorded: the moves recorded retired
     * after the agenda before it and before it ({@code move_retirement.agenda_version} holds a sequence), so this
     * agenda was the first without them. Oldest first.
     */
    @Override
    public List<Map<String, Object>> retiredAt(String sessionPublicId, long sequence) {
        if (sessionPublicId == null) {
            return List.of();
        }
        var before = jdbc.queryForObject("""
                select coalesce(max(e.sequence), 0) from agent_session_event e
                join agent_session s on s.id = e.session_id
                where s.public_id = ? and e.event_type = ? and e.sequence < ?""", Long.class, sessionPublicId,
                SessionEventType.EDRAKQI_TURN.name(), sequence);
        return jdbc.query("""
                        select kind, refs::text as refs, reason, shows, outcome_ref, retired_at from move_retirement
                        where session_public_id = ? and agenda_version >= ? and agenda_version < ?
                        order by retired_at, move_key""",
                (rs, n) -> {
                    var out = new LinkedHashMap<String, Object>();
                    out.put("kind", rs.getString("kind"));
                    out.put("refs", strings(rs.getString("refs")));
                    out.put("reason", rs.getString("reason"));
                    out.put("shows", rs.getInt("shows"));
                    out.put("outcomeRef", rs.getString("outcome_ref"));
                    out.put("at", rs.getTimestamp("retired_at").toInstant().toString());
                    return (Map<String, Object>) out;
                }, sessionPublicId, before == null ? 0L : before, sequence);
    }

    /** Forget a session's tally (a test, or a session the record changed under). */
    void forget(String sessionPublicId) {
        tallies.remove(sessionPublicId);
    }

    @SuppressWarnings("unchecked")
    private List<String> strings(String jsonArray) {
        try {
            return jsonArray == null ? List.of()
                    : ((List<Object>) json.readValue(jsonArray, List.class)).stream().map(String::valueOf).toList();
        } catch (RuntimeException unreadable) {
            return List.of();
        }
    }
}
