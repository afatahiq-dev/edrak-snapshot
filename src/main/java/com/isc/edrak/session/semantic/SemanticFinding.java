package com.isc.edrak.session.semantic;

import java.util.List;

/**
 * One thing the semantic evaluator believes it noticed in a synced turn
 * (ARP-001 v1.1 §6.0, Phase 2). Nothing here is truth: a finding becomes an
 * intervention only after {@link MaterialityGate} finds it grounded, and an
 * intervention is EdrakQi speaking — never EdrakQi deciding.
 *
 * @param type                   one of the §6.0 semantic types
 * @param targetObjectIds        governed public ids the finding is about
 * @param claim                  what the evaluator says, in one sentence
 * @param evidenceQuote          a verbatim span of the turn the finding rests on
 * @param confidenceBand         HIGH, MEDIUM or LOW — the evaluator's own estimate, never a fact
 * @param discriminatingQuestion for AMBIGUITY, the minimum question that separates the readings
 */
public record SemanticFinding(
        String type,
        List<String> targetObjectIds,
        String claim,
        String evidenceQuote,
        String confidenceBand,
        String discriminatingQuestion) {

    public static final List<String> TYPES = List.of("CONTRADICTION", "AMBIGUITY", "KNOWLEDGE_GAP",
            "RELEVANT_KNOWLEDGE", "CONFIRMATION_REQUIRED", "RELATIONSHIP_DISCOVERY", "CONSTITUTION_CONCERN");

    public SemanticFinding {
        targetObjectIds = targetObjectIds == null ? List.of() : List.copyOf(targetObjectIds);
    }
}
