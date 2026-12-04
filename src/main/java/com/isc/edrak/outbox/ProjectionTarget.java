package com.isc.edrak.outbox;

/** Derived stores fed from the canonical one (ADR-001). */
public enum ProjectionTarget {
    /** Semantic index (M3). */
    QDRANT,
    /**
     * The working-memory plane of the semantic index (ADR-033): the latest
     * proposed version of each experience, in the same collection as
     * {@link #QDRANT} under its own lifecycle. Tracked apart so that the
     * institutional counts keep their meaning and a missing working point is
     * still visible to the consistency check.
     */
    QDRANT_WORKING,
    /** Cognitive graph (M6). Declared here; no projector exists yet. */
    NEO4J
}
