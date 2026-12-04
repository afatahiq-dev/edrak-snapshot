package com.isc.edrak.outcome;

import java.util.List;

/**
 * What one assembly's outcome word turned out to mean — including, often, that
 * nobody knows yet.
 *
 * <p>Every verdict is reported the same way, resolved or not, because the
 * unresolved ones are the useful half. A composition that quietly omitted the
 * words it could not place would read as a complete answer about a portfolio
 * it had only half understood.
 *
 * @param wordAsWritten     the word exactly as the EAL document writes it
 * @param verdict           how the word was placed, or why it was not
 * @param outcomePublicId   the canonical outcome, when there is one
 * @param outcomeCode       that outcome's agreed word
 * @param outcomeLifecycle  whether that outcome is itself confirmed, or still
 *                          only proposed
 * @param candidates        the outcomes in the way, when more than one could
 *                          be meant; empty otherwise
 * @param note              what a person would need to know to settle it
 */
public record OutcomeResolution(String wordAsWritten, Verdict verdict, String outcomePublicId,
                                String outcomeCode, String outcomeLifecycle,
                                List<String> candidates, String note) {

    public enum Verdict {

        /** A person bound this word in this assembly to this outcome. */
        SETTLED,

        /** A binding exists for this word here, and nobody has confirmed it. */
        BINDING_PROPOSED,

        /** The word is the register's own code for the outcome, spelling aside. */
        BY_CODE,

        /** The word is an alias someone settled earlier. */
        BY_ALIAS,

        /**
         * The word could mean more than one outcome, and the reason is on the
         * row. Nothing is resolved: two teams using one word for two states is
         * the case a resolver must never decide on their behalf.
         */
        CONTESTED,

        /** No outcome in the register is written this way. */
        UNREGISTERED
    }

    public OutcomeResolution {
        candidates = candidates == null ? List.of() : List.copyOf(candidates);
    }

    /** Whether this word reached a canonical identity by any route. */
    public boolean isResolved() {
        return outcomePublicId != null;
    }

    /**
     * Whether a person put their name to it. A resolution by spelling is
     * evidence, and evidence is not agreement — the distinction the read keeps
     * so that a derived composition is never mistaken for a confirmed one.
     */
    public boolean isSettled() {
        return verdict == Verdict.SETTLED;
    }

    static OutcomeResolution of(String word, Verdict verdict, OutcomeState outcome, String note) {
        return new OutcomeResolution(word, verdict, outcome.getPublicId(), outcome.getCode(),
                outcome.getState().name(), List.of(), note);
    }

    static OutcomeResolution nothing(String word, Verdict verdict, List<String> candidates,
                                     String note) {
        return new OutcomeResolution(word, verdict, null, null, null, candidates, note);
    }
}
