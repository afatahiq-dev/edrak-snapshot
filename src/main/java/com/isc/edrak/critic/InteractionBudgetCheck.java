package com.isc.edrak.critic;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Every Click Must Earn Its Existence (section 13) — the excess-click check of
 * M9's definition of done.
 *
 * <p>Its normative test, seeded with the principle, has two halves: "Every
 * interaction in the assembly maps to a state change, a consent, or a
 * disambiguation; the interaction budget is not exceeded." Both are checked
 * here, and they fail differently.
 *
 * <p>An interaction that produces no outcome and claims a state change is
 * claiming something the assembly contradicts: nothing changed. That is the
 * click that has not earned its existence, and it is a violation regardless of
 * the budget.
 *
 * <p>The budget itself is section 12's "expected deliberate actions for dominant
 * intent". Exceeding it is a violation stated in numbers, because that is what
 * makes it arguable — an author who thinks the budget is wrong can say so and
 * change it, which is a different conversation from being told the design is
 * bad.
 *
 * <p>Silence is not compliance. An assembly declaring no interactions at all is
 * not a zero-cost experience; it is an experience nobody has costed, and it is
 * reported as such.
 */
@Component
public class InteractionBudgetCheck implements PrincipleCheck {

    static final String PRINCIPLE = "every-click-earns-existence";

    @Override
    public String principleCode() {
        return PRINCIPLE;
    }

    @Override
    public List<CritiqueFindingDraft> check(CritiqueSubject subject) {
        var budget = subject.experience().getInteractionBudget();
        if (!subject.hasAssembly()) {
            return List.of(CritiqueFindingDraft.advisory(PRINCIPLE, "NO_ASSEMBLY", null,
                    "This experience has no confirmed assembly, so its interaction budget "
                            + "has not been tested against anything.",
                    budget == null ? Map.of() : Map.of("interactionBudget", budget)));
        }

        var findings = new ArrayList<CritiqueFindingDraft>();
        var declared = 0;
        var total = 0;

        for (var node : subject.assembly().getNodes()) {
            if (!node.declaresInteraction()) {
                continue;
            }
            declared++;
            total += node.getInteractionCost();

            if (node.getInteractionCost() > 0 && node.getProducesOutcomes().isEmpty()) {
                findings.add(CritiqueFindingDraft.violation(PRINCIPLE, "UNEARNED_INTERACTION",
                        node.getNodeKey(),
                        ("Step %s asks the person for %d deliberate action(s) and produces "
                                + "no outcome. A click must change state, express consent or "
                                + "resolve ambiguity; this one changes nothing the assembly "
                                + "records.")
                                .formatted(CritiqueFindingDraft.quoted(node.getNodeKey()), node.getInteractionCost()),
                        Map.of("step", node.getNodeKey(),
                                "interactionCost", node.getInteractionCost(),
                                "justification",
                                String.valueOf(node.getInteractionJustification()),
                                "produces", node.getProducesOutcomes())));
            }
        }

        if (declared == 0) {
            findings.add(CritiqueFindingDraft.advisory(PRINCIPLE, "INTERACTIONS_UNDECLARED", null,
                    ("No step declares what it asks of the person, so the interaction budget "
                            + "cannot be checked. An assembly that is silent about its cost is "
                            + "not a free one.").formatted(),
                    Map.of("steps", subject.assembly().getNodes().size())));
            return findings;
        }

        if (budget == null) {
            findings.add(CritiqueFindingDraft.advisory(PRINCIPLE, "BUDGET_UNSET", null,
                    ("The assembly costs the person %d deliberate action(s), but the "
                            + "experience sets no interaction budget, so there is nothing to "
                            + "hold it to.").formatted(total),
                    Map.of("declaredCost", total)));
            return findings;
        }

        if (total > budget) {
            var evidence = new LinkedHashMap<String, Object>();
            evidence.put("interactionBudget", budget);
            evidence.put("declaredCost", total);
            evidence.put("over", total - budget);
            evidence.put("interactions", interactionBreakdown(subject));
            findings.add(CritiqueFindingDraft.violation(PRINCIPLE, "BUDGET_EXCEEDED", null,
                    ("The assembly asks the person for %d deliberate action(s) against a "
                            + "budget of %d — %d over. Either the composition is longer than "
                            + "the experience intends, or the budget no longer reflects it.")
                            .formatted(total, budget, total - budget),
                    evidence));
        }
        return findings;
    }

    /** Which steps the cost is spent on, so an author knows where to look. */
    private static List<Map<String, Object>> interactionBreakdown(CritiqueSubject subject) {
        var breakdown = new ArrayList<Map<String, Object>>();
        for (var node : subject.assembly().getNodes()) {
            if (node.declaresInteraction() && node.getInteractionCost() > 0) {
                breakdown.add(Map.of(
                        "step", node.getNodeKey(),
                        "cost", node.getInteractionCost(),
                        "justification", String.valueOf(node.getInteractionJustification())));
            }
        }
        return breakdown;
    }
}
