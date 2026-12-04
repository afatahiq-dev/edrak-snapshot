package com.isc.edrak.negotiation;

import java.util.List;
import java.util.Set;

/**
 * Where a negotiation stands (fix 4, ADR-074).
 *
 * <pre>
 * OFFERED ─(a party counters)─▶ COUNTERED ─(EdrakQi revises: the next round)─▶ REVISED ─(a party counters)─▶ COUNTERED …
 * OFFERED | REVISED ─(every party agreed the same round)─▶ AGREED
 * any open state ─(a person withdraws it, with a reason)─▶ WITHDRAWN
 * any open state ─(no answer in time, or the round limit)─▶ EXPIRED
 * </pre>
 *
 * <p>AGREED is the agents' agreement, not ISC's: it proposes an experience
 * version, and a person confirms it or does not (ADR-004).
 */
public enum NegotiationState {
    OFFERED,
    COUNTERED,
    REVISED,
    AGREED,
    WITHDRAWN,
    EXPIRED;

    private static final Set<NegotiationState> OPEN = Set.of(OFFERED, COUNTERED, REVISED);

    /** The states in which a party may still move. */
    public static final List<String> OPEN_NAMES = List.of(OFFERED.name(), COUNTERED.name(), REVISED.name());

    public boolean open() {
        return OPEN.contains(this);
    }
}
