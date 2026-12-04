package com.isc.edrak.session;

import com.isc.edrak.governance.NotAuthorizedException;

/** A persistent relationship refused at the handshake (ARP-001 §5.2): the reason is the message. */
public class SessionRefusedException extends NotAuthorizedException implements SessionStateRefusal {

    private final String sessionId;
    private final SessionState state;

    public SessionRefusedException(String reason) {
        this(null, null, reason);
    }

    /** Refused because of the state the session is in. */
    public SessionRefusedException(String sessionId, SessionState state, String reason) {
        super(reason);
        this.sessionId = sessionId;
        this.state = state;
    }

    @Override
    public String sessionId() {
        return sessionId;
    }

    @Override
    public SessionState state() {
        return state;
    }
}
