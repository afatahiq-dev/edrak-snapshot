package com.isc.edrak.directed;

import com.isc.edrak.security.CallerIdentity;

/**
 * A script that plays the expert's side of a directed session (BAIP-001 §17,
 * ADR-058): the certification run's scripted expert. The directed session
 * owns the port and consults it only for a session admitted as a
 * certification run ({@link DirectedSession#isCertificationRun()}); every
 * other session never reaches it.
 *
 * <p>Every call is made inside the line's transaction, under the session's
 * row lock, so what the script writes (its cues, its observations) is ordered
 * with the turn, the guard's verdict and the directive.
 */
public interface DirectedScript {

    /** What the script decides for an agenda directive. */
    sealed interface Scripted permits Issue, RaceWith, Silent {
    }

    /** Issue this directive now (a scripted move: an unsafe directive, an outside suggestion, the agenda step's own). */
    record Issue(Directive directive) implements Scripted {
    }

    /** Race this composer against the HOLD and fallback timers of D-5, as a composed directive is (a scripted slow directive). */
    record RaceWith(DirectiveComposer composer) implements Scripted {
    }

    /** Issue nothing: the scripted outage (§15, B-12). The expert's words are on the record; no move is directed. */
    record Silent() implements Scripted {
    }

    /** The session opened as a certification run's own. */
    void opened(DirectedSession session, CallerIdentity caller);

    /** The agenda directive for the expert turn just recorded. Never null. */
    Scripted decide(DirectedSession session, DirectiveContext context);

    /** After every line the agent sent, whatever became of it (refused lines included). */
    void afterLine(DirectedSession session, UtteranceLine line, DirectedSessionService.LineResult result);
}
