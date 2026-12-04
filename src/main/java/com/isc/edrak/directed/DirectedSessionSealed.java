package com.isc.edrak.directed;

/**
 * A directed session was sealed, or a sealed one was withdrawn (ADR-057).
 * Published inside the transaction that did it; demand is re-counted after
 * that commit, asynchronously, because demand is counted from sealed sessions
 * only (BAIP-001 §12A.1).
 *
 * @param state {@code SEALED} or {@code WITHDRAWN}
 */
public record DirectedSessionSealed(String sessionPublicId, String objectiveRef, String state) {
}
