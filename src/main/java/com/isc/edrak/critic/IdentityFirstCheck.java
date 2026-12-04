package com.isc.edrak.critic;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Identity First, and its close relative Know Once, Reuse Responsibly
 * (section 13).
 *
 * <p>The principle: "Use trusted identity and context before asking the human
 * to re-declare known information." The normative test seeded with it: "Every
 * field a person is asked to supply must be one no authorized system already
 * holds for them."
 *
 * <p>In an assembly, that becomes decidable. An outcome is information the
 * enterprise holds once some step has produced it, or once a precondition has
 * declared it available from context. A step that produces an outcome the
 * assembly already has is re-collecting it, and if that step also asks the
 * person for something, it is asking them to re-declare what is known.
 *
 * <p>The distinction between the two cases is deliberate. Producing an outcome
 * twice with no interaction wastes a call to a capability, which is a
 * shortest-path concern. Producing it twice while asking the person is the
 * Identity First violation itself, and it is reported as the more serious of
 * the two because it is the person who pays.
 */
@Component
public class IdentityFirstCheck implements PrincipleCheck {

    static final String PRINCIPLE = "identity-first";

    @Override
    public String principleCode() {
        return PRINCIPLE;
    }

    @Override
    public List<CritiqueFindingDraft> check(CritiqueSubject subject) {
        if (!subject.hasAssembly()) {
            return List.of(CritiqueFindingDraft.advisory(PRINCIPLE, "NO_ASSEMBLY", null,
                    "This experience has no confirmed assembly, so what it asks the person to "
                            + "supply cannot be checked against what is already known.",
                    Map.of()));
        }

        var findings = new ArrayList<CritiqueFindingDraft>();
        // Available before any step runs: section 14.1's "precondition, or
        // external context".
        var known = new HashMap<String, String>();
        for (var precondition : subject.assembly().getPreconditions()) {
            known.put(precondition, "precondition");
        }

        for (var node : subject.assembly().getNodes()) {
            for (var outcome : node.getProducesOutcomes()) {
                var alreadyKnownFrom = known.get(outcome);
                if (alreadyKnownFrom == null) {
                    known.put(outcome, node.getNodeKey());
                    continue;
                }

                var evidence = new java.util.LinkedHashMap<String, Object>();
                evidence.put("outcome", outcome);
                evidence.put("alreadyProvidedBy", alreadyKnownFrom);
                evidence.put("collectedAgainBy", node.getNodeKey());

                if (node.declaresInteraction() && node.getInteractionCost() > 0) {
                    evidence.put("interactionCost", node.getInteractionCost());
                    findings.add(CritiqueFindingDraft.violation(PRINCIPLE, "RECOLLECTION",
                            node.getNodeKey(),
                            ("Step %s asks the person for %s, which %s already provides. "
                                    + "Identity First requires trusted context to be reused "
                                    + "rather than re-declared.")
                                    .formatted(CritiqueFindingDraft.quoted(node.getNodeKey()), CritiqueFindingDraft.quoted(outcome),
                                            describe(alreadyKnownFrom)),
                            evidence));
                } else {
                    findings.add(CritiqueFindingDraft.advisory(PRINCIPLE, "REDUNDANT_PRODUCTION",
                            node.getNodeKey(),
                            ("Step %s produces %s, which %s already provides. Nobody is "
                                    + "asked twice, but the capability runs for nothing.")
                                    .formatted(CritiqueFindingDraft.quoted(node.getNodeKey()), CritiqueFindingDraft.quoted(outcome),
                                            describe(alreadyKnownFrom)),
                            evidence));
                }
            }
        }
        return findings;
    }

    private static String describe(String source) {
        return "precondition".equals(source)
                ? "a precondition"
                : "step " + CritiqueFindingDraft.quoted(source);
    }
}
