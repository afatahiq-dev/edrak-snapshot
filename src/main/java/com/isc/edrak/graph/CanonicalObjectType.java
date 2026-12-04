package com.isc.edrak.graph;

/**
 * The node labels of specification section 10.1, and whether Edrak has a
 * canonical object behind each one yet.
 *
 * <p>All twelve are declared so the graph model is the one the specification
 * describes rather than a subset that quietly becomes the design. What varies is
 * {@link #isAvailable()}: a relationship whose endpoint has no canonical object
 * is refused with the milestone it waits for, instead of creating a node that
 * refers to nothing.
 *
 * <p>Some labels have no canonical table of their own, and that is the
 * specification's design rather than a gap:
 *
 * <ul>
 *   <li><b>Policy</b> is knowledge. A policy is a rule the enterprise wrote
 *       down, and section 6.1 stores rules as knowledge; there is no policy
 *       aggregate arriving in a later milestone. So {@code POLICY} maps onto
 *       the Knowledge node rather than becoming a second kind of node holding
 *       a second copy of the same text.</li>
 *   <li><b>Domain</b> is a code, and codes are what authority is granted over.
 *       There is nothing else to say about one.</li>
 * </ul>
 *
 * <p><b>Persona</b> was in that list until CC-2, and <b>Outcome</b> until CC-3.
 * Both have tables now. Section 6.1 names neither, and the arguments for adding
 * them are in ADR-015 and ADR-016: a persona identified only by a string an
 * experience typed cannot say whether the actor is a person, an organization or
 * a service; an outcome identified only by a metric code cannot say what unit
 * it is in, which way is better, or what the enterprise committed to — and
 * while all three travelled in the episode payload, the thing being measured
 * was asserting the standard it would be judged against.
 */
public enum CanonicalObjectType {

    KNOWLEDGE("Knowledge", 0),
    CAPABILITY("Capability", 0),
    DOMAIN("Domain", 0),

    /**
     * Section 10.1's Policy label. Realised as a Knowledge node: section 6.1
     * has no policy table, so the policy is the confirmed knowledge that states
     * it. Kept as a distinct constant because section 10.2 types relationships
     * in terms of it, and reading {@code GOVERNED_BY(EXPERIENCE, POLICY)} says
     * what the edge means in a way {@code KNOWLEDGE} would not.
     */
    POLICY("Knowledge", 0),

    EXPERIENCE("Experience", 0),
    EXPERIENCE_PATTERN("ExperiencePattern", 0),
    PERSONA("Persona", 0),
    DECISION("Decision", 0),
    CONSTITUTION_PRINCIPLE("ConstitutionPrinciple", 0),

    EPISODE("Episode", 0),
    LEARNING("Learning", 0),

    /**
     * Section 10.1's Outcome label, canonical since CC-3. The node is the
     * confirmed {@code OutcomeDefinition}: what the metric means, its unit, its
     * direction and the target the enterprise committed to. An episode's
     * measurement draws the PRODUCES edge to it and carries the observed value
     * on the edge, where an observation belongs.
     */
    OUTCOME("Outcome", 0),

    /**
     * BAIP-001 §5.1's Component, canonical since D-2 (ADR-059): a bounded part
     * of one domain. Not a sub-domain, so never a Domain node with a parent:
     * the domain registry forbids hierarchy. It is drawn PART_OF its domain and
     * COMPOSES the experiences people live in it, both derived from the
     * component's own confirmed record.
     */
    COMPONENT("Component", 0),

    /**
     * BAIP-001 §12A.2's Opportunity, canonical since D-9 (ADR-059): a demand a
     * person qualified as worth offering, drawn RESTS_ON the experiences it
     * rests on. The build request it leads to has no node of its own and is
     * carried on the Opportunity node.
     */
    OPPORTUNITY("Opportunity", 0),
    /** ADR-106: a pain an agent revealed for a run that failed the customer, drawn with what it rests on. */
    PAIN("Pain", 0);

    private final String nodeLabel;

    /**
     * The milestone that introduces this object, as a number rather than a
     * label, because milestones have to be compared: a relationship is
     * assertable when the <em>last</em> of its endpoints arrives, and "M10"
     * sorts before "M9" as text.
     */
    private final int milestone;

    CanonicalObjectType(String nodeLabel, int milestone) {
        this.nodeLabel = nodeLabel;
        this.milestone = milestone;
    }

    public int milestone() {
        return milestone;
    }

    /** The Neo4j label for this object type (section 10.1). */
    public String nodeLabel() {
        return nodeLabel;
    }

    /** Whether a canonical object of this type can exist today. */
    public boolean isAvailable() {
        return milestone == 0;
    }

    /** The milestone that introduces this object, for the refusal message. */
    public String arrivesAt() {
        return milestone == 0 ? null : "M" + milestone;
    }

    /**
     * Where this object's canonical identity is resolved from.
     *
     * <p>{@code POLICY} resolves as knowledge, because that is what it is. The
     * distinction between the two constants is about what an edge <em>means</em>,
     * not about where the row lives.
     */
    public CanonicalObjectType resolvesAs() {
        return this == POLICY ? KNOWLEDGE : this;
    }
}
