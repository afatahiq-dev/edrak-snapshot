package com.isc.edrak.enrichment;

/**
 * Where an enrichment request stands. It moves forward only:
 * {@code PENDING → RUNNING → ANSWERED | FAILED}, or {@code PENDING → FAILED}
 * when it never ran (the queue was full, or a restart found it running), and
 * {@code REFUSED} is written as it is, never reached. V072's guard holds the
 * database to the same order.
 */
public enum EnrichmentStatus {
    /** Recorded and handed to the actors; nobody has asked the advisor yet. */
    PENDING,
    /** An actor is asking the advisor now. */
    RUNNING,
    /** The advisor answered and what could be read was proposed (possibly nothing). */
    ANSWERED,
    /** The advisor could not be asked, refused, answered in words nothing could read, or the request never ran. */
    FAILED,
    /** EdrakQi would not send the experience: it is above the enrichment ceiling. */
    REFUSED;

    public boolean isFinished() {
        return this == ANSWERED || this == FAILED || this == REFUSED;
    }
}
