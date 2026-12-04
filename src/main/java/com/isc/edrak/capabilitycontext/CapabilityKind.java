package com.isc.edrak.capabilitycontext;

/**
 * Who stands behind a capability in ISC's register (ADR-086).
 *
 * <p>{@link #ISC}: an enterprise capability ISC provides. A person proposes it
 * with its owner function, and a person of that function, or the Knowledge
 * Office, confirms it. {@link #BUILDER}: a building block a builder agent
 * announced (Labeeb's tools). An announcement never makes an ISC capability.
 */
public enum CapabilityKind {
    ISC,
    BUILDER
}
