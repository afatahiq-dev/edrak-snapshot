package com.isc.edrak.session.winddown;

import java.util.Set;

/**
 * The wind-down's question to the console (ADR-067): which relationship
 * sessions a console chat carries. Those are the console's to close, and the
 * wind-down leaves them alone. The console answers it from its own tables;
 * the core never reads them.
 */
public interface ConsoleCarriedSessions {

    /** The public ids of every relationship session a console chat (open or closed) writes to. */
    Set<String> sessionIds();
}
