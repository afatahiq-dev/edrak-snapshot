package com.isc.edrak.aspectauthority.gate;

import com.isc.edrak.aspectauthority.gate.GateVerdict.Check;
import com.isc.edrak.aspectauthority.gate.GateVerdict.Verdict;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.TreeMap;

/**
 * The gate's deterministic floor (ADR-068): a function of what the record holds, nothing inferred. Every check is
 * required for a PASS; any one that fails is a FAIL, and the model is not asked. Only when the floor holds does the
 * model's advice count, and then only to hold: a BLOCKING concern, or advice that is required and could not be had,
 * is a HOLD. Nothing the model says turns a FAIL or a HOLD into a PASS.
 *
 * <p>The vision is the owner's most critical element, so its absence is not a pass by default: when no confirmed
 * vision statement applies to the experience's areas the gate fails with {@link GateVerdict#NO_VISION_CONFIRMED}.
 * Higher management confirming a vision statement that covers the area is what lets it pass.
 */
final class GateRules {

    static final String VERSION = "version";
    static final String READINESS = "readiness";
    static final String CRITIC = "critic";
    static final String PRINCIPLES = "principles";
    static final String VISION = "vision";
    static final String VISION_ADDRESSED = "vision-addressed";
    static final String ASPECT_EVIDENCE = "aspect-evidence";
    /** ADR-102 A: no design is chosen, where the gate is set to require one. */
    static final String CHOSEN_DESIGN = "chosen-design";
    /** ADR-102 A: the chosen design's judged round answers the pain as now confirmed. */
    static final String DESIGN_PAIN = "design-pain";
    /** ADR-102 A: every constitutional requirement the chosen design's judged round touches is met. */
    static final String DESIGN_REQUIREMENTS = "design-requirements";
    /** ADR-102 A: the chosen design's judged round needs no capability ISC's register does not hold. */
    static final String DESIGN_GAPS = "design-gaps";

    private GateRules() {
    }

    static List<Check> checks(GateInputs in) {
        var checks = new ArrayList<Check>();
        checks.add(new Check(VERSION, "The version judged is the confirmed version the readiness reads",
                in.versionProblem() == null, in.versionProblem() == null ? "v" + in.version() : in.versionProblem()));

        var ready = in.approvalPass() && in.feasibilityPass();
        checks.add(new Check(READINESS, "Both ECD-001 gates pass: the business approved it and EdrakQi verified it",
                ready, ready ? "build-ready" : (in.approvalPass() ? "" : "business approval blocked; ")
                        + (in.feasibilityPass() ? "" : "feasibility blocked; ")
                        + String.join("; ", in.blocked())));

        var c = in.critique();
        boolean criticOk = c != null && c.version() == in.version() && c.violations() == 0;
        checks.add(new Check(CRITIC, "The critic ran on this version and finds no violation of the Constitution", criticOk,
                c == null ? "the critic could not run on v" + in.version()
                        : c.version() != in.version() ? c.id() + " judged v" + c.version() + ", not v" + in.version()
                        : c.violations() == 0 ? c.id() + ": no violation"
                        : c.id() + ": " + c.violations() + " violation(s): " + String.join("; ", c.violationMessages())));

        var unresolved = in.namedPrinciples().stream().filter(p -> !in.confirmedPrinciples().containsKey(p)).toList();
        // C-2 (ADR-068 s4.2), as ruling A5 reads it (1 November 2026): each named principle is answered by confirmed
        // evidence bound to this version carrying principle:<code>. The critic's finding no violation is not evidence
        // that the experience positively satisfies the principle: it stays a diagnostic, named beside the gap.
        var checkedByRule = c == null || c.principlesChecked() == null ? List.<String>of() : c.principlesChecked();
        var unanswered = in.namedPrinciples().stream().filter(in.confirmedPrinciples()::containsKey)
                .filter(p -> in.principleEvidence().getOrDefault(p, List.of()).isEmpty()).toList();
        var principlesOk = !in.namedPrinciples().isEmpty() && unresolved.isEmpty() && unanswered.isEmpty();
        checks.add(new Check(PRINCIPLES, "Every principle it names is a confirmed principle of the Experience "
                + "Constitution, and answered by confirmed evidence bound to this version carrying principle:<code>",
                principlesOk, in.namedPrinciples().isEmpty() ? "it names no principle"
                        : !unresolved.isEmpty() ? "not confirmed in the experience scope: " + String.join(", ", unresolved)
                        : !unanswered.isEmpty() ? "answered by no confirmed evidence for v" + in.version() + " carrying "
                        + String.join(", ", unanswered.stream().map(p -> "principle:" + p
                                + (checkedByRule.contains(p) ? " (the critic finds no violation of it)" : "")).toList())
                        : String.join(", ", in.namedPrinciples())));

        checks.add(new Check(VISION, "A confirmed vision statement of higher management applies to its areas",
                !in.vision().isEmpty(), in.vision().isEmpty()
                        ? GateVerdict.NO_VISION_CONFIRMED + ": no confirmed vision statement applies; the gate does not "
                        + "pass on an absent vision"
                        : in.vision().size() + " apply: " + String.join(", ", in.vision().stream().map(v -> v.code()).toList())));

        // C-3 condition 3 (vision statements §5): the addressing evidence carries every facet the statement expects.
        // Evidence tagged for a statement that lacks one does not address it, and the reason names what it lacks.
        var open = in.vision().stream()
                .filter(v -> in.visionEvidence().getOrDefault(v.code(), List.of()).isEmpty()).toList();
        var untagged = open.stream().filter(v -> !in.visionShortfall().containsKey(v.code())).map(v -> v.tag()).toList();
        var fallShort = open.stream().filter(v -> in.visionShortfall().containsKey(v.code()))
                .map(v -> v.tag() + " lacks " + String.join(", ", in.visionShortfall().get(v.code()).stream()
                        .map(f -> "facet:" + f).toList())).toList();
        var addressedOk = !in.vision().isEmpty() && open.isEmpty();
        var missing = new ArrayList<String>();
        if (!untagged.isEmpty()) {
            missing.add("no confirmed evidence tagged " + String.join(", ", untagged) + " is bound to " + in.experienceRef());
        }
        if (!fallShort.isEmpty()) {
            missing.add("the confirmed evidence bound to " + in.experienceRef() + " and tagged "
                    + String.join("; ", fallShort) + ", which the statement expects");
        }
        checks.add(new Check(VISION_ADDRESSED, "Every vision statement that applies is addressed by confirmed evidence "
                + "bound to it, carrying every facet the statement expects",
                addressedOk, in.vision().isEmpty() ? "nothing applies, so nothing is addressed"
                        : open.isEmpty() ? "each is addressed" : String.join("; ", missing)));

        var proposedOnly = in.facets().stream()
                .filter(f -> !f.evidenceStates().isEmpty() && f.evidenceStates().stream().allMatch("PROPOSED"::equals))
                .map(GateInputs.Facet::title).toList();
        checks.add(new Check(ASPECT_EVIDENCE, "No aspect of its nature rests on proposed evidence alone", proposedOnly.isEmpty(),
                proposedOnly.isEmpty() ? "every aspect with evidence has something confirmed"
                        : "only proposed: " + String.join(", ", proposedOnly)));
        checks.addAll(designChecks(in));
        return checks;
    }

    /**
     * ADR-102 A: the realization, not only the experience in principle. The chosen design's newest comparison round is
     * read as rules: it answers the pain's confirmed version, every constitutional requirement it touches is met, and it
     * creates no capability gap. Each is a fact of the record, cleared by changing the record, so a failure is a FAIL
     * like every other check. With no design chosen nothing is added — the verdict is one in principle (NO_DESIGN) —
     * unless the gate is set to require a design.
     */
    static List<Check> designChecks(GateInputs in) {
        var out = new ArrayList<Check>();
        var d = in.design();
        if (d == null) {
            if (in.designRequired()) {
                out.add(new Check(CHOSEN_DESIGN, "A person chose the design the experience is built as", false,
                        GateVerdict.NO_DESIGN + ": no design alternative of " + in.experienceRef() + " is CHOSEN"));
            }
            return out;
        }
        var at = d.ref() + (d.round() == null ? "" : "@" + d.round());
        var chosenOn = d.decidedRound() == null || d.decidedRound().equals(d.round()) ? ""
                : " (chosen on round " + d.decidedRound() + ")";
        // Only a newer confirmed wording than the one the round answers fails: an experience with no confirmed pain
        // (the round answers none), or a pain with no confirmed version now, is no worse for a design being chosen
        // than it is in principle, where no rule reads the pain.
        boolean superseded = d.round() != null && d.painRef() != null && d.painVersion() != null
                && d.painConfirmedVersion() != null && !d.painVersion().equals(d.painConfirmedVersion());
        out.add(new Check(DESIGN_PAIN, "The chosen design is not compared against a superseded wording of the pain",
                d.round() != null && !superseded,
                d.round() == null ? d.ref() + " was never compared"
                        : d.painRef() == null || d.painVersion() == null ? at + chosenOn
                        + " answers no confirmed pain: the experience has none confirmed for it"
                        : d.painConfirmedVersion() == null ? at + chosenOn + " answers " + d.painRef() + "@"
                        + d.painVersion() + ", which has no confirmed version now"
                        : !superseded ? at + chosenOn + " answers " + d.painRef() + "@" + d.painVersion()
                        : at + chosenOn + " answers " + d.painRef() + "@" + d.painVersion() + "; "
                        + d.painRef() + "@" + d.painConfirmedVersion() + " is confirmed now"));

        var unmet = d.requirements().stream().filter(r -> !r.met()).map(r -> r.tag()).toList();
        out.add(new Check(DESIGN_REQUIREMENTS, "Every constitutional requirement the chosen design's comparison touches "
                + "is met by confirmed evidence", d.round() != null && unmet.isEmpty(),
                d.round() == null ? d.ref() + " was never compared"
                        : unmet.isEmpty() ? at + " meets " + d.requirements().size() + " requirement(s)"
                        : at + " does not meet " + String.join(", ", unmet)));

        // A gap whose GAP- a person accepted (how it is filled is decided, and ISC owns it) is a promise, as the
        // readiness reads one; only a gap nobody has decided fails.
        // Audit C-1 (ADR-103 K): a register row only proposed, announced or retired is a gap in the round, and says how
        // the register stands on it; a builder's announcement is a promise nobody in ISC owns, so it is undecided here.
        var gaps = d.gaps().stream().filter(g -> !d.gapsDecided().contains(g.capability()))
                .map(g -> g.capability() + (g.status() == null ? "" : " [" + g.status() + "]")
                        + (g.standing() == null ? ", no GAP- filed" : " (" + g.standing() + ", undecided)"))
                .toList();
        // D4: a design resting on an accepted gap may pass as a design, and the check names each promise.
        var promises = d.gaps().stream().filter(g -> d.gapsDecided().contains(g.capability()))
                .map(g -> (g.standing() == null ? "" : g.standing() + " ") + "for " + g.capability()).toList();
        // Audit C-4 (ADR-103 K): a design that names no capability by its nature (a Helix alternative, an explanation
        // of the pain) was never assessed; "it creates no gap" would be true only because nothing was asked.
        var assessed = com.isc.edrak.alternative.DesignAlternatives.capabilitiesAssessed(d.basis());
        out.add(new Check(DESIGN_GAPS, "Every capability the chosen design needs is registered, or its gap is decided",
                d.round() != null && assessed && gaps.isEmpty(), d.round() == null ? d.ref() + " was never compared"
                : !assessed ? at + ": capabilities not yet assessed (a " + d.basis() + " names none; draw the design "
                + "on the capabilities it needs)"
                : gaps.isEmpty() ? at + (d.gaps().isEmpty() ? " creates no capability gap"
                : " needs " + promises.size() + " capability gap(s), each accepted by a person: rests on the "
                + "promise(s) " + String.join(", ", promises) + ", not on capabilities that stand")
                : at + " would need " + String.join("; ", gaps)));
        return out;
    }

    static List<GateVerdict.VisionAddressed> visionAddressed(GateInputs in) {
        return in.vision().stream().map(v -> {
            var evidence = in.visionEvidence().getOrDefault(v.code(), List.of());
            return new GateVerdict.VisionAddressed(v.code(), v.version(), v.statement(), !evidence.isEmpty(), evidence,
                    v.classification().name());
        }).toList();
    }

    /** The failed checks as reasons; an absent vision under its own code. */
    static List<String> failures(List<Check> checks) {
        var out = new ArrayList<String>();
        for (var c : checks) {
            if (!c.ok()) {
                out.add(VISION.equals(c.key()) ? GateVerdict.NO_VISION_CONFIRMED
                        : CHOSEN_DESIGN.equals(c.key()) ? GateVerdict.NO_DESIGN : c.key());
            }
        }
        return out;
    }

    /** The verdict once the floor and the advice are known. Advice is consulted only when the floor holds. */
    static Decision decide(List<Check> checks, ConstitutionalAdvisor.Advice advice, boolean requireAdvice) {
        var failed = failures(checks);
        if (!failed.isEmpty()) {
            return new Decision(Verdict.FAIL, failed);
        }
        if (advice == null || !advice.available()) {
            return requireAdvice ? new Decision(Verdict.HOLD, List.of(GateVerdict.ADVICE_UNAVAILABLE))
                    : new Decision(Verdict.PASS, List.of());
        }
        var blocking = advice.concerns().stream().anyMatch(c -> c.severity() == GateVerdict.Severity.BLOCKING);
        return blocking ? new Decision(Verdict.HOLD, List.of(GateVerdict.BLOCKING_CONCERN)) : new Decision(Verdict.PASS, List.of());
    }

    record Decision(Verdict verdict, List<String> reasons) {
    }

    /** SHA-256 over the inputs, in a fixed order. Timestamps are not inputs. */
    static String hash(GateInputs in) {
        var basis = new TreeMap<String, Object>();
        basis.put("experience", in.experienceRef() + "@" + in.version());
        basis.put("versionProblem", String.valueOf(in.versionProblem()));
        // The hand-off a completing PASS causes is read by GateBindings.inputsMoved (GateInputs.beforeHandOver), not
        // here: stored hashes keep their meaning (review-1 H1, WP-T).
        basis.put("readiness", in.readinessState() + "|" + in.approvalPass() + "|" + in.feasibilityPass() + "|" + in.blocked());
        var c = in.critique();
        basis.put("critique", c == null ? "none" : c.version() + "|" + c.violations() + "|" + c.violationMessages());
        basis.put("principles", in.namedPrinciples() + "|" + new TreeMap<>(in.confirmedPrinciples()));
        // A statement that expects no facet, and inputs with no shortfall, hash as they did before V108.
        basis.put("vision", in.vision().stream().map(v -> v.code() + ":" + v.version() + ":" + v.statement() + ":"
                + v.normativeTest() + ":" + v.areas() + (v.expectsFacets().isEmpty() ? "" : ":" + v.expectsFacets()))
                .sorted().toList());
        basis.put("visionEvidence", new TreeMap<>(in.visionEvidence()).toString());
        if (!in.visionShortfall().isEmpty()) {
            basis.put("visionShortfall", new TreeMap<>(in.visionShortfall()).toString());
        }
        basis.put("principleEvidence", new TreeMap<>(in.principleEvidence()).toString());
        basis.put("principlesChecked", c == null ? "none" : String.valueOf(c.principlesChecked()));
        basis.put("facets", in.facets().stream().map(f -> f.code() + ":" + f.status() + ":" + f.evidenceStates()).toList());
        basis.put("package", String.valueOf(in.pkg()));
        // ADR-102 A: the binding is an input. The blueprint is left out: it cites the verdict, and a verdict that
        // hashed it would be stale the moment the blueprint it caused was issued.
        var b = in.binding();
        if (b != null) {
            basis.put("binding", b.experienceVersion() + "|" + b.designAt() + "|" + b.decidedRound() + "|" + b.painAt()
                    + "|" + b.constitution() + "|" + b.evidence());
        }
        if (in.design() != null) {
            basis.put("design", String.valueOf(in.design()));
        }
        if (in.designRequired()) {
            basis.put("designRequired", "true");
        }
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(basis.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
