package com.isc.edrak.session;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A stored {@code EDRAKQI_TURN} payload as an agent may be sent it again — on a replay ({@code edrak.session_events},
 * {@code GET …/events}), a resume, the SSE stream's replay and the live push — so it reads exactly as the sync's answer
 * did under the session's protocol (review of audit backlog item 6, 3 November 2026).
 *
 * <p>The stored payload keeps what the agenda trace reads: {@code agendaNumber} (the per-session count of agendas,
 * 1, 2, 3…), {@code previousAgendaNumber}, {@code previousAgendaSequence}, and each move's {@code causedBy}. None of it
 * is the agent's under that name:
 * <ul>
 *   <li>under 1.1 the payload goes as it went before item 6 — none of those fields, and no move's {@code causedBy}
 *       (as {@code EdrakQiTurn.plain()} has the live answer);</li>
 *   <li>under 1.2 each move keeps {@code causedBy}, and {@code agendaVersion} / {@code previousAgendaVersion} mean what
 *       they mean on the live 1.2 answer: the sequence of the {@code EDRAKQI_TURN} event that recorded the agenda, and
 *       of the one it replaced. The count never reaches an agent under the name {@code agendaVersion}.</li>
 * </ul>
 * Rows recorded on this branch's first cut stored the count as {@code agendaVersion} / {@code previousAgendaVersion}
 * (EdrakDev only; never production): those names are stripped the same way. Every other event goes as stored.
 */
public final class TurnPayloads {

    /** The count of agendas, and the one before: the trace's, never the agent's. */
    public static final String AGENDA_NUMBER = "agendaNumber";
    public static final String PREVIOUS_AGENDA_NUMBER = "previousAgendaNumber";
    public static final String PREVIOUS_AGENDA_SEQUENCE = "previousAgendaSequence";
    /** The wire's names (sequences). On a stored row only as this branch's first cut wrote the count under them. */
    public static final String AGENDA_VERSION = "agendaVersion";
    public static final String PREVIOUS_AGENDA_VERSION = "previousAgendaVersion";
    public static final String CAUSED_BY = "causedBy";

    private static final Set<String> STORED_ONLY = Set.of(AGENDA_NUMBER, PREVIOUS_AGENDA_NUMBER,
            PREVIOUS_AGENDA_SEQUENCE, AGENDA_VERSION, PREVIOUS_AGENDA_VERSION);

    private TurnPayloads() {
    }

    /** The event's payload as the session's agent is sent it. */
    public static Map<String, Object> forAgent(AgentSessionEvent event, String protocolVersion) {
        return forAgent(event.getEventType(), event.getSequence(), event.getPayload(), protocolVersion);
    }

    /** The payload as the session's agent is sent it: as stored, unless it is an {@code EDRAKQI_TURN}. */
    public static Map<String, Object> forAgent(SessionEventType type, long sequence, Map<String, Object> payload,
                                               String protocolVersion) {
        if (type != SessionEventType.EDRAKQI_TURN || payload == null) {
            return payload;
        }
        var compact = EdrakSelfDefinition.compact(protocolVersion);
        var out = new LinkedHashMap<String, Object>(payload.size() + 2);
        var changed = false;
        for (var e : payload.entrySet()) {
            if (STORED_ONLY.contains(e.getKey())) {
                changed = true;
                continue;
            }
            if (!compact && "moves".equals(e.getKey()) && e.getValue() instanceof List<?> moves) {
                var plain = withoutCauses(moves);
                changed |= plain != moves;
                out.put(e.getKey(), plain);
                continue;
            }
            out.put(e.getKey(), e.getValue());
        }
        if (compact) {
            out.put(AGENDA_VERSION, sequence);
            if (payload.get(PREVIOUS_AGENDA_SEQUENCE) instanceof Number previous) {
                out.put(PREVIOUS_AGENDA_VERSION, previous.longValue());
            }
            return out;
        }
        return changed ? out : payload;
    }

    /** The moves without {@code causedBy}; the same list when none carries it. */
    private static List<?> withoutCauses(List<?> moves) {
        if (moves.stream().noneMatch(m -> m instanceof Map<?, ?> map && map.containsKey(CAUSED_BY))) {
            return moves;
        }
        var out = new ArrayList<Object>(moves.size());
        for (var m : moves) {
            if (m instanceof Map<?, ?> map && map.containsKey(CAUSED_BY)) {
                var copy = new LinkedHashMap<Object, Object>(map);
                copy.remove(CAUSED_BY);
                out.add(copy);
            } else {
                out.add(m);
            }
        }
        return out;
    }
}
