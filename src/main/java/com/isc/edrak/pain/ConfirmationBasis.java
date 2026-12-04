package com.isc.edrak.pain;

/**
 * On what authority a pain (or persona) was confirmed or ruled core: ADR-103 amendment 2, P1 (the owner's memo of
 * 10 November 2026: "keep those authorities distinguishable in provenance and audit records"). Written as the
 * {@code basis} key of every confirm, reject and core-ruling audit row, and read back from the decision's function,
 * so a reader never takes Helix's weighing for a person's confirmation, or the reverse.
 */
public final class ConfirmationBasis {

    /** A person holding confirming authority over the pain's area (an area-function grant, {@code edrak.validate}). */
    public static final String PERSON_AREA_AUTHORITY = "PERSON_AREA_AUTHORITY";
    /** Helix's weighing judged it real and core: delegated confirmation under the owner's ruling (amendment 1). */
    public static final String HELIX_WEIGHT = PersistentPainRegister.HELIX_BASIS;
    /** Labeeb or Nawaar confirmed a persona Helix suggested, once the person agreed (amendment 1a). */
    public static final String HELIX_SUGGESTION = "HELIX_SUGGESTION";
    /** A standing rule a person approved decided it in their name (ADR-095). */
    public static final String STANDING_RULE = "STANDING_RULE";
    /**
     * A person named domain expert of the area, holding the validation action there (the owner's ruling Q1, 11 November
     * 2026): recorded apart from an area-function grant, which is not domain authority.
     */
    public static final String DOMAIN_EXPERT = "DOMAIN_EXPERT";
    /** An agent (Nawaar) authorized to validate in the area, within that scope only (ruling Q2). */
    public static final String DOMAIN_EXPERT_AGENT = "DOMAIN_EXPERT_AGENT";
    /** The decision function recorded when an agent confirms Helix's persona suggestion. */
    public static final String AGENT_ON_HELIX_SUGGESTION = "AGENT_ON_HELIX_SUGGESTION";

    private ConfirmationBasis() {
    }

    /**
     * The basis a recorded decision stands on, from its {@code decided_by_function} (or {@code ruled_by_function})
     * and whether a standing rule took it; null when there is no decision.
     */
    public static String of(String decidedByFunction, boolean underRule) {
        if (decidedByFunction == null && !underRule) {
            return null;
        }
        if (HELIX_WEIGHT.equals(decidedByFunction)) {
            return HELIX_WEIGHT;
        }
        if (AGENT_ON_HELIX_SUGGESTION.equals(decidedByFunction)) {
            return HELIX_SUGGESTION;
        }
        if (DOMAIN_EXPERT.equals(decidedByFunction) || DOMAIN_EXPERT_AGENT.equals(decidedByFunction)) {
            return decidedByFunction;
        }
        return underRule ? STANDING_RULE : PERSON_AREA_AUTHORITY;
    }

    /** {@link #of(String, boolean)} for a decision no standing rule took. */
    public static String of(String decidedByFunction) {
        return of(decidedByFunction, false);
    }

    /** Whether the basis is a person's own act (not delegated to Helix, an agent or a rule). */
    public static boolean byPerson(String basis) {
        return PERSON_AREA_AUTHORITY.equals(basis) || DOMAIN_EXPERT.equals(basis);
    }

    /** Whether the basis is a domain expert's validation, a person's or an authorized agent's (ruling Q1/Q2). */
    public static boolean byDomainExpert(String basis) {
        return DOMAIN_EXPERT.equals(basis) || DOMAIN_EXPERT_AGENT.equals(basis);
    }
}
