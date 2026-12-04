package com.isc.edrak.session.nextmove;

import com.isc.edrak.session.AgentSession;
import com.isc.edrak.session.SessionEventType;
import com.isc.edrak.session.nextmove.EdrakQiTurn.Cause;
import com.isc.edrak.session.nextmove.EdrakQiTurn.NextMove;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What caused each move of an agenda, and which agenda it replaced (audit backlog item 6, part A, 3 November 2026).
 *
 * <p>Architecture's implementation audit (2 November 2026, workstream E): a move's refs carry the PAIN-, ENR- and SUG-
 * ids, but nothing said "this move changed because of ENR-x" — the link had to be inferred by diffing consecutive
 * {@code EDRAKQI_TURN} events. SES-00001231 (31 October): ENR-00001271 (SIMILAR_EXPERIENCES) was answered at 10:26:23
 * and the moves changed at 10:26:45 to PROPOSE_EXPERIENCE and HELIX_SUGGESTS citing SUG-00001674, and only a diff told
 * a reader why.
 *
 * <p>Each move now carries {@code causedBy}, worked out from what its builder read — the move's own refs are those
 * inputs — never guessed:
 * <ul>
 *   <li>a move unchanged from the previous recorded agenda (same kind, refs and mark) is {@code CARRIED} with that
 *       agenda's sequence, and nothing else;</li>
 *   <li>an ENR- among its refs is an ENRICHMENT, with when it was answered; a SUG- a SUGGESTION, with when it was
 *       filed; an intervention it rests on an EVENT (its sequence on the log); a turn of the conversation an EVENT
 *       with the turn's ref and when it was spoken; a governed record (PAIN-, KN-, EXP-, TXP-, SVC-…) a RECORD;</li>
 *   <li>the answer to "what happens next" ({@code CLOSE_WELL}, ANSWER_NEXT) rests on the person's last turn, which is
 *       what its builder reads;</li>
 *   <li>a new move after the conversation moved to another topic since the previous agenda also names that
 *       {@code CONVERSATION_TOPIC} event: the topic decides which moves belong;</li>
 *   <li>a new move none of whose inputs can be named is the RULE of the builder that made it
 *       ({@code closeComplete}, {@code closeWell}, …).</li>
 * </ul>
 * Newest first, at most {@value Cause#MOST}. Read only when an agenda is recorded (it changed), never on a sync that
 * finds the agenda as it was.
 */
final class MoveCauses {

    private static final Pattern RECORD_REF = Pattern.compile("^[A-Z]{2,6}-[0-9A-Za-z]+$");
    private static final Pattern UUID_REF = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    MoveCauses(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * The agenda recorded before: its sequence on the log, its number (the number of agendas the session recorded up
     * to it — stored as {@code agendaNumber}, or as {@code agendaVersion} on a row of this branch's first cut), what
     * its moves are known by, and what each was caused by as recorded.
     */
    record Previous(long sequence, long version, Set<String> identities, Map<String, List<Cause>> causes) {
    }

    /** What a move is known by, for whether it was carried: its kind, its objects and its mark. */
    static String identity(NextMove m) {
        return m.kind() + "|" + String.join(",", m.refs()) + "|" + (m.mark() == null ? "" : m.mark());
    }

    /** The agenda the session's log last recorded; null when it recorded none. */
    @SuppressWarnings("unchecked")
    Previous previous(AgentSession session) {
        var rows = jdbc.queryForList("""
                select sequence, coalesce(payload ->> 'agendaNumber', payload ->> 'agendaVersion') as version,
                       payload -> 'moves' as moves
                  from agent_session_event where session_id = ? and event_type = ?
                 order by sequence desc limit 1""", session.getId(), SessionEventType.EDRAKQI_TURN.name());
        if (rows.isEmpty()) {
            return null;
        }
        var row = rows.getFirst();
        var sequence = ((Number) row.get("sequence")).longValue();
        long version;
        if (row.get("version") != null) {
            version = Long.parseLong(String.valueOf(row.get("version")));
        } else {
            // Recorded before agendas were numbered: its number is its place among the session's agendas.
            var n = jdbc.queryForObject("select count(*) from agent_session_event where session_id = ? "
                    + "and event_type = ? and sequence <= ?", Long.class, session.getId(),
                    SessionEventType.EDRAKQI_TURN.name(), sequence);
            version = n == null ? 1 : n;
        }
        var identities = new LinkedHashSet<String>();
        var causes = new HashMap<String, List<Cause>>();
        List<Map<String, Object>> moves = row.get("moves") == null ? List.of()
                : json.readValue(String.valueOf(row.get("moves")), List.class);
        for (var m : moves) {
            var move = asMove(m);
            identities.add(identity(move));
            if (m.get("causedBy") instanceof List<?> l) {
                causes.put(identity(move), l.stream().filter(Map.class::isInstance)
                        .map(c -> asCause((Map<String, Object>) c)).toList());
            }
        }
        return new Previous(sequence, version, identities, causes);
    }

    /** A move as the log holds it, for what it is known by. */
    @SuppressWarnings("unchecked")
    static NextMove asMove(Map<String, Object> m) {
        var refs = m.get("refs") instanceof List<?> l ? l.stream().map(String::valueOf).toList() : List.<String>of();
        return new NextMove(String.valueOf(m.get("kind")), null, refs, List.of(), null,
                m.get("args") instanceof Map<?, ?> a ? (Map<String, Object>) a : null, List.of(),
                m.get("mark") == null ? null : String.valueOf(m.get("mark")));
    }

    static Cause asCause(Map<String, Object> c) {
        return new Cause(String.valueOf(c.get("kind")), c.get("ref") == null ? null : String.valueOf(c.get("ref")),
                c.get("sequence") instanceof Number n ? n.longValue() : null,
                c.get("at") == null ? null : String.valueOf(c.get("at")));
    }

    /**
     * Each move with what caused it.
     *
     * @param previous       the agenda recorded before, or null when there is none
     * @param topicFollowed  whether the moves were scoped to the conversation's current topic
     */
    List<NextMove> attribute(AgentSession session, List<NextMove> moves, Previous previous, boolean topicFollowed) {
        var fresh = moves.stream().filter(m -> previous == null || !previous.identities().contains(identity(m)))
                .toList();
        var known = fresh.isEmpty() ? Map.<String, Cause>of() : lookUp(session, fresh);
        var topic = fresh.isEmpty() || !topicFollowed || previous == null ? null : topicSince(session, previous);
        var out = new ArrayList<NextMove>(moves.size());
        for (var m : moves) {
            if (previous != null && previous.identities().contains(identity(m))) {
                out.add(m.withCausedBy(List.of(Cause.carried(previous.sequence()))));
                continue;
            }
            out.add(m.withCausedBy(causesOf(m, known, topic)));
        }
        return out;
    }

    /** One new move's causes, from what was looked up for its refs; its builder's rule when none is named. */
    private static List<Cause> causesOf(NextMove m, Map<String, Cause> known, Cause topic) {
        var causes = new ArrayList<Cause>();
        for (var ref : m.refs()) {
            var cause = known.get(ref);
            if (cause != null && !causes.contains(cause)) {
                causes.add(cause);
            }
        }
        if (SyncNextMove.CLOSE_WELL.equals(m.kind()) && m.args() != null
                && SyncNextMove.ANSWER_NEXT.equals(m.args().get("closing")) && known.get(LAST_HUMAN) != null) {
            causes.add(known.get(LAST_HUMAN));
        }
        if (topic != null) {
            causes.add(topic);
        }
        // Newest first; what has no time (a record) after what has.
        causes.sort(Comparator.comparing((Cause c) -> c.at() == null ? Instant.MIN : Instant.parse(c.at()))
                .reversed());
        if (causes.isEmpty()) {
            causes.add(Cause.rule(builder(m)));
        }
        return causes.size() > Cause.MOST ? List.copyOf(causes.subList(0, Cause.MOST)) : causes;
    }

    /**
     * What caused a move told in the live answer and never recorded (a RESUME_INITIATION, ADR-091): the records it
     * names — what the person left open elsewhere — looked up nowhere, so a sync's answer reads nothing more for it.
     */
    static List<Cause> unrecorded(NextMove m) {
        var causes = m.refs().stream().filter(r -> r != null && RECORD_REF.matcher(r).matches())
                .map(r -> new Cause(Cause.RECORD, r, null, null)).limit(Cause.MOST).toList();
        return causes.isEmpty() ? List.of(Cause.rule(builder(m))) : causes;
    }

    /** The name of the rule that built a move: its builder in {@link SyncNextMove}. */
    static String builder(NextMove m) {
        if (SyncNextMove.CLOSE_WELL.equals(m.kind()) && m.args() != null) {
            var closing = m.args().get("closing");
            if (SyncNextMove.COMPLETE.equals(closing)) {
                return "closeComplete";
            }
            if (SyncNextMove.SCOPE.equals(closing)) {
                return "closeScope";
            }
        }
        var parts = (m.kind() == null ? "" : m.kind()).toLowerCase(Locale.ROOT).split("_");
        var name = new StringBuilder(parts[0]);
        for (var i = 1; i < parts.length; i++) {
            if (!parts[i].isEmpty()) {
                name.append(Character.toUpperCase(parts[i].charAt(0))).append(parts[i].substring(1));
            }
        }
        return name.toString();
    }

    private static final String LAST_HUMAN = "\u0000last-human";

    /** What each ref of the new moves is, as the record says: one query per kind of ref. */
    private Map<String, Cause> lookUp(AgentSession session, List<NextMove> fresh) {
        var enrichments = new LinkedHashSet<String>();
        var suggestions = new LinkedHashSet<String>();
        var assessments = new LinkedHashSet<String>();
        var snapshots = new LinkedHashSet<String>();
        var others = new LinkedHashSet<String>();
        var out = new LinkedHashMap<String, Cause>();
        var answerNext = false;
        for (var m : fresh) {
            for (var ref : m.refs()) {
                if (ref == null || ref.isBlank()) {
                    continue;
                }
                if (ref.startsWith("ENR-")) {
                    enrichments.add(ref);
                } else if (ref.startsWith("SUG-")) {
                    suggestions.add(ref);
                } else if (ref.startsWith("CHA-")) {
                    assessments.add(ref);
                } else if (ref.startsWith("HYP-")) {
                    snapshots.add(ref);
                } else {
                    // A turn's ref is the agent's own and may look like anything: the turns are asked first.
                    others.add(ref);
                }
            }
            answerNext |= SyncNextMove.CLOSE_WELL.equals(m.kind()) && m.args() != null
                    && SyncNextMove.ANSWER_NEXT.equals(m.args().get("closing"));
        }
        if (!enrichments.isEmpty()) {
            jdbc.query("select public_id, coalesce(finished_at, requested_at) as at from enrichment_request "
                            + "where public_id = any(?)",
                    rs -> {
                        out.put(rs.getString(1), new Cause(Cause.ENRICHMENT, rs.getString(1), null,
                                iso(rs.getTimestamp(2))));
                    }, (Object) enrichments.toArray(String[]::new));
            enrichments.forEach(r -> out.putIfAbsent(r, new Cause(Cause.ENRICHMENT, r, null, null)));
        }
        if (!suggestions.isEmpty()) {
            jdbc.query("select public_id, created_at from helix_suggestion where public_id = any(?)",
                    rs -> {
                        out.put(rs.getString(1), new Cause(Cause.SUGGESTION, rs.getString(1), null,
                                iso(rs.getTimestamp(2))));
                    }, (Object) suggestions.toArray(String[]::new));
            suggestions.forEach(r -> out.putIfAbsent(r, new Cause(Cause.SUGGESTION, r, null, null)));
        }
        if (!assessments.isEmpty()) {
            // ADR-100 part A: EdrakQi's memory check of a Helix challenge, a record with when it was made.
            jdbc.query("select public_id, created_at from challenge_assessment where public_id = any(?)",
                    rs -> {
                        out.put(rs.getString(1), new Cause(Cause.RECORD, rs.getString(1), null,
                                iso(rs.getTimestamp(2))));
                    }, (Object) assessments.toArray(String[]::new));
            assessments.forEach(r -> out.putIfAbsent(r, new Cause(Cause.RECORD, r, null, null)));
        }
        if (!snapshots.isEmpty()) {
            // ADR-102 part C: the hypothesis snapshot an INVESTIGATE move was chosen from, with when it was weighed.
            jdbc.query("select public_id, created_at from pain_hypothesis_set where public_id = any(?)",
                    rs -> {
                        out.put(rs.getString(1), new Cause(Cause.RECORD, rs.getString(1), null,
                                iso(rs.getTimestamp(2))));
                    }, (Object) snapshots.toArray(String[]::new));
            snapshots.forEach(r -> out.putIfAbsent(r, new Cause(Cause.RECORD, r, null, null)));
        }
        if (!others.isEmpty()) {
            var array = others.toArray(String[]::new);
            var interventions = others.stream().filter(r -> UUID_REF.matcher(r).matches()).toArray(String[]::new);
            if (interventions.length > 0) {
                jdbc.query("""
                                select payload ->> 'interventionId', sequence, event_type, created_at
                                  from agent_session_event
                                 where session_id = ? and event_type = 'INTERVENTION'
                                   and payload ->> 'interventionId' = any(?)""",
                        rs -> {
                            out.put(rs.getString(1), new Cause(Cause.EVENT, rs.getString(3), rs.getLong(2),
                                    iso(rs.getTimestamp(4))));
                        }, session.getId(), interventions);
            }
            jdbc.query("select turn_ref, spoken_at from agent_session_turn where session_id = ? and turn_ref = any(?)",
                    rs -> {
                        out.putIfAbsent(rs.getString(1), new Cause(Cause.EVENT, rs.getString(1), null,
                                iso(rs.getTimestamp(2))));
                    }, session.getId(), array);
            // What is neither an intervention nor a turn of this conversation and is named like a governed record is
            // one (PAIN-, KN-, EXP-, TXP-, SVC-, a negotiation, a request, a vision statement…).
            others.stream().filter(r -> !out.containsKey(r) && RECORD_REF.matcher(r).matches())
                    .forEach(r -> out.put(r, new Cause(Cause.RECORD, r, null, null)));
        }
        if (answerNext) {
            jdbc.query("select turn_ref, spoken_at from agent_session_turn where session_id = ? and role = 'HUMAN' "
                            + "order by sequence desc limit 1",
                    rs -> {
                        out.put(LAST_HUMAN, new Cause(Cause.EVENT, rs.getString(1), null, iso(rs.getTimestamp(2))));
                    }, session.getId());
        }
        return out;
    }

    /** The topic shift written after the previous agenda, if the conversation moved since. */
    private Cause topicSince(AgentSession session, Previous previous) {
        var rows = jdbc.query("""
                        select sequence, created_at from agent_session_event
                         where session_id = ? and event_type = ? and sequence > ?
                         order by sequence desc limit 1""",
                (rs, n) -> new Cause(Cause.EVENT, SessionEventType.CONVERSATION_TOPIC.name(), rs.getLong(1),
                        iso(rs.getTimestamp(2))),
                session.getId(), SessionEventType.CONVERSATION_TOPIC.name(), previous.sequence());
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private static String iso(Timestamp t) {
        return t == null ? null : t.toInstant().toString();
    }
}
