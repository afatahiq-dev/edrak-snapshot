package com.isc.edrak.governance;

/** Recorded outcome of an authority decision (section 6.1: validation_record). */
public enum ValidationDecision {
    APPROVE,
    REJECT,
    SUPERSEDE,
    ARCHIVE,
    /** ADR-081: its own agent withdrew a pending proposal on the person's word. Nobody decided it. */
    WITHDRAW
}
