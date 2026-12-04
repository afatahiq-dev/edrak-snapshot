package com.isc.edrak.directed;

/**
 * Pain first (EOC-001 art. 6; BAIP-001 §7.3): the order the deterministic
 * directives walk each component in. A component is understood through the
 * experiences people live in it, and an experience through its pain.
 *
 * <p>ADR-069 and ADR-070 add two steps after the experience: the services it
 * offers, and for them the transaction patterns, who gives what to whom, when
 * the money moves and who carries the risk, which are the real value. The
 * steps are stored by name in the session's agenda, never by position, so a
 * session already under way resumes on the step it stood on.
 */
public enum AgendaStep {
    PAIN("agenda step 1 (pain)"),
    OUTCOME("agenda step 2 (outcome)"),
    EXPERIENCE("agenda step 3 (experience)"),
    SERVICES("agenda step 4 (services)"),
    TRANSACTIONS("agenda step 5 (transactions)"),
    CAPABILITIES("agenda step 6 (capabilities)"),
    MUST_BE_TRUE("agenda step 7 (what must be true)"),
    UNKNOWNS("agenda step 8 (unknowns)");

    private final String citation;

    AgendaStep(String citation) {
        this.citation = citation;
    }

    /** How a directive cites this step in {@code because.rule}. */
    public String citation() {
        return citation;
    }

    /** The next step, or null after the last. */
    public AgendaStep next() {
        var all = values();
        return ordinal() + 1 < all.length ? all[ordinal() + 1] : null;
    }
}
