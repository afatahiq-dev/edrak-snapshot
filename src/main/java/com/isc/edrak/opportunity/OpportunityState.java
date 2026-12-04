package com.isc.edrak.opportunity;

import java.util.Set;

/**
 * The opportunity's lifecycle (BAIP-001 §12A.2; ADR-057).
 *
 * <pre>
 * CANDIDATE ─(a person qualifies)─▶ QUALIFIED ─(delivered to Labeeb)─▶ OFFERED ─(Labeeb: a customer wants it)─▶ TAKEN_UP
 *   ─(a person hands the experience to the builder: BLD-)─▶ BUILD_REQUESTED ─(the build is done)─▶ BUILT
 * OFFERED | TAKEN_UP ─(Labeeb or the customer says no, with a reason)─▶ DECLINED
 * any but BUILT ─(a person withdraws it, with a reason)─▶ WITHDRAWN
 * </pre>
 */
public enum OpportunityState {
    CANDIDATE,
    QUALIFIED,
    OFFERED,
    TAKEN_UP,
    BUILD_REQUESTED,
    BUILT,
    DECLINED,
    WITHDRAWN;

    private static final Set<OpportunityState> ENDED = Set.of(BUILT, DECLINED, WITHDRAWN);

    public boolean ended() {
        return ENDED.contains(this);
    }

    /** Its demand is still counted and its wire shape refreshed: before it is offered to Labeeb. */
    public boolean refreshed() {
        return this == CANDIDATE || this == QUALIFIED;
    }
}
