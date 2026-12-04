package com.isc.edrak.outbox;

/**
 * Events canonical writes emit (specification section 18.1).
 *
 * <p>Only the events Edrak actually produces today are listed. The assembly,
 * episode and learning events of section 18.1 arrive with the milestones that
 * produce them; declaring them now would be a contract nothing honours.
 */
public enum EventType {

    SOURCE_REGISTERED(false),
    INGESTION_COMPLETED(false),
    /** A proposal exists. Not projected: proposals are not memory (ADR-004). */
    KNOWLEDGE_PROPOSED(false),
    // Standing rules (owner, 18 October 2026): a sealed conversation re-opens the evaluation of what cites it,
    // and a rule's life is on the outbox like every governed record's.
    CONVERSATION_SEALED(false),
    STANDING_RULE_PROPOSED(false),
    STANDING_RULE_CONFIRMED(false),
    STANDING_RULE_SUSPENDED(false),
    STANDING_RULE_RETIRED(false),
    KNOWLEDGE_CONFIRMED(true),
    KNOWLEDGE_SUPERSEDED(true),
    KNOWLEDGE_REJECTED(true),
    KNOWLEDGE_ARCHIVED(true),
    /** Its own agent withdrew a proposal on the person's word (ADR-081). Not projected: proposals never are. */
    KNOWLEDGE_WITHDRAWN(false),

    /** A capability reference was cached; the graph draws it as a node. */
    CAPABILITY_REGISTERED(true),
    /** An asserted edge, not yet drawn: only confirmed relationships project. */
    RELATIONSHIP_PROPOSED(false),
    RELATIONSHIP_CONFIRMED(true),
    RELATIONSHIP_REJECTED(true),
    RELATIONSHIP_ARCHIVED(true),

    /** Experience proposals are not memory either (section 6.2, ADR-004). */
    /**
     * The one proposal event that moves a projection (ADR-033): the latest
     * proposed experience is placed in the working-memory plane of the
     * semantic index, under its own lifecycle, where default recall never
     * looks. Knowledge proposals stay out of the index.
     */
    EXPERIENCE_PROPOSED(true),
    EXPERIENCE_CONFIRMED(true),
    EXPERIENCE_SUPERSEDED(true),
    EXPERIENCE_REJECTED(true),
    /** ADR-081. Projected: an experience proposal is (ADR-033), so its withdrawal takes it out of that plane. */
    EXPERIENCE_WITHDRAWN(true),
    EXPERIENCE_ARCHIVED(true),

    PATTERN_CONFIRMED(true),
    PATTERN_SUPERSEDED(true),
    PATTERN_REJECTED(true),

    /**
     * A persona became, stopped being, or was refused as the enterprise's
     * definition of an audience (CC-2). Only the confirmed definition is
     * projected: a proposed one is somebody's suggestion about who is served.
     */
    PERSONA_CONFIRMED(true),
    PERSONA_SUPERSEDED(true),
    PERSONA_REJECTED(true),

    /**
     * What a metric means, and what the enterprise commits to for it (CC-3).
     * Projected on confirmation: a proposed target is a suggestion, and drawing
     * it would let an Outcome node assert a commitment nobody made.
     */
    OUTCOME_CONFIRMED(true),
    OUTCOME_SUPERSEDED(true),
    OUTCOME_REJECTED(true),

    PRINCIPLE_CONFIRMED(true),
    PRINCIPLE_SUPERSEDED(true),
    PRINCIPLE_REJECTED(true),

    /** A decision was taken and recorded; it is drawn once confirmed. */
    DECISION_RECORDED(false),
    /**
     * A validator looked at a proposal and chose to wait (ARP-001 v1.1 §7.1,
     * WP4). Not a lifecycle change and not projected: the proposal stays
     * PROPOSED; the session that made it is told.
     */
    REVIEW_DEFERRED(false),
    DECISION_CONFIRMED(true),
    DECISION_REJECTED(true),

    /** A proposed assembly is not yet a plan the enterprise stands behind. */
    ASSEMBLY_PROPOSED(false),
    ASSEMBLY_CONFIRMED(true),
    ASSEMBLY_SUPERSEDED(true),
    ASSEMBLY_REJECTED(true),
    ASSEMBLY_ARCHIVED(true),

    /**
     * An episode is observed fact, and it is projected: section 10.2 draws
     * EXPERIENCE -[:HAS_EPISODE]-> EPISODE, and evidence nobody can traverse to
     * is evidence nobody finds.
     */
    EPISODE_RECORDED(true),

    /** A proposed learning carries no authority, so nothing projects it. */
    LEARNING_PROPOSED(false),
    LEARNING_CONFIRMED(true),
    LEARNING_SUPERSEDED(true),
    LEARNING_REJECTED(true),
    LEARNING_ARCHIVED(true),

    /**
     * The Pain register (ADR-046 amendment 1). None of these moves a
     * projection, at any state: ruling M(c) holds until O1 qualifies a
     * separate typed projection, so pains are never embedded, never in recall
     * and never drawn in the graph. Turning any of these to {@code true} is
     * that qualification's decision, not a code change.
     */
    PAIN_PROPOSED(false),
    PAIN_CONFIRMED(false),
    PAIN_SUPERSEDED(false),
    PAIN_REJECTED(false),
    PAIN_WITHDRAWN(false),
    PAIN_ARCHIVED(false),
    PAIN_MERGED(false),
    PAIN_RELATIONSHIP_PROPOSED(false),
    PAIN_RELATIONSHIP_CONFIRMED(false),
    PAIN_RELATIONSHIP_REJECTED(false),
    PAIN_RELATIONSHIP_ARCHIVED(false),

    /**
     * ADR-106: an agent answered a pain revelation request; the graph draws {@code PAIN -[:REVEALED_BY]-> EPISODE}
     * and {@code PAIN -[:FELT_IN]-> EXPERIENCE}.
     */
    PAIN_REVEALED(true),

    /**
     * A component of a domain (BAIP-001 D-2; ADR-059). A proposal is not
     * memory; a confirmed component is drawn with PART_OF its domain and
     * COMPOSES every experience a person confirmed it holds. Composition events
     * name the component as their aggregate, so the component is redrawn.
     */
    COMPONENT_PROPOSED(false),
    COMPONENT_CONFIRMED(true),
    COMPONENT_SUPERSEDED(true),
    COMPONENT_REJECTED(true),
    COMPONENT_ARCHIVED(true),
    COMPONENT_COMPOSITION_PROPOSED(false),
    COMPONENT_COMPOSITION_CONFIRMED(true),
    COMPONENT_COMPOSITION_REJECTED(true),
    COMPONENT_COMPOSITION_ARCHIVED(true),

    /**
     * An opportunity (BAIP-001 D-9; ADR-059). EdrakQi's proposal of a candidate
     * is not memory; the version a person qualified is, drawn RESTS_ON the
     * experiences its demand rests on. MOVED is every lifecycle step after
     * qualification (offered, taken up, build requested, built, declined), so
     * the node's state follows the record.
     */
    OPPORTUNITY_PROPOSED(false),
    OPPORTUNITY_CONFIRMED(true),
    OPPORTUNITY_REJECTED(true),
    OPPORTUNITY_ARCHIVED(true),
    OPPORTUNITY_MOVED(true),

    /**
     * A transaction pattern and a service (ADR-070). Not projected yet: no
     * graph node or semantic plane draws them, so none of these moves a
     * projection; the events are the record that a projection can be built
     * from when one is decided.
     */
    TRANSACTION_PATTERN_PROPOSED(false),
    TRANSACTION_PATTERN_CONFIRMED(false),
    TRANSACTION_PATTERN_SUPERSEDED(false),
    TRANSACTION_PATTERN_REJECTED(false),
    TRANSACTION_PATTERN_ARCHIVED(false),
    TRANSACTION_PATTERN_WITHDRAWN(false),
    SERVICE_PROPOSED(false),
    SERVICE_CONFIRMED(false),
    SERVICE_SUPERSEDED(false),
    SERVICE_REJECTED(false),
    SERVICE_ARCHIVED(false),
    SERVICE_WITHDRAWN(false),

    /**
     * A solution proposed against a pain (ADR-071). Not projected, for the
     * reason a transaction pattern is not: the events are the record a
     * projection can be built from when one is decided.
     */
    SOLUTION_PROPOSED(false),
    SOLUTION_CONFIRMED(false),
    SOLUTION_SUPERSEDED(false),
    SOLUTION_REJECTED(false),
    SOLUTION_ARCHIVED(false),
    SOLUTION_WITHDRAWN(false),

    PROJECTION_REBUILD_REQUESTED(false);

    private final boolean affectsProjections;

    EventType(boolean affectsProjections) {
        this.affectsProjections = affectsProjections;
    }

    /**
     * Whether this event changes what a projection should hold.
     *
     * <p>A knowledge proposal changes nothing: default recall sees CONFIRMED
     * versions only (section 6.2), so projecting proposals would put candidate
     * text into the semantic index and let similarity surface claims that
     * carry no authority. An experience proposal is the exception since
     * ADR-033 — it is projected into a plane default recall filters out, so
     * that the next agent can be nominated the work in progress on request.
     */
    public boolean affectsProjections() {
        return affectsProjections;
    }
}
