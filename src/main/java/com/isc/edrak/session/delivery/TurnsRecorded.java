package com.isc.edrak.session.delivery;

import java.time.Instant;
import java.util.List;

/**
 * Turns were written to a conversation.
 *
 * <p>Raised inside the transaction that records them and handed on only after
 * it commits, like {@link SessionEventCommitted}, so a watcher is never shown
 * a turn that a rolled-back sync did not record.
 *
 * <p>This is <strong>not</strong> a session event and must not become one. A
 * turn is the agent telling EdrakQi what was said; the session event log is
 * EdrakQi speaking to the agent, and every row in it is something the agent is
 * expected to receive and may be asked to acknowledge. Putting the agent's own
 * sync back into that log would have the agent receive its own words and
 * discharge them. So this travels beside the log, to observers only.
 */
public record TurnsRecorded(String sessionPublicId, List<Turn> turns) {

    /** What a watcher is shown of one turn: no principal reference, ever. */
    public record Turn(int sequence, String role, String speakerFunction, String text, Instant spokenAt) {
    }
}
