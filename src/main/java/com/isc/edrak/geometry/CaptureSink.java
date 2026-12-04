package com.isc.edrak.geometry;

/**
 * Where a finished capture goes.
 *
 * <p>An interface for one reason, and it is a test reason worth stating: the
 * property that matters about capture is <em>what</em> it records — the full
 * vector, the norm, the frozen profile's identity, the exact scores in rank
 * order, one point per turn and never a concatenation of turns. Asserting that
 * through a database would test PostgreSQL. Asserting it here tests the
 * evidence.
 */
interface CaptureSink {

    /**
     * Takes a capture. Must not throw, must not block, and must not make the
     * caller wait: the caller is a person's question going past.
     */
    void submit(GeometryCapture capture);
}
