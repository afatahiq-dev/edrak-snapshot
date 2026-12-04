package com.isc.edrak.assembly;

import com.isc.edrak.capabilitycontext.CapabilityCompatibility;
import com.isc.edrak.capabilitycontext.CapabilityCompatibilityService;
import com.isc.edrak.capabilitycontext.CapabilityKind;
import com.isc.edrak.capabilitycontext.CapabilityState;
import com.isc.edrak.capabilitycontext.CapabilityReferenceRepository;
import com.isc.edrak.constitution.ConstitutionService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Section 14.1, rule by rule.
 *
 * <p>The specification lists five things a confirmed EAL document must satisfy,
 * and each is implemented as its own check producing its own finding, so a
 * report says what is wrong rather than that something is:
 *
 * <ol>
 *   <li>Every capability id resolves in the registry, or is explicitly marked
 *       as a Capability Gap.</li>
 *   <li>Every required outcome is produced by a predecessor, a precondition or
 *       external context.</li>
 *   <li>Cycles are rejected.</li>
 *   <li>Applicable Constitution constraints resolve.</li>
 *   <li>A confirmed version is immutable — enforced by the lifecycle rather
 *       than here, since it is a rule about what may happen to a version, not
 *       about what the document says.</li>
 * </ol>
 *
 * <p>Findings are graded. An unresolvable capability that is not declared a gap
 * is an error, because the assembly claims to use something that does not
 * exist. A declared gap is a warning: the composition is honest about needing
 * something not yet built, which is exactly the signal the Factory wants, and
 * refusing it would push authors to invent plausible ids instead.
 */
@Service
public class EalValidator {

    private final CapabilityReferenceRepository capabilityRepository;
    private final CapabilityCompatibilityService compatibilityService;
    private final ConstitutionService constitutionService;
    private final com.isc.edrak.experience.ExperienceRepository experienceRepository;

    public EalValidator(CapabilityReferenceRepository capabilityRepository,
                        CapabilityCompatibilityService compatibilityService,
                        ConstitutionService constitutionService,
                        com.isc.edrak.experience.ExperienceRepository experienceRepository) {
        this.capabilityRepository = capabilityRepository;
        this.compatibilityService = compatibilityService;
        this.constitutionService = constitutionService;
        this.experienceRepository = experienceRepository;
    }

    @Transactional(readOnly = true)
    public EalValidationReport validate(EalDocument document) {
        var findings = new ArrayList<EalFinding>();

        checkExperience(document, findings);
        var resolvedCapabilities = checkCapabilities(document, findings);
        checkDuplicateSteps(document, findings);
        var edges = checkOutcomes(document, findings);
        checkCycles(document, edges, findings);
        checkSuccessCondition(document, findings);
        checkConstitution(document, findings);
        checkCompatibility(resolvedCapabilities, findings);

        return new EalValidationReport(List.copyOf(findings), edges, resolvedCapabilities);
    }

    /** The document names an experience; it must be one that exists. */
    private void checkExperience(EalDocument document, List<EalFinding> findings) {
        var exists = experienceRepository.findByCode(document.experience()).isPresent()
                || experienceRepository.findByPublicId(document.experience()).isPresent();
        if (!exists) {
            findings.add(EalFinding.error("EXPERIENCE_UNRESOLVED", null,
                    "No experience '%s'. An assembly composes capabilities for a stated "
                            .formatted(document.experience())
                            + "outcome; without the experience there is no outcome."));
        }
    }

    /**
     * Section 14.1: "Every capability ID must resolve in the Capability
     * Registry or be explicitly marked as a Capability Gap."
     *
     * @return step id to the resolved capability id, for the rows the caller
     *         will write; a gap and an unresolved capability both map to null
     */
    private Map<String, java.util.UUID> checkCapabilities(EalDocument document,
                                                          List<EalFinding> findings) {
        var resolved = new LinkedHashMap<String, java.util.UUID>();
        for (var step : document.steps()) {
            var reference = capabilityRepository.findByRegistryId(step.capability())
                    .or(() -> capabilityRepository.findByPublicId(step.capability()));

            if (reference.isPresent()) {
                // ADR-086: the register says who stands behind it. A retired capability serves nothing; one a
                // person has not confirmed is honest to name, and the readiness review holds the build on it.
                var standing = reference.get();
                if (standing.getState() == CapabilityState.RETIRED && step.gap()) {
                    findings.add(EalFinding.warning("CAPABILITY_GAP", step.id(),
                            "Step '%s' declares a capability gap: '%s' was retired and nothing serves it now."
                                    .formatted(step.id(), step.capability())));
                    continue;
                }
                if (standing.getState() == CapabilityState.RETIRED) {
                    findings.add(EalFinding.error("CAPABILITY_RETIRED", step.id(),
                            "Step '%s' uses '%s', which %s retired: nothing may rest on it. "
                                    .formatted(step.id(), step.capability(), standing.getRetiredBy())
                                    + "Name the capability that replaced it, or declare the step a capability gap."));
                    continue;
                }
                if (!step.gap() && standing.getState() != CapabilityState.CONFIRMED) {
                    findings.add(standing.getKind() == CapabilityKind.ISC
                            ? EalFinding.warning("CAPABILITY_NOT_CONFIRMED", step.id(),
                                    ("Step '%s' uses '%s', an ISC capability still proposed. It cannot be built on "
                                            + "until a person of %s, or the Knowledge Office, confirms it.")
                                            .formatted(step.id(), step.capability(), standing.getOwnerFunction()))
                            : EalFinding.warning("BUILDER_BLOCK_NOT_CONFIRMED", step.id(),
                                    ("Step '%s' uses '%s', a builder block a builder announced. It cannot be built "
                                            + "on until a person of ISC confirms it, or the step names an ISC "
                                            + "capability instead.").formatted(step.id(), step.capability())));
                }
                if (step.gap()) {
                    // Declaring a gap for something that exists is not harmless:
                    // it tells the Factory to build a capability it already has.
                    findings.add(EalFinding.warning("CAPABILITY_GAP_RESOLVES", step.id(),
                            "Step '%s' is declared a capability gap, but '%s' is in the "
                                    .formatted(step.id(), step.capability())
                                    + "registry. Remove the gap marker or correct the id."));
                } else {
                    resolved.put(step.id(), reference.get().getId());
                }
                continue;
            }

            if (step.gap()) {
                // Honest, and the reason section 14.1 allows it: an experience
                // that needs something nobody has built is what the Factory
                // most wants to know.
                findings.add(EalFinding.warning("CAPABILITY_GAP", step.id(),
                        "Step '%s' declares a capability gap: '%s' does not exist yet."
                                .formatted(step.id(), step.capability())));
            } else {
                findings.add(EalFinding.error("CAPABILITY_UNRESOLVED", step.id(),
                        "Step '%s' uses '%s', which is not in the capability registry. "
                                .formatted(step.id(), step.capability())
                                + "Register it, correct the id, or mark the step as a "
                                + "capability gap."));
            }
        }
        return resolved;
    }

    private void checkDuplicateSteps(EalDocument document, List<EalFinding> findings) {
        var seen = new HashSet<String>();
        for (var step : document.steps()) {
            if (!seen.add(step.id())) {
                findings.add(EalFinding.error("DUPLICATE_STEP", step.id(),
                        "Step id '%s' appears more than once; a requires clause naming it "
                                .formatted(step.id())
                                + "would be ambiguous."));
            }
        }
    }

    /**
     * Section 14.1: "Every requires outcome must be produced by a predecessor,
     * precondition, or external context."
     *
     * <p>The edges fall out of this check rather than being authored, which is
     * why they are computed here: an edge exists exactly where one step needs
     * an outcome another step makes true.
     *
     * <p>Note what is deliberately not required — that the producer appear
     * earlier in the document. Document order is how an author chose to write
     * it down, not the execution order; the dependencies define that, and
     * insisting on both would reject a correct assembly for a stylistic reason.
     */
    private List<AssemblyEdgeDraft> checkOutcomes(EalDocument document,
                                                  List<EalFinding> findings) {
        var producers = new HashMap<String, List<String>>();
        for (var step : document.steps()) {
            for (var outcome : step.produces()) {
                producers.computeIfAbsent(outcome, key -> new ArrayList<>()).add(step.id());
            }
        }
        var available = new HashSet<>(document.preconditions());

        var edges = new ArrayList<AssemblyEdgeDraft>();
        for (var step : document.steps()) {
            for (var outcome : step.requires()) {
                var producedBy = producers.get(outcome);
                if (producedBy == null) {
                    if (available.contains(outcome)) {
                        // From context: nothing in the assembly produces it,
                        // and nothing needs to.
                        continue;
                    }
                    findings.add(EalFinding.error("OUTCOME_UNPRODUCED", step.id(),
                            "Step '%s' requires '%s', which no step produces and no "
                                    .formatted(step.id(), outcome)
                                    + "precondition provides."));
                    continue;
                }
                for (var producer : producedBy) {
                    if (producer.equals(step.id())) {
                        findings.add(EalFinding.error("SELF_DEPENDENCY", step.id(),
                                "Step '%s' requires an outcome it produces itself."
                                        .formatted(step.id())));
                        continue;
                    }
                    edges.add(new AssemblyEdgeDraft(producer, step.id(), outcome));
                }
            }
        }
        return edges;
    }

    /**
     * Section 14.1: "Cycles are rejected unless explicitly supported by a
     * defined iteration construct."
     *
     * <p>EAL defines no iteration construct, so every cycle is rejected. Kahn's
     * algorithm: whatever cannot be ordered is in one.
     */
    private void checkCycles(EalDocument document, List<AssemblyEdgeDraft> edges,
                             List<EalFinding> findings) {
        var incoming = new HashMap<String, Integer>();
        var outgoing = new HashMap<String, List<String>>();
        for (var step : document.steps()) {
            incoming.putIfAbsent(step.id(), 0);
            outgoing.putIfAbsent(step.id(), new ArrayList<>());
        }
        for (var edge : edges) {
            outgoing.computeIfAbsent(edge.from(), key -> new ArrayList<>()).add(edge.to());
            incoming.merge(edge.to(), 1, Integer::sum);
        }

        var ready = new ArrayDeque<String>();
        incoming.forEach((step, count) -> {
            if (count == 0) {
                ready.add(step);
            }
        });

        var ordered = 0;
        while (!ready.isEmpty()) {
            var step = ready.poll();
            ordered++;
            for (var next : outgoing.getOrDefault(step, List.of())) {
                if (incoming.merge(next, -1, Integer::sum) == 0) {
                    ready.add(next);
                }
            }
        }

        if (ordered < incoming.size()) {
            var inCycle = new LinkedHashSet<String>();
            incoming.forEach((step, count) -> {
                if (count > 0) {
                    inCycle.add(step);
                }
            });
            findings.add(EalFinding.error("CYCLE", null,
                    "These steps depend on each other in a cycle and cannot be ordered: %s. "
                            .formatted(String.join(", ", inCycle))
                            + "EAL defines no iteration construct, so a cycle is a mistake "
                            + "rather than a loop."));
        }
    }

    /**
     * The success condition has to be reachable.
     *
     * <p>An assembly whose success depends on an outcome nothing produces
     * validates step by step and can never succeed — the most expensive kind of
     * error to discover at runtime, and the cheapest to catch here.
     */
    private void checkSuccessCondition(EalDocument document, List<EalFinding> findings) {
        if (document.successRequires().isEmpty()) {
            findings.add(EalFinding.warning("SUCCESS_UNDEFINED", null,
                    "The assembly declares no success condition, so nothing states when the "
                            + "experience has been achieved."));
            return;
        }
        var produced = new HashSet<>(document.preconditions());
        document.steps().forEach(step -> produced.addAll(step.produces()));
        for (var outcome : document.successRequires()) {
            if (!produced.contains(outcome)) {
                findings.add(EalFinding.error("SUCCESS_UNREACHABLE", null,
                        "Success requires '%s', which no step produces. The assembly cannot "
                                .formatted(outcome) + "succeed as written."));
            }
        }
    }

    /**
     * Section 14.1: "Applicable policies/Constitution constraints must be
     * resolvable."
     *
     * <p>A principle code that names no confirmed principle is an error, not a
     * warning. An assembly claiming to honour "identity-frist" would pass every
     * check the M9 critic makes for a principle that does not exist, and read
     * as compliant precisely because nothing was checked.
     */
    /**
     * What the enterprise has already learned about composing these two
     * (CC-8).
     *
     * <p>Not a rule from section 14.1, and added deliberately alongside them.
     * Section 13's "Assemble Before Build" asks an author to prefer proven
     * compositions; until CC-8 there was nowhere to record which compositions
     * had been tried and had failed, so the knowledge lived with whoever was on
     * the incident. This is the check that spends it.
     *
     * <p>An incompatibility is an error: the assembly claims something the
     * enterprise has confirmed does not work, which is the same kind of untruth
     * as naming a capability that does not exist. A conditional declaration is a
     * warning carrying its conditions — the composition may well be right, and
     * refusing it would make authors stop recording conditions and start
     * recording nothing.
     *
     * <p>Only pairs where both ends resolved are considered. A step that is a
     * declared gap has no capability to be incompatible with, and inventing a
     * verdict about one would be a finding about a guess.
     */
    private void checkCompatibility(Map<String, java.util.UUID> resolvedCapabilities,
                                    List<EalFinding> findings) {
        if (resolvedCapabilities.size() < 2) {
            return;
        }
        // Step ids per capability, so a finding can name the steps the author
        // wrote rather than registry ids they would have to look up. A
        // capability used twice contributes both steps.
        var stepsByCapability = new LinkedHashMap<java.util.UUID, List<String>>();
        resolvedCapabilities.forEach((step, capabilityId) -> stepsByCapability
                .computeIfAbsent(capabilityId, key -> new ArrayList<>())
                .add(step));

        for (var declaration : compatibilityService.confirmedWithin(stepsByCapability.keySet())) {
            var leftSteps = stepsByCapability.get(declaration.getLeft().getId());
            var rightSteps = stepsByCapability.get(declaration.getRight().getId());
            if (leftSteps == null || rightSteps == null) {
                continue;
            }
            switch (declaration.getKind()) {
                case INCOMPATIBLE -> findings.add(EalFinding.error(
                        "CAPABILITY_INCOMPATIBLE", leftSteps.getFirst(),
                        ("Steps %s and %s compose '%s' with '%s', which %s records as "
                                + "incompatible: %s")
                                .formatted(leftSteps, rightSteps,
                                        declaration.getLeft().getRegistryId(),
                                        declaration.getRight().getRegistryId(),
                                        declaration.getPublicId(), declaration.getReason())));
                case CONDITIONAL -> findings.add(EalFinding.warning(
                        "CAPABILITY_CONDITIONAL", leftSteps.getFirst(),
                        ("Steps %s and %s compose '%s' with '%s', which %s records as working "
                                + "only while: %s. Reason: %s")
                                .formatted(leftSteps, rightSteps,
                                        declaration.getLeft().getRegistryId(),
                                        declaration.getRight().getRegistryId(),
                                        declaration.getPublicId(),
                                        String.join("; ", declaration.getConditions()),
                                        declaration.getReason())));
                // A confirmed COMPATIBLE declaration is the good case and says
                // nothing a reader needs to act on. Reporting it would bury the
                // findings that matter under reassurance.
                case COMPATIBLE -> { }
                default -> throw new IllegalStateException(
                        "Unhandled compatibility kind " + declaration.getKind());
            }
        }
    }

    private void checkConstitution(EalDocument document, List<EalFinding> findings) {
        if (document.constitution().isEmpty()) {
            return;
        }
        var confirmed = constitutionService.confirmedPrinciples(document.constitution()).stream()
                .map(version -> version.getPrinciple().getCode())
                .collect(java.util.stream.Collectors.toSet());
        for (var code : document.constitution()) {
            if (!confirmed.contains(code)) {
                findings.add(EalFinding.error("PRINCIPLE_UNRESOLVED", null,
                        "The assembly cites Constitution principle '%s', which is not a "
                                .formatted(code)
                                + "confirmed principle. Citing one that does not exist would "
                                + "read as compliance with nothing."));
            }
        }
    }

    /** An edge the validator computed, before it becomes a row. */
    public record AssemblyEdgeDraft(String from, String to, String outcome) {
    }

    /** The findings, plus what the checks worked out along the way. */
    public record EalValidationReport(List<EalFinding> findings,
                                      List<AssemblyEdgeDraft> edges,
                                      Map<String, java.util.UUID> resolvedCapabilities) {

        /** Whether this document may be confirmed (section 14.1). */
        public boolean isValid() {
            return findings.stream().noneMatch(EalFinding::isError);
        }

        public List<EalFinding> errors() {
            return findings.stream().filter(EalFinding::isError).toList();
        }

        public List<EalFinding> warnings() {
            return findings.stream().filter(finding -> !finding.isError()).toList();
        }

        /** Steps declaring a capability nobody has built yet (section 14.1). */
        public List<String> capabilityGaps() {
            return findings.stream()
                    .filter(finding -> "CAPABILITY_GAP".equals(finding.code()))
                    .map(EalFinding::step)
                    .toList();
        }

        public Set<String> resolvedStepIds() {
            return resolvedCapabilities.keySet();
        }
    }
}
