package com.isc.edrak.manufacturing;

import com.isc.edrak.aspectauthority.gate.GateVerdict;
import com.isc.edrak.capabilitygap.CapabilityGap;
import com.isc.edrak.review.ExperienceFacets;
import com.isc.edrak.review.ExperienceJourneyService;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What keeps one confirmed experience from ready-to-build, read from its readiness exactly as the review page reads
 * it (ADR-093). Nothing is computed that the readiness did not already say: each failing facet and check becomes one
 * blocker, named by what would remove it, so the engine can put one task in front of one person for each.
 *
 * <p>The blockers, and what each one reads:
 * <ul>
 *   <li>{@code FACET:<code>} — a facet knowledge or a decision covers (business model, who bears each cost, whose
 *       data, who does what by hand, how it learns, where it stops, what law binds it) is not covered — missing,
 *       proposed, or CONTRADICTED: its covering evidence has an open contradiction, and the task is to resolve it
 *       (ADR-093 amendment 2);</li>
 *   <li>{@code OUTCOME_METRIC} — the outcome facet: no confirmed metric for the area, or the outcome not said;</li>
 *   <li>{@code PRINCIPLES} — no principle named on the version;</li>
 *   <li>{@code PERSONAS} — a persona not defined or not confirmed;</li>
 *   <li>{@code TRANSACTION_PATTERN} — no confirmed pattern, or one that does not say money, trust and disputes
 *       (ADR-087: those three are the pattern's alone);</li>
 *   <li>{@code ASSEMBLY} — no journey, an unconfirmed one, or one the checks refuse (validator, blueprint, budget,
 *       the pattern's flows, a capability neither registered nor a declared gap);</li>
 *   <li>{@code DECISIONS} — a decision about it left proposed;</li>
 *   <li>{@code GAP:<GAP-…>} — a declared capability gap nobody owns (OPEN or DECLINED);</li>
 *   <li>{@code CRITIC} — the critic found a violation, or has not run on what stands;</li>
 *   <li>{@code GATE} — ready to build, and EdrakQi's constitutional gate has no PASS on this version;</li>
 *   <li>{@code PRINCIPLE_EVIDENCE:<code>}, {@code VISION_EVIDENCE:<code>} — ruling A5: a principle the version names, or a
 *       vision statement that applies to its areas, has no confirmed evidence bound to the version (added by the
 *       engine from {@link ConstitutionalRequirements}, while the gate is switched on).</li>
 * </ul>
 */
final class Blockers {

    /**
     * One blocker: its key (unique per experience), kind, subject and what the record says.
     *
     * @param contradicted ADR-093 amendment 2: for a CONTRADICTED facet, each open contradiction on its covering
     *                     evidence, as {@code REL-…}, the covering side and the other side; empty otherwise
     */
    record Blocker(String key, String kind, String subject, String detail, boolean proposed,
                   List<ExperienceJourneyService.Contradiction> contradicted) {

        Blocker {
            contradicted = contradicted == null ? List.of() : List.copyOf(contradicted);
        }

        Blocker(String key, String kind, String subject, String detail, boolean proposed) {
            this(key, kind, subject, detail, proposed, List.of());
        }

        /** A facet whose covering evidence an open contradiction disputes: resolving it is the next step. */
        boolean isContradiction() {
            return !contradicted.isEmpty();
        }
    }

    static final String FACET = "FACET";
    static final String OUTCOME_METRIC = "OUTCOME_METRIC";
    static final String PRINCIPLES = "PRINCIPLES";
    static final String PERSONAS = "PERSONAS";
    static final String TRANSACTION_PATTERN = "TRANSACTION_PATTERN";
    static final String ASSEMBLY = "ASSEMBLY";
    static final String DECISIONS = "DECISIONS";
    static final String GAP = "GAP";
    static final String CRITIC = "CRITIC";
    static final String GATE = "GATE";
    static final String PRINCIPLE_EVIDENCE = "PRINCIPLE_EVIDENCE";
    static final String VISION_EVIDENCE = "VISION_EVIDENCE";

    /** The feasibility checks that a journey of its own removes. */
    static final List<String> JOURNEY_CHECKS = List.of("assembly", "validator", "blueprint", "budget", "pattern-flows");

    private Blockers() {
    }

    /**
     * @param gaps   the experience's declared gaps, as the register holds them
     * @param gate   EdrakQi's latest constitutional-gate verdict on it, or null
     * @param gateOn whether the gate is switched on (ADR-068); off, nothing waits on it
     */
    static List<Blocker> of(ExperienceJourneyService.Journey journey, List<CapabilityGap> gaps, GateVerdict gate,
                            boolean gateOn) {
        var readiness = journey == null ? null : journey.readiness();
        if (readiness == null) {
            return List.of();
        }
        var out = new LinkedHashMap<String, Blocker>();
        var facets = new LinkedHashMap<String, ExperienceJourneyService.FacetCoverage>();
        readiness.facets().forEach(f -> facets.put(f.code(), f));
        Map<String, ExperienceJourneyService.Check> checks = new LinkedHashMap<>();
        readiness.approval().checks().forEach(c -> checks.put("approval:" + c.key(), c));
        readiness.feasibility().checks().forEach(c -> checks.put("feasibility:" + c.key(), c));

        // The outcome: said for the person and for ISC, and measured by a confirmed metric of the area.
        var outcome = facets.get("outcome");
        if (outcome != null && !covered(outcome)) {
            var missing = stage(journey, "outcome").map(ExperienceJourneyService.Stage::missing).orElse(List.of());
            var proposed = outcome.evidence().stream().filter(i -> "metric".equals(i.note())
                    && "PROPOSED".equals(i.state())).map(ExperienceJourneyService.Item::id).toList();
            var said = new ArrayList<String>(missing);
            if (!proposed.isEmpty()) {
                said.add(String.join(", ", proposed) + " proposed: a person with authority over the area confirms it");
            }
            put(out, OUTCOME_METRIC, null, said.isEmpty() ? outcome.question() : String.join("; ", said),
                    missing.isEmpty() && !proposed.isEmpty());
        }
        var personas = facets.get("personas");
        if (personas != null && !covered(personas)) {
            var check = checks.get("approval:personas");
            put(out, PERSONAS, null, check == null ? personas.question() : check.detail());
        }
        // The principles it answers to: named on the version, then the critic's word on them.
        var principles = facets.get("principles");
        var named = stage(journey, "constitution").map(s -> !s.items().isEmpty()).orElse(false);
        if (principles != null && !covered(principles) && !named) {
            put(out, PRINCIPLES, null, principles.question());
        }
        // How value changes hands: a confirmed pattern that says money, trust and disputes (ADR-087).
        var pattern = checks.get("approval:transaction-pattern");
        var patternOnlyOpen = ExperienceFacets.PATTERN_ONLY.stream().map(facets::get)
                .filter(f -> f != null && !covered(f)).map(ExperienceJourneyService.FacetCoverage::title).toList();
        if ((pattern != null && !pattern.ok()) || !patternOnlyOpen.isEmpty()) {
            put(out, TRANSACTION_PATTERN, null, pattern != null && !pattern.ok() ? pattern.detail()
                    : "no confirmed pattern says: " + String.join(", ", patternOnlyOpen));
        }
        // Every other facet a person's knowledge or decision covers.
        for (var f : readiness.facets()) {
            if (f.structural() || ExperienceFacets.PATTERN_ONLY.contains(f.code()) || covered(f)) {
                continue;
            }
            if (ExperienceJourneyService.CONTRADICTED.equals(f.status())) {
                // ADR-093 amendment 2: covered, and disputed. Resolving the contradiction is the next step.
                var key = key(FACET, f.code());
                out.putIfAbsent(key, new Blocker(key, FACET, f.code(), contradictedDetail(f), false,
                        f.contradictions()));
                continue;
            }
            put(out, FACET, f.code(), facetDetail(f), "PROPOSED".equals(f.status()));
        }
        // The journey: drawn, confirmed, valid, storyboarded, within budget and carrying the pattern's flows.
        var journeyWords = new ArrayList<String>();
        var journeyFacet = facets.get("journey");
        if (journeyFacet != null && !covered(journeyFacet)) {
            var approval = checks.get("approval:assembly");
            journeyWords.add(approval == null ? journeyFacet.question() : approval.detail());
        }
        for (var key : JOURNEY_CHECKS) {
            var c = checks.get("feasibility:" + key);
            if (c != null && !c.ok() && !journeyWords.contains(c.detail())) {
                journeyWords.add(c.detail());
            }
        }
        var owedGaps = gaps == null ? List.<CapabilityGap>of() : gaps.stream()
                .filter(g -> g.getState() == CapabilityGap.State.OPEN || g.getState() == CapabilityGap.State.DECLINED)
                .toList();
        var capabilities = facets.get("capabilities");
        var capabilityCheck = checks.get("feasibility:capabilities");
        if (owedGaps.isEmpty() && ((capabilities != null && !covered(capabilities))
                || (capabilityCheck != null && !capabilityCheck.ok()))) {
            // Not covered and no gap waits for an owner: a capability the journey does not carry, or one proposed.
            journeyWords.add(capabilityCheck != null && !capabilityCheck.ok() ? capabilityCheck.detail()
                    : "a capability it names is neither confirmed in ISC's register nor a gap a person of ISC owns");
        }
        if (!journeyWords.isEmpty()) {
            put(out, ASSEMBLY, null, String.join("; ", journeyWords));
        }
        var decisions = checks.get("approval:decisions");
        if (decisions != null && !decisions.ok()) {
            put(out, DECISIONS, null, decisions.detail());
        }
        for (var g : owedGaps) {
            put(out, GAP, g.getPublicId(), g.getExperiencePublicId() + " needs it at step " + g.getStepKey() + " ("
                    + g.getCapabilityRef() + "): nothing ISC provides serves it. " + g.getState().name()
                    + (g.getState() == CapabilityGap.State.DECLINED ? ", declined: " + g.getDecisionReason() : ""));
        }
        var critic = checks.get("feasibility:critic");
        if ((critic != null && !critic.ok()) || (principles != null && named && !covered(principles))) {
            put(out, CRITIC, null, critic != null && !critic.ok() ? critic.detail()
                    : "the critic has not run on the experience as it stands");
        }
        if ("BUILD_READY".equals(readiness.state()) && gateOn && (gate == null
                || gate.experienceVersion() != journey.version() || gate.verdict() != GateVerdict.Verdict.PASS)) {
            put(out, GATE, null, gate == null || gate.experienceVersion() != journey.version()
                    ? "EdrakQi's constitutional gate has not judged v" + journey.version() + " yet"
                    : gate.verdict() + ": " + String.join(", ", gate.reasons()));
        }
        return List.copyOf(out.values());
    }

    /** The key a blocker is stored under: its kind, and its subject where it has one. */
    static String key(String kind, String subject) {
        return subject == null ? kind : kind + ":" + subject;
    }

    private static void put(Map<String, Blocker> out, String kind, String subject, String detail) {
        put(out, kind, subject, detail, false);
    }

    /** @param proposed something stands for it that only waits for a person with authority to confirm */
    private static void put(Map<String, Blocker> out, String kind, String subject, String detail, boolean proposed) {
        var key = key(kind, subject);
        out.putIfAbsent(key, new Blocker(key, kind, subject, detail == null || detail.isBlank() ? kind : detail,
                proposed));
    }

    private static boolean covered(ExperienceJourneyService.FacetCoverage f) {
        return "COVERED".equals(f.status());
    }

    /** "Who does what by hand: contradicted (REL-…: KN-… against KN-…) — …". */
    static String contradictedDetail(ExperienceJourneyService.FacetCoverage f) {
        var rels = f.contradictions().stream().map(ExperienceJourneyService.Contradiction::relationship).distinct()
                .toList();
        return f.title() + ": contradicted (" + String.join("; ", f.contradictions().stream()
                .map(c -> c.relationship() + ": " + c.covering() + " against "
                        + (c.withheld() ? "a record you are not cleared to read" : c.other())).toList())
                + ") — what covers it is disputed on the record; a person with authority over the area resolves "
                + String.join(", ", rels) + ": in favour of " + String.join(", ", f.contradictions().stream()
                .map(ExperienceJourneyService.Contradiction::covering).distinct().toList())
                + " and the facet is covered again, against it and the facet is missing";
    }

    private static String facetDetail(ExperienceJourneyService.FacetCoverage f) {
        if ("PROPOSED".equals(f.status())) {
            var waiting = f.evidence().stream().filter(i -> "PROPOSED".equals(i.state()))
                    .map(ExperienceJourneyService.Item::id).toList();
            return f.title() + ": " + (waiting.isEmpty() ? "proposed" : String.join(", ", waiting) + " proposed")
                    + ", waiting for a person with authority over the area to confirm it";
        }
        return f.title() + ": " + f.question();
    }

    private static java.util.Optional<ExperienceJourneyService.Stage> stage(ExperienceJourneyService.Journey journey,
                                                                           String key) {
        return journey.stages() == null ? java.util.Optional.empty()
                : journey.stages().stream().filter(s -> key.equals(s.key())).findFirst();
    }
}
