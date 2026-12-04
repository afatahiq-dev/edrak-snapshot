package com.isc.edrak.negotiation;

/** EdrakQi composed a candidate draft (fix 4, ADR-074); the negotiation opens on it. */
public record CandidateComposed(CandidateDraft draft, String opportunityRef, String composedBy) {
}
