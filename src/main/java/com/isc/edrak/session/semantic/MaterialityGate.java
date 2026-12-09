package com.isc.edrak.session.semantic;

import java.util.ArrayList;
import java.util.List;

/**
 * The rule between an evaluator's finding and an intervention: a finding
 * must cite a governed object the session knows (its package or what it
 * touched) or quote a verbatim span of the turn. Anything else is the
 * evaluator talking to itself and is dropped, counted, never delivered.
 *
 * <p>Deterministic, like every Phase 1 rule; the evaluator is the only
 * non-deterministic element and it stands on the far side of this gate.
 * Designed in docs/specification/agent-relationship-protocol/
 * wp3-semantic-evaluator-design.md ("Shape").
 */
public final class MaterialityGate {

    public record Outcome(List<SemanticFinding> admitted, List<Dropped> dropped) {
    }

    public record Dropped(SemanticFinding finding, String reason) {
    }

    public Outcome admit(SemanticContext context, List<SemanticFinding> findings) {
        var admitted = new ArrayList<SemanticFinding>();
        var dropped = new ArrayList<Dropped>();
        for (var finding : findings == null ? List.<SemanticFinding>of() : findings) {
            var reason = reasonToDrop(context, finding);
            if (reason == null) {
                admitted.add(finding);
            } else {
                dropped.add(new Dropped(finding, reason));
            }
        }
        return new Outcome(List.copyOf(admitted), List.copyOf(dropped));
    }

    static String reasonToDrop(SemanticContext context, SemanticFinding finding) {
        if (finding == null || finding.type() == null || !SemanticFinding.TYPES.contains(finding.type())) {
            return "unknown_type";
        }
        // Checked against the turn as it was written, not as the evaluator saw it.
        // The evaluator is shown the turn cut at LlmSemanticEvaluator.TURN_CHARS
        // with EdrakQi's marks rewritten as "[quoted: …" (QuotedData), so a quote
        // of a rewritten mark, of the cut marker, or of anything past the cut is
        // not in the turn and is dropped as quote_not_verbatim. That fails safe —
        // a finding is lost, a false quote is never delivered — and is intended.
        var quote = finding.evidenceQuote() == null ? "" : finding.evidenceQuote().strip();
        var quoted = !quote.isEmpty() && context.turnText() != null && context.turnText().contains(quote);
        if (!quote.isEmpty() && !quoted) {
            return "quote_not_verbatim";
        }
        var unknownTarget = finding.targetObjectIds().stream().filter(id -> !context.knows(id)).findFirst();
        if (unknownTarget.isPresent()) {
            return "target_not_in_session:" + unknownTarget.get();
        }
        if (finding.targetObjectIds().isEmpty() && !quoted) {
            return "ungrounded";
        }
        if ("AMBIGUITY".equals(finding.type())
                && (finding.discriminatingQuestion() == null || finding.discriminatingQuestion().isBlank())) {
            return "ambiguity_without_question";
        }
        return null;
    }
}
