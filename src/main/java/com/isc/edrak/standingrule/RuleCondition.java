package com.isc.edrak.standingrule;

/** The conditions a knowledge version must meet, all of them, before a standing rule confirms it. */
public enum RuleCondition {
    /** From a person's own words, or from the agent representing that person, never an agent's guess or Helix's. */
    FROM_THE_PERSON,
    /** Enough distinct people: two, or one and a confirmed source, as the rule says. */
    CORROBORATED,
    /** Nothing confirmed contradicts it. */
    NO_CONTRADICTION,
    /** At or below the rule's classification ceiling. */
    CLASSIFICATION_CEILING,
    /** Its areas are not kept manual. */
    AREA_NOT_EXCLUDED,
    /**
     * It carries no {@code vision:} or {@code principle:} code: evidence for EdrakQi's constitutional gate is only a
     * person's to confirm (ADR-068 §3.1, vision statements §6).
     */
    NOT_CONSTITUTIONAL,
    /** No confirmed version of the same entry stands: superseding confirmed truth stays a person's. */
    NO_INCUMBENT,
    /** The rule has not reached its cap for the day. */
    DAILY_CAP
}
