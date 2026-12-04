package com.isc.edrak.session.semantic;

import java.util.List;

/**
 * The Phase 2 port (WP3): a candidate behind a seam, exactly as
 * {@link com.isc.edrak.ingestion.CognitiveExtractor} is for documents.
 *
 * <p>No implementation of this port is wired in any deployment until the
 * evaluator has passed its own frozen precision gold and Architecture has
 * pinned the qualified candidate — {@link SemanticEvaluatorConfiguration}
 * refuses to start otherwise. Every intervention that reaches a session
 * today is deterministic (ARP-001 v1.1 §6.2, scenario A14).
 */
public interface SemanticEvaluator {

    /** Pinned identity: provider, model and prompt hash — what the qualification result is attributable to. */
    String identity();

    /** Zero or more findings about one turn. Never a state change; never a confirmation. */
    List<SemanticFinding> evaluate(SemanticContext context);
}
