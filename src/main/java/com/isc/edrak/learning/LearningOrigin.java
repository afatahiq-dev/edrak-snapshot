package com.isc.edrak.learning;

/**
 * How a learning came about.
 *
 * <p>Recorded because a reader weighs these differently. A statistical signal
 * across forty episodes and a practitioner's observation from one are both
 * worth having and are not the same kind of evidence, and a validator deciding
 * whether to confirm should be able to see which they are looking at.
 */
public enum LearningOrigin {

    /** An agent drew it. Proposed, like everything an agent writes (ADR-004). */
    AGENT_PROPOSED,

    /** A person drew it, from what they saw. */
    HUMAN_PROPOSED,

    /**
     * Edrak aggregated episodes and found a signal worth putting in front of
     * someone. It is still a proposal: section 22 is explicit that there is
     * "no automatic truth promotion".
     */
    EVIDENCE_AGGREGATED
}
