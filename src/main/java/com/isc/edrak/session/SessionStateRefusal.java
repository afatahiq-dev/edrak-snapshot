package com.isc.edrak.session;

/**
 * A refusal because of the state a session is in, saying which session and which state, so an agent branches on
 * them and not on a sentence (Labeeb, 13 November 2026: six sessions CLOSING for days, every resume and sync refused
 * in prose, retried hourly). {@link com.isc.edrak.mcp.CodedRefusals} renders it with a code:
 * {@code SESSION_NOT_RESUMABLE} for CLOSING and CLOSED, which no call of the agent's moves again, and
 * {@code SESSION_STATE_CONFLICT} for any other.
 */
public interface SessionStateRefusal {

    /** The session refused, or null when the refusal does not name one. */
    String sessionId();

    /** The state it was in, or null when the refusal is not about its state. */
    SessionState state();
}
