package com.isc.edrak.standingrule;

/** One condition, whether it held, and why, in words a person reads. */
public record RuleCheck(RuleCondition condition, boolean held, String because) {
}
