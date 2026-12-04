package com.isc.edrak.pain;

/**
 * Where an edge's claim comes from (ISC Ontology v1 §6, ruling M).
 *
 * <ul>
 *   <li>{@link #ASSERTED}: grounded in a person's verbatim statement or other
 *       admissible source. The source establishes that the assertion was
 *       made, not that it is institutionally true: it enters PROPOSED and
 *       becomes CONFIRMED only by the affected areas' confirmers.</li>
 *   <li>{@link #INFERRED}: derived by a named, versioned rule. Ephemeral and
 *       non-canonical; never stored as a row, never confirmed, and never fed
 *       to another inference.</li>
 *   <li>{@link #OBSERVED}: episode counts, never causes (ADR-013).</li>
 *   <li>{@link #LEARNED}: through a confirmed learning.</li>
 * </ul>
 *
 * <p><strong>This cut writes {@link #ASSERTED} only</strong>; the database
 * refuses anything else ({@code ck_pain_relationship_asserted_only}). The
 * other values are declared so the column's vocabulary is the specification's
 * and a later cut widens a constraint rather than an enum.
 */
public enum RelationProvenance {
    ASSERTED,
    INFERRED,
    OBSERVED,
    LEARNED
}
