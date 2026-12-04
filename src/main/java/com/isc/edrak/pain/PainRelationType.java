package com.isc.edrak.pain;

/**
 * The relation types of {@code isc.pain} version 1 this cut admits (ISC
 * Ontology v1 §4.1; ADR-046 amendment 1).
 *
 * <p>The authoritative definition is the {@code ontology_relation_type} row
 * (V070); this enum mirrors it so code can name a type, and an edge's foreign
 * key to that row is what keeps the two honest. Defining a type, or a new
 * version of the ontology, is the wildcard authority's act (§5) and arrives by
 * migration, never from a conversation or an agent.
 *
 * <p>Held, not declared: {@code CORE_OF} (Pain → Pain) and
 * {@code MOVES_PAIN_TO} (causal; never asserted by an agent, §9). Adding either
 * is a later amendment.
 *
 * <p>An edge records {@link #ONTOLOGY_ID} and {@link #ONTOLOGY_VERSION} beside
 * its type when proposed and keeps them for life: it is immutable under the
 * semantics it was confirmed under, and a new ontology version never silently
 * reinterprets it.
 */
public enum PainRelationType {

    /** The person meets this pain inside this experience. Pain → Experience. */
    FELT_IN(Direction.PAIN_TO_EXPERIENCE),
    /** The pain begins as the person leaves this experience. Pain → Experience. */
    FELT_LEAVING(Direction.PAIN_TO_EXPERIENCE),
    /** The pain is met as the person enters this experience. Pain → Experience. */
    FELT_ENTERING(Direction.PAIN_TO_EXPERIENCE),
    /**
     * This experience is built to remove this pain. Experience → Pain. Its
     * confirm evidence is ECD-001 gate 2 (§7).
     */
    REMOVES(Direction.EXPERIENCE_TO_PAIN);

    public static final String ONTOLOGY_ID = "isc.pain";
    public static final int ONTOLOGY_VERSION = 1;

    /** Which end the edge starts from. The row is stored pain-first either way. */
    public enum Direction {
        PAIN_TO_EXPERIENCE,
        EXPERIENCE_TO_PAIN
    }

    private final Direction direction;

    PainRelationType(Direction direction) {
        this.direction = direction;
    }

    public Direction direction() {
        return direction;
    }

    /** {@code PAIN} or {@code EXPERIENCE}, as {@code ontology_relation_type.domain_kind}. */
    public String domainKind() {
        return direction == Direction.PAIN_TO_EXPERIENCE ? "PAIN" : "EXPERIENCE";
    }

    /** {@code PAIN} or {@code EXPERIENCE}, as {@code ontology_relation_type.range_kind}. */
    public String rangeKind() {
        return direction == Direction.PAIN_TO_EXPERIENCE ? "EXPERIENCE" : "PAIN";
    }
}
