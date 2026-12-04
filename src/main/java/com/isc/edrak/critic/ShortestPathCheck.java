package com.isc.edrak.critic;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/**
 * Shortest Path to Outcome (section 13).
 *
 * <p>Its normative test: "No step can be removed without losing a state change,
 * a consent, or a legal requirement." Edrak cannot decide the legal
 * requirement, but it can find the clearest case of a step that could be
 * removed — one whose outcomes nothing needs.
 *
 * <p>A step producing an outcome that no other step requires and the success
 * condition does not name is work done for nothing. Where that step also asks
 * the person for something, the cost falls on them, and the finding says so.
 */
@Component
public class ShortestPathCheck implements PrincipleCheck {

    static final String PRINCIPLE = "shortest-path";

    @Override
    public String principleCode() {
        return PRINCIPLE;
    }

    @Override
    public List<CritiqueFindingDraft> check(CritiqueSubject subject) {
        if (!subject.hasAssembly()) {
            return List.of();
        }

        var needed = new HashSet<>(subject.assembly().getSuccessRequires());
        subject.assembly().getNodes().forEach(node -> needed.addAll(node.getRequiresOutcomes()));

        var findings = new ArrayList<CritiqueFindingDraft>();
        for (var node : subject.assembly().getNodes()) {
            if (node.getProducesOutcomes().isEmpty()) {
                continue;
            }
            var unused = node.getProducesOutcomes().stream()
                    .filter(outcome -> !needed.contains(outcome))
                    .toList();
            if (unused.size() < node.getProducesOutcomes().size()) {
                continue;
            }

            var costsThePerson = node.declaresInteraction() && node.getInteractionCost() > 0;
            var evidence = Map.<String, Object>of(
                    "step", node.getNodeKey(),
                    "unusedOutcomes", unused,
                    "interactionCost", costsThePerson ? node.getInteractionCost() : 0);

            if (costsThePerson) {
                findings.add(CritiqueFindingDraft.violation(PRINCIPLE, "EFFORT_FOR_NOTHING",
                        node.getNodeKey(),
                        ("Step %s asks the person for %d deliberate action(s) to produce %s, "
                                + "which nothing requires and success does not need.")
                                .formatted(CritiqueFindingDraft.quoted(node.getNodeKey()), node.getInteractionCost(),
                                        CritiqueFindingDraft.quoted(unused)),
                        evidence));
            } else {
                findings.add(CritiqueFindingDraft.advisory(PRINCIPLE, "UNUSED_OUTCOME",
                        node.getNodeKey(),
                        ("Step %s produces %s, which nothing requires and success does not "
                                + "name. It may be needed outside this assembly; if not, it "
                                + "can be removed.")
                                .formatted(CritiqueFindingDraft.quoted(node.getNodeKey()), CritiqueFindingDraft.quoted(unused)),
                        evidence));
            }
        }
        return findings;
    }
}
