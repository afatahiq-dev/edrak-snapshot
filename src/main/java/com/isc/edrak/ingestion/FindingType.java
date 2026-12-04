package com.isc.edrak.ingestion;

/** What screening noticed about a proposal (section 8). */
public enum FindingType {
    /** The identical claim is already in canonical memory. */
    DUPLICATE,
    /** A confirmed claim covers the same ground and says something different. */
    CONTRADICTION
}
