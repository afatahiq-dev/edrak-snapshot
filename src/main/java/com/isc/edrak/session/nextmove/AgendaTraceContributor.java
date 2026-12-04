package com.isc.edrak.session.nextmove;

import java.util.List;
import java.util.Map;

/**
 * What else an agenda trace says of one agenda (audit backlog item 6): the moves retired when it was recorded — a
 * rotating move stopped after its shows or on a recorded outcome — each as a JSON object. {@link AgendaTrace} asks
 * every bean of this type and puts what they return, in order, in that turn's {@code retired}; with none, it is empty.
 */
public interface AgendaTraceContributor {

    /**
     * The moves retired at one agenda of a session: retired after the agenda before it was recorded, and before it was,
     * so it is the first agenda without them.
     *
     * @param sessionPublicId the session, SES-…
     * @param sequence        the agenda's {@code EDRAKQI_TURN} event sequence on the session's log — the
     *                        {@code agendaVersion} the wire handed the agent, never the agenda's count among the
     *                        session's agendas
     * @return the retired moves, never null; empty when none
     */
    List<Map<String, Object>> retiredAt(String sessionPublicId, long sequence);
}
