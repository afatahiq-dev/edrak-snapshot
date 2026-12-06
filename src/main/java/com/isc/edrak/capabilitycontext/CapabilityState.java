package com.isc.edrak.capabilitycontext;

/**
 * Where a capability stands (ADR-086). An ISC capability is PROPOSED, then
 * CONFIRMED or RETIRED; a builder block is ANNOUNCED, then CONFIRMED or
 * RETIRED. Only a person moves a row to CONFIRMED or RETIRED.
 */
public enum CapabilityState {
    PROPOSED,
    ANNOUNCED,
    CONFIRMED,
    RETIRED;

    /** C-06: where a capability may go from here, the one table for it. RETIRED is final. */
    public java.util.Set<CapabilityState> allowedTransitions() {
        return switch (this) {
            case PROPOSED, ANNOUNCED -> java.util.EnumSet.of(CONFIRMED, RETIRED);
            case CONFIRMED -> java.util.EnumSet.of(RETIRED);
            case RETIRED -> java.util.EnumSet.noneOf(CapabilityState.class);
        };
    }

    public boolean canTransitionTo(CapabilityState target) {
        return allowedTransitions().contains(target);
    }
}
