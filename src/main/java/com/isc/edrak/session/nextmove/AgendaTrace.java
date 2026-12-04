package com.isc.edrak.session.nextmove;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.isc.edrak.session.AgentSession;
import com.isc.edrak.session.SessionEventType;
import com.isc.edrak.session.nextmove.EdrakQiTurn.Cause;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * A session's agendas in order, each with what caused its moves (audit backlog item 6, 3 November 2026): read from the
 * {@code EDRAKQI_TURN} events, so a trace needs no diffing. An agenda recorded before its moves carried
 * {@code causedBy} is numbered by its place and marked {@code derived}: its causes are not guessed ({@code causedBy}
 * null), and whether a move was new is told by comparing it with the agenda before — a fact of the log, not a cause.
 *
 * <p>The stored payload numbers the agenda {@code agendaNumber} / {@code previousAgendaNumber} (a row of this
 * branch's first cut, on EdrakDev only, as {@code agendaVersion} / {@code previousAgendaVersion}: both are read); the
 * trace's JSON keeps its names {@code agendaVersion} / {@code previousAgendaVersion} for that count, as the console
 * reads them. It is a person's read; an agent is never sent the count under that name ({@code TurnPayloads}).
 */
@Component
public class AgendaTrace {

    /** The most agendas one read returns. */
    public static final int MOST = 200;

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final ObjectProvider<AgendaTraceContributor> contributors;

    public AgendaTrace(JdbcTemplate jdbc, ObjectMapper json, ObjectProvider<AgendaTraceContributor> contributors) {
        this.jdbc = jdbc;
        this.json = json;
        this.contributors = contributors;
    }

    /**
     * The trace of one session's agendas.
     *
     * @param session the session, SES-…
     * @param turns   its agendas, oldest first
     */
    public record Trace(String session, List<Turn> turns) {
    }

    /**
     * One agenda.
     *
     * @param agendaVersion          its number among the session's agendas, from 1
     * @param previousAgendaVersion  the agenda it replaced; null for the first
     * @param previousAgendaSequence the sequence of the {@code EDRAKQI_TURN} it replaced; null for the first
     * @param sequence               the sequence of the {@code EDRAKQI_TURN} that recorded it — the
     *                               {@code agendaVersion} an agent was handed on the wire
     * @param at                     when it was recorded, ISO-8601
     * @param derived                true when it was recorded before moves carried their causes: its number is its
     *                               place, and its moves' causes are null
     * @param moves                  its moves, in rank order
     * @param retired                the moves retired at it, as {@link AgendaTraceContributor}s say; empty when none
     */
    public record Turn(long agendaVersion, Long previousAgendaVersion, Long previousAgendaSequence, long sequence,
                       String at, boolean derived, List<Move> moves, List<Map<String, Object>> retired) {
    }

    /**
     * One move of an agenda.
     *
     * @param kind     the move's kind
     * @param refs     the objects it is about
     * @param mark     what it is about beyond its refs, where it has one
     * @param isNew    whether it was not in the agenda before
     * @param causedBy what caused it (CARRIED when it was in the agenda before); null on a derived agenda
     */
    public record Move(String kind, List<String> refs, @JsonInclude(JsonInclude.Include.NON_NULL) String mark,
                       @JsonProperty("new") boolean isNew,
                       @JsonInclude(JsonInclude.Include.ALWAYS) List<Cause> causedBy) {
    }

    /**
     * The session's agendas from {@code from} (an agenda version, 1 by default), at most {@code limit} of them.
     */
    @SuppressWarnings("unchecked")
    public Trace of(AgentSession session, long from, int limit) {
        var first = Math.max(1, from);
        var most = Math.max(1, Math.min(MOST, limit));
        // The agenda before the first asked for is read too, to tell a derived agenda's new moves.
        var rows = jdbc.queryForList("""
                        select * from (
                            select sequence, created_at, payload -> 'moves' as moves,
                                   coalesce(payload ->> 'agendaNumber', payload ->> 'agendaVersion') as version,
                                   case when payload -> 'agendaNumber' is not null then payload ->> 'previousAgendaNumber'
                                        else payload ->> 'previousAgendaVersion' end as previous_version,
                                   payload ->> 'previousAgendaSequence' as previous_sequence,
                                   row_number() over (order by sequence) as n
                              from agent_session_event where session_id = ? and event_type = ?) t
                         where n >= ? order by n limit ?""",
                session.getId(), SessionEventType.EDRAKQI_TURN.name(), first - 1, most + 1);
        var turns = new ArrayList<Turn>();
        Set<String> before = null;
        Long beforeSequence = null;
        for (var row : rows) {
            var n = ((Number) row.get("n")).longValue();
            var sequence = ((Number) row.get("sequence")).longValue();
            List<Map<String, Object>> raw = row.get("moves") == null ? List.of()
                    : json.readValue(String.valueOf(row.get("moves")), List.class);
            var derived = row.get("version") == null;
            var version = derived ? n : Long.parseLong(String.valueOf(row.get("version")));
            var identities = raw.stream().map(m -> MoveCauses.identity(MoveCauses.asMove(m)))
                    .collect(Collectors.toSet());
            if (n >= first) {
                var moves = new ArrayList<Move>();
                for (var m : raw) {
                    var move = MoveCauses.asMove(m);
                    List<Cause> causes = derived || !(m.get("causedBy") instanceof List<?> l) ? null
                            : l.stream().filter(Map.class::isInstance)
                            .map(c -> MoveCauses.asCause((Map<String, Object>) c)).toList();
                    var isNew = causes != null
                            ? causes.stream().noneMatch(c -> Cause.CARRIED.equals(c.kind()))
                            : before == null || !before.contains(MoveCauses.identity(move));
                    moves.add(new Move(move.kind(), move.refs(), move.mark(), isNew, causes));
                }
                Long previousVersion = derived ? (n > 1 ? n - 1 : null) : number(row.get("previous_version"));
                Long previousSequence = derived ? beforeSequence : number(row.get("previous_sequence"));
                turns.add(new Turn(version, previousVersion, previousSequence, sequence,
                        row.get("created_at") instanceof java.sql.Timestamp t ? t.toInstant().toString()
                                : String.valueOf(row.get("created_at")),
                        derived, moves, retired(session.getPublicId(), sequence)));
                if (turns.size() >= most) {
                    break;
                }
            }
            before = identities;
            beforeSequence = sequence;
        }
        return new Trace(session.getPublicId(), turns);
    }

    /** What retired at the agenda the {@code EDRAKQI_TURN} at {@code sequence} recorded. */
    private List<Map<String, Object>> retired(String sessionPublicId, long sequence) {
        var out = new ArrayList<Map<String, Object>>();
        contributors.orderedStream().forEach(c -> {
            var retired = c.retiredAt(sessionPublicId, sequence);
            if (retired != null) {
                out.addAll(retired);
            }
        });
        return out;
    }

    private static Long number(Object v) {
        return v == null ? null : Long.valueOf(String.valueOf(v));
    }
}
