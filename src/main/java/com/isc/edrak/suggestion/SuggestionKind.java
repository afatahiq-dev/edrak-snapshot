package com.isc.edrak.suggestion;

import java.util.EnumSet;
import java.util.Set;

/**
 * What Helix suggested: a pain people might have, an experience to develop, a piece of knowledge, or how value
 * changes hands in experiences like it (a transaction pattern; owner, 18 Oct 2026) — and, of one pain it weighed
 * (ADR-053 amendment 7), an alternative explanation of it, an evidence-backed challenge to it, or an experiment that
 * would tell which explanation holds.
 */
public enum SuggestionKind {
    PAIN, EXPERIENCE, KNOWLEDGE, TRANSACTION_PATTERN, ALTERNATIVE, CHALLENGE, EXPERIMENT,
    /** How an experience elsewhere that failed its people as a pain says was repaired or replaced (V172). */
    REPAIR,
    /** How one repaired case would have to change to remove the pain here (V172). */
    ADAPTATION;

    /**
     * The kinds that speak to one weighed pain, not to an area (ADR-053 amendment 7). They are read on the pain's
     * weighing, and the register lists them only when asked for by kind: an area's open suggestions — what the agents
     * are offered to ask about, and the owner's count — stay as they were.
     */
    public static final Set<SuggestionKind> ABOUT_A_PAIN = java.util.Collections.unmodifiableSet(
            EnumSet.of(ALTERNATIVE, CHALLENGE, EXPERIMENT, REPAIR, ADAPTATION));

    /**
     * The kinds that question a pain — another explanation, a challenge, a test — and are checked against EdrakQi's
     * memory (challenge_assessment, V157). A repair or an adaptation speaks to the pain, and is not one of them.
     */
    public static final Set<SuggestionKind> QUESTION_A_PAIN = java.util.Collections.unmodifiableSet(
            EnumSet.of(ALTERNATIVE, CHALLENGE, EXPERIMENT));

    public boolean aboutAPain() {
        return ABOUT_A_PAIN.contains(this);
    }
}
