package com.isc.edrak.helixfeedback;

/** What an item of feedback for Helix is about. */
public enum FeedbackKind {
    /**
     * A pain ISC confirmed: its statement, area and {@code confirmedOn} — a person's authority, or Helix's own weighing
     * by the owner's delegation (ADR-103 amendment 2).
     */
    CONFIRMED_PAIN,
    /** An experience a person confirmed: its name, intent and outcomes. */
    CONFIRMED_EXPERIENCE,
    /** A transaction pattern a person confirmed: its name, summary, money flow and settlement. */
    CONFIRMED_TRANSACTION_PATTERN,
    /** How people answered one of Helix's suggestions: counts only. */
    SUGGESTION_OUTCOME,
    /**
     * Of what one ENR- request proposed (experiences, pains, knowledge, transaction patterns), which people confirmed
     * and which they rejected: reference, kind, name and decision, never who or why (V115).
     */
    HELIX_PROPOSALS_DECIDED,
    /**
     * Whether a live build relieved a pain, as a person confirmed it (ADR-089, V131): the experience, the pain's
     * statement and the relief, never the people's words or who said or confirmed them. Queued once per outcome.
     */
    EXPERIENCE_OUTCOME
}
