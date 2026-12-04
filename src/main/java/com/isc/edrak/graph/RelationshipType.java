package com.isc.edrak.graph;

import java.util.List;

/**
 * The relationship types of specification section 10.2.
 *
 * <p>Each declares the object types it may connect, which is what makes an
 * assertion checkable: "this capability requires that policy" is not a typo to
 * be discovered later in a traversal, it is a relationship that cannot exist.
 *
 * <p>A type may allow more than one endpoint pair. Section 10.2 uses
 * {@code SUPPORTS} for both {@code KNOWLEDGE -> DECISION} and
 * {@code EPISODE -> LEARNING}: one relationship word, two things it can hold
 * between. Splitting it into two enum constants would rename the edge in Neo4j
 * and stop the graph matching the specification, so the constant carries a list
 * of the pairs it accepts and the assertion picks whichever pair its endpoints
 * actually resolve as.
 */
public enum RelationshipType {

    /**
     * Two things that belong together without anyone having said how.
     *
     * <p>The knowledge pair is section 10.2's. The experience pair is the
     * honest home for what a conversation perceives but does not classify: a
     * reveal marked NEW that still names another experience in {@code
     * relatesTo} has said "these two belong together" and nothing more, and
     * recording that as a remedy or an ingredient would put a claim on the
     * record that nobody made. Proposed, like every relation; the person who
     * confirms it may say what it really is.
     */
    RELATES_TO(List.of(
            new Endpoints(CanonicalObjectType.KNOWLEDGE, CanonicalObjectType.KNOWLEDGE),
            new Endpoints(CanonicalObjectType.EXPERIENCE, CanonicalObjectType.EXPERIENCE))),

    /**
     * Section 10.2's {@code POLICY -> CAPABILITY}. {@code POLICY} resolves as
     * knowledge, because section 6.1 has no policy table: a policy is the
     * confirmed knowledge that states it.
     */
    GOVERNS(pair(CanonicalObjectType.POLICY, CanonicalObjectType.CAPABILITY)),
    REQUIRES(pair(CanonicalObjectType.CAPABILITY, CanonicalObjectType.CAPABILITY)),

    ASSEMBLED_FROM(pair(CanonicalObjectType.EXPERIENCE, CanonicalObjectType.CAPABILITY)),
    INSTANTIATES(pair(CanonicalObjectType.EXPERIENCE, CanonicalObjectType.EXPERIENCE_PATTERN)),

    /*
     * ── Experience to experience ────────────────────────────────────────────
     *
     * ISC manufactures experiences, and some are ingredients of others. Until
     * these three, the vocabulary could say what an experience is assembled
     * from (capabilities), whose shape it shares (a pattern), whom it serves
     * and what it produces — but nothing about the experience next to it. So
     * a portfolio was a list of orphans, and a pain met inside an experience
     * that five others are built on was recorded five times.
     *
     * The words come from the conversation, not from a new theory. Every
     * reveal already carries a kind — NEW, REMEDY, EXTENSION, MERGE — and
     * instruction rule 5 requires the model to say how the experience it
     * sees connects to one ISC already has. Three of those four name another
     * experience, so there are three words here, one per claim; NEW names
     * none and needs none. Collapsing them into a single "related" edge
     * would throw away precisely what the reveal took the trouble to say.
     *
     * All three read source-first and point from the newer experience to the
     * older, the way INSTANTIATES and ASSEMBLED_FROM already point from an
     * experience out to what it stands on.
     */

    /**
     * The source changes the target: the pain lives inside the target
     * experience and this is what ISC does about it (the reveal's REMEDY).
     *
     * <p>Not CONTRADICTS, which says two records cannot both hold. A remedy
     * does not contradict the experience it mends; it is the next thing the
     * enterprise does about it, and the two are read together.
     */
    REMEDIES(pair(CanonicalObjectType.EXPERIENCE, CanonicalObjectType.EXPERIENCE)),

    /**
     * The source is a part or a continuation of the target — the seam after
     * it, the branch beside it (the reveal's EXTENSION).
     */
    EXTENDS(pair(CanonicalObjectType.EXPERIENCE, CanonicalObjectType.EXPERIENCE)),

    /**
     * The target is an ingredient of the source: the source is the journey
     * that holds the target inside it (the reveal's MERGE, where two
     * experiences ISC had seen apart are seen as one).
     *
     * <p>Named after {@code ASSEMBLED_FROM}, deliberately. An experience is
     * assembled from capabilities and composed of experiences: one grammar,
     * two levels, and a reader who knows the first sentence can read the
     * second. It is also the word a <em>derived</em> composition will need —
     * when an assembly's required and produced outcomes resolve to the
     * canonical OUTCOME, "B requires what A produces" becomes computable, and
     * it should propose this same edge rather than a second vocabulary for
     * the same fact.
     */
    COMPOSED_OF(pair(CanonicalObjectType.EXPERIENCE, CanonicalObjectType.EXPERIENCE)),
    GOVERNED_BY(pair(CanonicalObjectType.EXPERIENCE, CanonicalObjectType.POLICY)),
    SERVES(pair(CanonicalObjectType.EXPERIENCE, CanonicalObjectType.PERSONA)),
    PRODUCES(pair(CanonicalObjectType.EXPERIENCE, CanonicalObjectType.OUTCOME)),
    HAS_DECISION(pair(CanonicalObjectType.EXPERIENCE, CanonicalObjectType.DECISION)),
    HAS_EPISODE(pair(CanonicalObjectType.EXPERIENCE, CanonicalObjectType.EPISODE)),
    USES_PRINCIPLE(pair(CanonicalObjectType.EXPERIENCE,
            CanonicalObjectType.CONSTITUTION_PRINCIPLE)),

    /**
     * Two pairs in section 10.2: evidence for a decision, and for a learning —
     * and a third (ADR-040): a learning that was consolidated into knowledge
     * supports that knowledge, so the rule can always be traced to the runs
     * it was learned from.
     */
    SUPPORTS(List.of(
            new Endpoints(CanonicalObjectType.KNOWLEDGE, CanonicalObjectType.DECISION),
            new Endpoints(CanonicalObjectType.EPISODE, CanonicalObjectType.LEARNING),
            new Endpoints(CanonicalObjectType.LEARNING, CanonicalObjectType.KNOWLEDGE))),

    /**
     * Contradiction as memory (ADR-038): two objects the enterprise has
     * noticed cannot both hold as stated. Directed for storage, symmetric in
     * meaning. Confirming it says "we acknowledge the conflict", not which
     * side is right; resolving it (archiving with the resolution on record)
     * is a separate act — a superseding version, a scoping decision, or a
     * rejection. Recall reports an open contradiction beside either side.
     */
    CONTRADICTS(List.of(
            new Endpoints(CanonicalObjectType.KNOWLEDGE, CanonicalObjectType.KNOWLEDGE),
            new Endpoints(CanonicalObjectType.DECISION, CanonicalObjectType.DECISION),
            new Endpoints(CanonicalObjectType.DECISION, CanonicalObjectType.KNOWLEDGE),
            new Endpoints(CanonicalObjectType.EXPERIENCE, CanonicalObjectType.KNOWLEDGE),
            new Endpoints(CanonicalObjectType.EXPERIENCE, CanonicalObjectType.DECISION),
            new Endpoints(CanonicalObjectType.LEARNING, CanonicalObjectType.KNOWLEDGE))),

    /*
     * ── Components and opportunities (BAIP-001 D-2, D-9; ADR-059) ────────────
     *
     * All three are derived, never asserted one by one: each follows from a
     * record a person confirmed (the component's wording and its COMPOSES
     * edges, the opportunity's qualified version), the way ASSEMBLED_FROM
     * follows from a confirmed assembly. A second canonical home in
     * knowledge_relationship would drift from the first.
     */

    /**
     * The record is about this governed area: an experience, a knowledge entry or a persona and each domain code its
     * confirmed version names (7 November 2026: the graph held 287 nodes and no edge, the areas only as lists on the
     * nodes). Derived from the record, never asserted.
     */
    IN_DOMAIN(List.of(
            new Endpoints(CanonicalObjectType.EXPERIENCE, CanonicalObjectType.DOMAIN),
            new Endpoints(CanonicalObjectType.KNOWLEDGE, CanonicalObjectType.DOMAIN),
            new Endpoints(CanonicalObjectType.PERSONA, CanonicalObjectType.DOMAIN))),

    /** A component is a bounded part of one domain; never a sub-domain (DomainKind forbids hierarchy). */
    PART_OF(pair(CanonicalObjectType.COMPONENT, CanonicalObjectType.DOMAIN)),

    /** The experience is lived in the component: a person confirmed the edge. */
    COMPOSES(pair(CanonicalObjectType.COMPONENT, CanonicalObjectType.EXPERIENCE)),

    /** The opportunity's demand rests on the experience: its own, and each folded into it across domains. */
    RESTS_ON(pair(CanonicalObjectType.OPPORTUNITY, CanonicalObjectType.EXPERIENCE)),

    /**
     * ADR-106: a pain an agent revealed when EdrakQi asked, and the failed run it was asked about. Derived from the
     * answered request, never asserted.
     */
    REVEALED_BY(pair(CanonicalObjectType.PAIN, CanonicalObjectType.EPISODE)),

    /** ADR-106: where the revealed pain was met. Derived from the answered request, never asserted. */
    FELT_IN(pair(CanonicalObjectType.PAIN, CanonicalObjectType.EXPERIENCE));

    /** One legal shape for a relationship: what may sit at either end. */
    public record Endpoints(CanonicalObjectType source, CanonicalObjectType target) {

        public boolean isAvailable() {
            return source.isAvailable() && target.isAvailable();
        }

        /** The later of the two endpoints: an edge needs both ends to exist. */
        int milestone() {
            return Math.max(source.milestone(), target.milestone());
        }
    }

    private final List<Endpoints> allowedEndpoints;

    RelationshipType(List<Endpoints> allowedEndpoints) {
        this.allowedEndpoints = allowedEndpoints;
    }

    private static List<Endpoints> pair(CanonicalObjectType source, CanonicalObjectType target) {
        return List.of(new Endpoints(source, target));
    }

    public List<Endpoints> allowedEndpoints() {
        return allowedEndpoints;
    }

    /**
     * The endpoint pairs that can be asserted today.
     *
     * <p>A type is usable as soon as one of its pairs is: {@code SUPPORTS}
     * connects knowledge to a decision from M7, while its episode-to-learning
     * form waits for M10.
     */
    public List<Endpoints> availableEndpoints() {
        return allowedEndpoints.stream().filter(Endpoints::isAvailable).toList();
    }

    /**
     * Whether this type is drawn only from the record it follows from (a
     * component, an opportunity) and is never asserted on its own. Asserting
     * one would give a fact two canonical homes (ADR-059).
     */
    public boolean isDerivedOnly() {
        return this == PART_OF || this == COMPOSES || this == RESTS_ON || this == IN_DOMAIN || this == REVEALED_BY
                || this == FELT_IN;
    }

    /** Whether any endpoint pair of this type has canonical objects behind it. */
    public boolean isAvailable() {
        return !availableEndpoints().isEmpty();
    }

    /**
     * The milestone that makes this relationship assertable: the earliest at
     * which any of its pairs becomes usable.
     */
    public String arrivesAt() {
        var earliest = allowedEndpoints.stream()
                .mapToInt(Endpoints::milestone)
                .min()
                .orElse(0);
        return earliest == 0 ? null : "M" + earliest;
    }
}
