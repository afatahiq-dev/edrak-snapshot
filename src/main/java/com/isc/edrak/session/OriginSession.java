package com.isc.edrak.session;

/**
 * The session a governed act is being performed in, for the duration of that
 * act (Architecture ruling R-C, 2026-10-01).
 *
 * <p>A conversation should contain the events belonging to its own cognitive
 * and governance context. Before this existed there was no way to say which
 * conversation an act happened in: {@code CanonicalChanged} carried the
 * aggregate and nothing about where it came from, so the governance routes
 * fell back on the proposer's credential subject and announced every act into
 * every open session of that principal. On 1 October one proposal reached 414
 * sessions, each told "a proposal made in this session awaits its authority",
 * which was false in 413 of them.
 *
 * <p>Ambient rather than a parameter on every signature, and deliberately so:
 * the alternative was threading a session through every write path in the
 * service layer, including the ones that have nothing to do with sessions.
 * This mirrors {@link com.isc.edrak.observability.CorrelationId}, which
 * carries the hub's correlation id the same way and is read at the same
 * chokepoint — {@link com.isc.edrak.outbox.OutboxRecorder}.
 *
 * <p><strong>Absence is meaningful and must stay meaningful.</strong> An act
 * with no origin session is not assigned one. It reaches the governance
 * surfaces — the review queue, the audit log — and no conversation. Guessing
 * the session (the subject's only live one, the most recently active one)
 * would reintroduce exactly the false provenance the ruling removes, and it
 * would be wrong most often for the agent that works several conversations at
 * once, which is the agent this matters for.
 */
public final class OriginSession {

    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

    private OriginSession() {
    }

    /** The session the current act is being performed in, or null when unknown. */
    public static String current() {
        return CURRENT.get();
    }

    /**
     * Runs {@code work} with the origin session bound, restoring whatever was
     * bound before. Nested binding is the normal case — a session tool calling
     * a service that records several events — and the inner one wins.
     *
     * @param sessionPublicId the session, or null to run with none bound
     */
    public static <T> T in(String sessionPublicId, java.util.function.Supplier<T> work) {
        var previous = CURRENT.get();
        if (sessionPublicId == null || sessionPublicId.isBlank()) {
            CURRENT.remove();
        } else {
            CURRENT.set(sessionPublicId);
        }
        try {
            return work.get();
        } finally {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        }
    }

    /** The same, for work that returns nothing. */
    public static void run(String sessionPublicId, Runnable work) {
        in(sessionPublicId, () -> {
            work.run();
            return null;
        });
    }
}
