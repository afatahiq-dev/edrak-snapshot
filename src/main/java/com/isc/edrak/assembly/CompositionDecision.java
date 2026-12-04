package com.isc.edrak.assembly;

import com.isc.edrak.common.Classification;
import com.isc.edrak.decision.RecordDecisionCommand;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The decision that says why an experience is composed as it is, drafted by
 * EdrakQi from the journey an agent proposed (ADR-084).
 *
 * <p>The critic's {@code explain-preserve-trust} check fails an experience
 * with no confirmed decision behind its composition, and on 25 October every
 * one of the 55 experiences failed it: EdrakQi asked for that decision only
 * inside a negotiation, and production had never held one. Now the journey
 * brings its own draft. Everything in it is read from the record: the pains
 * the experience is linked to, each step's capability and whether ISC holds
 * it, what each step brings about and which later step or the outcome needs
 * it. Nothing is inferred, and the agent's own reason, when it gives one, is
 * quoted as theirs. The draft is PROPOSED; a person with authority over the
 * experience's areas confirms it, and only then does the check pass.
 */
public final class CompositionDecision {

    /** Who drafts it: EdrakQi itself, never the agent that proposed the journey. */
    public static final String DRAFTED_BY = "edrakqi";

    /** How a draft is known again when the journey is proposed anew, so the new draft supersedes it. */
    public static final String TITLE_PREFIX = "How it is composed: ";

    /**
     * What the draft is written from.
     *
     * @param pains     the confirmed pains linked to the experience: {@code ref}, {@code statement}
     * @param why       the proposing agent's own reason for the composition, or null
     * @param proposer  who proposed the journey, quoted with {@code why}
     */
    public record Inputs(String experienceRef, String experienceName, List<String> domainCodes,
                         Classification classification, String ownerFunction, String assemblyRef,
                         long assemblyVersion, List<Journey.Step> steps, List<String> success,
                         List<String> principles, List<Map<String, Object>> pains, String why, String proposer,
                         String supersedes) {
    }

    private CompositionDecision() {
    }

    public static RecordDecisionCommand draft(Inputs in) {
        return draft(in, Map.of());
    }

    /**
     * As {@link #draft(Inputs)}, naming each gap's owner (ADR-086).
     *
     * @param gapNotes per gap step id, the gap filed for it and who closes it, e.g. {@code GAP-00000003, ISC builds
     *                 it, owned by PLATFORM}; a step with no note is said to wait for ISC to name its owner
     */
    public static RecordDecisionCommand draft(Inputs in, Map<String, String> gapNotes) {
        var notes = gapNotes == null ? Map.<String, String>of() : gapNotes;
        var steps = in.steps();
        var gaps = steps.stream().filter(Journey.Step::gap).toList();
        var held = steps.size() - gaps.size();

        var context = new StringBuilder();
        if (in.pains() == null || in.pains().isEmpty()) {
            context.append("No confirmed pain is linked to ").append(in.experienceName()).append(" (")
                    .append(in.experienceRef()).append(") yet, so nothing on the record says whose pain this "
                            + "composition removes.");
        } else {
            context.append(in.experienceName()).append(" (").append(in.experienceRef())
                    .append(") is there to remove what people said: ");
            var said = new ArrayList<String>();
            for (var p : in.pains()) {
                said.add("“" + p.get("statement") + "” (" + p.get("ref") + ")");
            }
            context.append(String.join("; ", said)).append('.');
        }
        context.append(" A journey for it was proposed as ").append(in.assemblyRef()).append(" v")
                .append(in.assemblyVersion()).append(", and how it is composed has to be written down for the "
                        + "person it affects and for an auditor.");

        var decision = new StringBuilder("Compose it in ").append(steps.size()).append(" step(s):");
        for (int i = 0; i < steps.size(); i++) {
            var s = steps.get(i);
            decision.append("\n").append(i + 1).append(". ").append(s.label()).append(" (").append(s.actor())
                    .append(s.phase().isEmpty() ? "" : ", " + s.phase()).append("): ")
                    .append(s.gap() ? "a declared gap, nothing in ISC's register serves it"
                            + (notes.containsKey(s.id()) ? " (" + notes.get(s.id()) + ")" : "")
                            : "ISC's capability " + s.capability());
        }

        var rationale = new StringBuilder();
        if (in.why() != null && !in.why().isBlank()) {
            rationale.append(in.proposer()).append(" said: “").append(in.why().strip()).append("”\n");
        }
        rationale.append("Each step is there for what it brings about:");
        for (int i = 0; i < steps.size(); i++) {
            var s = steps.get(i);
            rationale.append("\n- ").append(s.id()).append(" brings about ").append(String.join(", ", s.produces()))
                    .append(", which ").append(neededBy(s, steps.subList(i + 1, steps.size()), in.success()))
                    .append('.');
        }
        if (in.principles() != null && !in.principles().isEmpty()) {
            rationale.append("\nIt answers to: ").append(String.join(", ", in.principles())).append('.');
        }

        var alternatives = new ArrayList<Map<String, Object>>();
        if (held > 0) {
            alternatives.add(alternative("Build every step new",
                    "ISC already holds the capability for " + held + " of the " + steps.size()
                            + " steps (assemble-before-build)."));
        }
        for (var g : gaps) {
            alternatives.add(alternative("Serve '" + g.label() + "' with a capability ISC holds",
                    "nothing in ISC's register matched it when the journey was proposed; "
                            + (notes.containsKey(g.id()) ? g.capability() + " is " + notes.get(g.id())
                            : "ISC has yet to name who builds or acquires " + g.capability() + " and who owns it")
                            + "."));
        }

        var consequences = "Confirming this commits ISC to the journey as composed"
                + (gaps.isEmpty() ? "." : ", and to closing " + gaps.size() + " capability gap(s) before it can "
                        + "run: each is ISC's demand, and it can be built only once a person of ISC owns every one "
                        + "(ADR-086).")
                + " EdrakQi drafted it from the record; it holds only once a person with authority over "
                + (in.domainCodes() == null || in.domainCodes().isEmpty() ? "the experience's areas"
                        : String.join(", ", in.domainCodes())) + " confirms it.";

        return new RecordDecisionCommand(TITLE_PREFIX + in.experienceName(), context.toString(), decision.toString(),
                rationale.toString(), alternatives, consequences, in.experienceRef(), List.of(),
                in.domainCodes(), in.classification(), in.ownerFunction(), null, in.supersedes());
    }

    /** Which later step, or the outcome, needs what this step brings about; said plainly when nothing does. */
    private static String neededBy(Journey.Step step, List<Journey.Step> later, List<String> success) {
        var needs = new ArrayList<String>();
        for (var l : later) {
            if (l.requires().stream().anyMatch(step.produces()::contains)) {
                needs.add(l.id());
            }
        }
        if (success != null && success.stream().map(Journey::snake).anyMatch(step.produces()::contains)) {
            needs.add("the outcome");
        }
        if (needs.isEmpty()) {
            return "neither a later step nor the outcome needs: a reviewer asks whether it earns its place";
        }
        var who = needs.size() == 1 ? needs.get(0)
                : String.join(", ", needs.subList(0, needs.size() - 1)) + " and " + needs.get(needs.size() - 1);
        return who + (needs.size() == 1 ? " needs" : " need");
    }

    private static Map<String, Object> alternative(String option, String reason) {
        var m = new LinkedHashMap<String, Object>();
        m.put("option", option);
        m.put("reason", reason);
        return m;
    }
}
