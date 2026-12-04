package com.isc.edrak.standingrule;

/**
 * What a standing rule made of one knowledge version: WOULD_CONFIRM (dry run), CONFIRMED (live, under the rule),
 * ASK (a condition did not hold: it waits for a person, with the reasons), UNDONE (a person archived what the
 * rule confirmed).
 */
public enum RuleVerdict {
    WOULD_CONFIRM, CONFIRMED, ASK, UNDONE
}
