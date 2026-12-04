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
    RETIRED
}
