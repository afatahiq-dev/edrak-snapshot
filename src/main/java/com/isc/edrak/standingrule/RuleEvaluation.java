package com.isc.edrak.standingrule;

import java.time.Instant;
import java.util.List;

/** One verdict ({@code SRV-########}) of one rule on one knowledge version, with every check. */
public record RuleEvaluation(String verdictRef, String ruleRef, long ruleVersion, String knowledgeRef,
                             long knowledgeVersion, RuleVerdict verdict, List<RuleCheck> checks, String inputsHash,
                             Instant evaluatedAt) {

    public RuleEvaluation {
        checks = checks == null ? List.of() : List.copyOf(checks);
    }
}
