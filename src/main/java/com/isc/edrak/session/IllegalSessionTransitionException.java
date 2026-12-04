package com.isc.edrak.session;

public class IllegalSessionTransitionException extends RuntimeException implements SessionStateRefusal {

    private final String sessionId;
    private final SessionState state;

    public IllegalSessionTransitionException(String publicId, SessionState from, SessionState to) {
        super("Session " + publicId + " is " + from + " and cannot move to " + to + ".");
        this.sessionId = publicId;
        this.state = from;
    }

    /** A refusal that says more than the two states: why, and what to do instead. */
    public IllegalSessionTransitionException(String publicId, SessionState from, String message) {
        super(message);
        this.sessionId = publicId;
        this.state = from;
    }

    /** A refusal that names no session state. */
    public IllegalSessionTransitionException(String message) {
        this(null, null, message);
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
