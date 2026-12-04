package com.isc.edrak.standingrule;

import java.util.Optional;

/** Evaluates a knowledge version against the confirmed rule for its area; empty when no rule covers it. */
public interface StandingRuleEvaluator {

    Optional<RuleEvaluation> evaluate(String knowledgeRef, long version, String because);
}
