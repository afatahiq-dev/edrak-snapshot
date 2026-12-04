package com.isc.edrak.session;

/** The event types of ARP-001 §12. WP1 writes SESSION_CONTROL; WP2 and later write the rest. */
public enum SessionEventType {
    CONTEXT_UPDATE,
    INTERVENTION,
    /** A governance act performed in THIS session (ruling R-C, 2026-10-01). */
    GOVERNANCE_ACTION,
    /**
     * A governance act performed somewhere else that bears on an object this
     * session touched (ruling R-C, 2026-10-01).
     *
     * <p>A distinct type, and that is the whole point of it. A
     * {@code GOVERNANCE_ACTION} is a statement about this conversation: the
     * proposal you made, the decision on your object. Until 1 October an act
     * performed in one session was written as a local GOVERNANCE_ACTION into
     * every open session of the same principal, so an agent reading its own
     * log could not tell an act it had performed from an act it had merely
     * been near. This type carries {@code sourceSession} and says, in its
     * name, that it happened elsewhere.
     */
    EXTERNAL_GOVERNANCE_NOTICE,
    CAPABILITY_UPDATE,
    SESSION_CONTROL,
    /**
     * EdrakQi's turn in a relationship session (owner, 19 October 2026): the next move it directed in the answer
     * to a sync, written to the log only when the agenda changed, so a reader of the conversation sees "EdrakQi:
     * …" after the person's words instead of a receipt. Never asks for an acknowledgement: the answer that carried
     * it was the delivery. {@link com.isc.edrak.session.nextmove.SyncNextMove}.
     */
    EDRAKQI_TURN,
    /**
     * The conversation moved to another topic (ADR-079, 22 October 2026, after SES-00000995): EdrakQi tells the agent
     * what the conversation is about now — {@code subject}, {@code since} (the turn sequence it began at),
     * {@code version}, {@code previousSubject}, {@code reason} (PERSON_SAID or JUDGEMENTS), {@code cue},
     * {@code evidenceTurnRef}. Written once per shift, never asks for an acknowledgement.
     * {@link com.isc.edrak.session.topic.ConversationTopics}.
     */
    CONVERSATION_TOPIC,
    /**
     * A person at ISC granted the access this session's agent asked for (ADR-049 amendment 2, decision 8): the account
     * exists and waits for its password. Carries {@code requestId}, {@code username}, {@code handleHint} and
     * {@code note}, and never the link: anyone who reads the conversation could take it from the log. The agent calls
     * {@code edrak.get_access_link} with the requestId for the single-use link and sends it to that person only; never
     * a password. Written again when a person reissues the link (the last one voided), never asks for an
     * acknowledgement.
     * {@link com.isc.edrak.channel.AccessRequests}.
     */
    ACCESS_GRANTED,
    /*
     * The directed session (BAIP-001 §9.2, ADR-055). Written only into a
     * session held under the BAIP-001 profile; the directed stream names
     * each SSE event after its type (brief, directive, guard, map, objective,
     * error), and MCP carries them as notifications/edrak/directive.
     */
    /** The package for the session: the objective, the map so far, the Operating Constitution pinned. */
    BRIEF,
    /** The next move EdrakQi directs (§7.2). */
    DIRECTIVE,
    /**
     * {@code say.intent} while the conversation model writes it (§9.2,
     * ADR-056): SSE event {@code directive.delta}. Provisional; never a
     * directive. The {@code directive} event that follows is the move.
     */
    DIRECTIVE_DELTA,
    /** The objective guard's verdict on one turn (§8). */
    GUARD,
    /** A JSON Patch (RFC 6902) on the decomposition map (§5.2). */
    MAP,
    /** Progress against the exit criteria (§6.3). */
    OBJECTIVE,
    /** A refusal, with its reason and remedy (§16, EOC-001 art. 13). */
    ERROR,
    /**
     * An outside suggestion landed in the session's suggestion pool (BAIP-001
     * §13, ADR-057): SSE event {@code suggestion}. Never a directive and never
     * evidence; a later PUT_SUGGESTION may put it to the expert.
     */
    SUGGESTION,
    /**
     * A certification run's cue (BAIP-001 §17, ADR-058): written only into a
     * certification run's own directed session. EdrakQi plays the scripted
     * expert: the cue says what the expert says (for the agent to relay as an
     * expert utterance), or what happens next (an interruption, an operator
     * instruction, a dropped stream, an outage). SSE event {@code certification}.
     */
    CERTIFICATION
}
