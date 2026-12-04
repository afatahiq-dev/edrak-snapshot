package com.isc.edrak.critic;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Explain and Preserve Trust (section 13) — the explainability check of M9's
 * definition of done.
 *
 * <p>The principle: "Important decisions, failures and exceptions must be
 * understandable and traceable." Its seeded normative test: "Every refusal,
 * failure and exception carries a reason the person can act on and a trace an
 * auditor can follow."
 *
 * <p>Edrak cannot read an experience's messages, so it cannot decide whether a
 * refusal is understandable to the person. What it can decide is the second
 * half — whether a trace exists — and that is grounded in data it owns.
 *
 * <p>Two things make an experience traceable. Its composition has to have
 * recorded decisions: an experience assembled this way for reasons nobody wrote
 * down cannot be explained to anyone later, and the step whose purpose is
 * invisible is the one a future agent will remove. And an experience that gates
 * — that has a step producing an outcome others depend on, which can therefore
 * refuse — is where a reason matters most.
 *
 * <p>What this check does not claim is that a passing experience explains
 * itself well. It reports that the material for an explanation exists, which is
 * a necessary condition and not a sufficient one, and it says so.
 */
@Component
public class ExplainTrustCheck implements PrincipleCheck {

    static final String PRINCIPLE = "explain-preserve-trust";

    /**
     * The check that no confirmed decision explains the composition. While the version is only proposed it is a
     * question to put to the person, not a violation to put to the agent (ruling of 1 November 2026, ADR-012
     * amendment 1): {@code InterventionTriggers} raises it as a concern only once the version is confirmed.
     */
    public static final String UNRECORDED_REASONING = "UNRECORDED_REASONING";

    @Override
    public String principleCode() {
        return PRINCIPLE;
    }

    @Override
    public List<CritiqueFindingDraft> check(CritiqueSubject subject) {
        var findings = new ArrayList<CritiqueFindingDraft>();

        if (subject.decisionCount() == 0) {
            findings.add(CritiqueFindingDraft.violation(PRINCIPLE, UNRECORDED_REASONING, null,
                    "No confirmed decision explains why this experience is composed as it is. "
                            + "A design whose reasoning was never written down cannot be "
                            + "explained to the person it affects, or to an auditor, and the "
                            + "step whose purpose is invisible is the one that gets removed.",
                    Map.of("experience", subject.experience().getExperience().getCode(),
                            "confirmedDecisions", 0)));
        }

        if (!subject.hasAssembly()) {
            findings.add(CritiqueFindingDraft.advisory(PRINCIPLE, "NO_ASSEMBLY", null,
                    "This experience has no confirmed assembly, so where it can refuse the "
                            + "person is not yet known.",
                    Map.of()));
            return findings;
        }

        // A step others depend on is a step that can stop the experience. That
        // is where a person is refused, and where a reason is owed.
        var gating = new ArrayList<String>();
        for (var edge : subject.assembly().getEdges()) {
            if (!gating.contains(edge.getFromNodeKey())) {
                gating.add(edge.getFromNodeKey());
            }
        }
        if (!gating.isEmpty()) {
            findings.add(CritiqueFindingDraft.advisory(PRINCIPLE, "REFUSAL_PATHS_UNVERIFIED",
                    null,
                    ("%d step(s) gate the outcome and can therefore refuse the person: %s. "
                            + "Whether each refusal carries a reason they can act on is not "
                            + "decidable from the assembly, and needs a human reviewer.")
                            .formatted(gating.size(), CritiqueFindingDraft.quoted(gating)),
                    Map.of("gatingSteps", gating)));
        }
        return findings;
    }
}
