package com.isc.edrak.enrichment;

/** What an enrichment request asks the advisor for (ADR-053 amendments 1 and 2). */
public enum EnrichmentKind {
    /** Experiences like this one in organisations and countries around the world, and the pains met in them. */
    SIMILAR_EXPERIENCES,
    /** Practices, rules of thumb, definitions and regulations commonly met around this experience. */
    KNOWLEDGE,
    /** A person's rough idea, drafted into one experience and the challenges met in it. A person's act only. */
    MANUFACTURE,
    /**
     * How value changes hands in experiences like this one around the world — parties, exchanges, steps, money
     * flow, settlement, trust, disputes, where it is seen — proposed as transaction patterns linked to the
     * experience (ADR-053 amendment 2, ADR-070).
     */
    TRANSACTION_PATTERNS,
    /**
     * A pain brought from a person that is not on the pain list: whether similar pains are reported around the
     * world, how important it is, whether it is real and whether it is core. Kept as a suggestion on the pain,
     * never its confirmation (ADR-053 amendment 2, ADR-069). Asked about a pain, not an experience.
     */
    PAIN_WEIGHT,
    /**
     * The facets of an experience EdrakQi is pressing for in a conversation (MISSING_FACETS): what experiences like
     * it around the world put in those facets — personas, journey, money flow, data and consent… — and the question
     * that asks a person for each. Filed as knowledge suggestions carrying the facet and the question; asked by
     * EdrakQi alone, in the background, once per experience version and facet set (ADR-053 amendment 3).
     *
     * <p>A kind of its own rather than KNOWLEDGE with a focus: KNOWLEDGE is asked once per experience version, after
     * a proposal, about everything around it; this is asked again whenever the set of missing facets changes, its
     * answer is per facet, and each comes with a question for a person — so the once-per rule, the prompt and the
     * reading all differ.
     */
    FACETS,
    /**
     * Confirmed pains competing for one experience (or met in one area), ordered by the advisor into a total order
     * with forced tiers (ADR-090). Each pain's place is kept as a suggestion on it ({@code PAIN_RANK}, PROPOSED at
     * 0.5); {@code CorePain} orders by it after Helix's "core" and before its importance. Asked about pains, not an
     * experience; once per cohort.
     */
    PAIN_RANK,
    /**
     * The manufacturing engine's ask (ADR-093): for a confirmed experience not yet ready to build, the facets nothing on
     * the record and no suggestion Helix already made fills — and, when they are missing, an outcome metric and the
     * principles it answers to, chosen from ISC's confirmed ones. Filed as knowledge suggestions carrying the facet,
     * for the area's expert to accept, edit or reject on the console. Asked by EdrakQi alone, within the automatic
     * hourly allowance and the ceiling, once per experience version and facet set; never a person's words.
     */
    FACET_DRAFT,
    /**
     * A persona a pain names that nobody has confirmed (the owner, 9 November 2026: "let Helix suggest the persona, to
     * be confirmed by Labeeb, Nawaar, or the EdrakQi console"): asked when Helix's weighing would have confirmed a pain
     * Labeeb or Nawaar brought but the pain names it. Helix is sent the persona's code and definition as proposed and
     * the statement and area of the pain that named it, and its one definition is filed as a new PROPOSED version of
     * the persona, EXTERNAL_AGENT at 0.5 (V169). Asked about a persona, not an experience; once per persona code and
     * its newest version.
     */
    PERSONA_DEFINITION,
    /**
     * How experiences elsewhere that failed their people as a pain says were repaired or replaced, and which
     * transaction pattern removed the pain (ADR-103 amendment 2, P3, H5). Asked about a pain Helix weighed real and
     * core, once per pain version; each case is filed as a {@code REPAIR} suggestion about the pain.
     */
    REPAIRED_EXPERIENCES,
    /**
     * How one repaired case (a {@code REPAIR} suggestion) would have to change to remove the pain here, for the
     * audiences ISC confirmed (ADR-103 amendment 2, P3, H5). Once per case; filed as an {@code ADAPTATION} suggestion.
     */
    ADAPTATION,
    /**
     * A business domain an agent proposed and nobody confirmed (the owner, 28 November 2026: "if Helix confirms it is
     * a domain anywhere, approve it with no further approval"): whether its definition names a real area of business
     * recognised somewhere in the world. Helix is sent the domain's code, name, description and aliases only; a verdict
     * of real confirms the domain on that judgement (V184). Asked about a domain, not an experience; once per domain and
     * its newest proposed version.
     */
    DOMAIN_DEFINITION,
    /**
     * A pain link nobody confirmed (the owner, 3 December 2026: pain links confirm automatically): whether the pain is
     * really felt in the experience it is linked to. Helix is sent the pain's words and area and the experience's name,
     * intent and trigger only; a yes confirms the link (V185). Asked about a link, not an experience; once per link.
     */
    PAIN_LINK;

    /** The code a FACET_DRAFT asks under for the experience's outcome metric (ADR-093); not a facet of ECD-001. */
    public static final String DRAFT_OUTCOME_METRIC = "outcome-metric";
    /** The code a FACET_DRAFT asks under for the principles the experience answers to (ADR-093). */
    public static final String DRAFT_PRINCIPLES = "principles";

    /** {@code similar}, {@code knowledge}, {@code transactions} and the enum names alike; null means SIMILAR_EXPERIENCES. */
    public static EnrichmentKind parse(String words) {
        if (words == null || words.isBlank()) {
            return SIMILAR_EXPERIENCES;
        }
        var w = words.strip().toUpperCase(java.util.Locale.ROOT).replace('-', '_');
        return switch (w) {
            case "SIMILAR", "SIMILAR_EXPERIENCES" -> SIMILAR_EXPERIENCES;
            case "KNOWLEDGE" -> KNOWLEDGE;
            case "MANUFACTURE", "DRAFT" -> MANUFACTURE;
            case "TRANSACTIONS", "TRANSACTION_PATTERNS" -> TRANSACTION_PATTERNS;
            case "PAIN_WEIGHT", "WEIGHT" -> PAIN_WEIGHT;
            case "FACETS" -> FACETS;
            case "PAIN_RANK", "RANK" -> PAIN_RANK;
            case "FACET_DRAFT" -> FACET_DRAFT;
            case "PERSONA_DEFINITION", "PERSONA" -> PERSONA_DEFINITION;
            default -> throw new IllegalArgumentException("Unknown enrichment kind " + words
                    + "; use SIMILAR_EXPERIENCES, KNOWLEDGE or TRANSACTION_PATTERNS.");
        };
    }

    /** Whether the request is about an experience on the record (the others: a draft's area, a pain). */
    public boolean aboutAnExperience() {
        return this != MANUFACTURE && this != PAIN_WEIGHT && this != PAIN_RANK && this != PERSONA_DEFINITION
                && this != REPAIRED_EXPERIENCES && this != ADAPTATION;
    }
}
