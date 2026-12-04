package com.isc.edrak.capabilitygap;

import com.isc.edrak.capabilitycontext.CapabilityStandings;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * EdrakQi's guarantee that a journey can be delivered on what ISC provides
 * (ADR-086), read by the readiness review's feasibility gate and so by the
 * constitutional gate.
 *
 * <p>Each step passes when it rests on
 * <ul>
 *   <li>an ISC capability a person confirmed;</li>
 *   <li>a builder block a person confirmed (an announcement alone is no
 *       guarantee); or</li>
 *   <li>a declared gap a person accepted with a route and an owner, or
 *       resolved with a confirmed capability.</li>
 * </ul>
 * An ISC capability still proposed, a builder block only announced, a retired
 * capability, an OPEN or DECLINED gap, or a declared gap never filed fails it,
 * and the detail names the step.
 */
@Component
public class CapabilityGuarantee {

    /**
     * One step of the journey as the review reads it.
     *
     * @param label the step's action as a reader is shown it, already quoted where it is someone's words
     */
    public record StepInput(String stepKey, String label, String capabilityRef, boolean declaredGap) {
    }

    /**
     * @param ok     every step is guaranteed
     * @param detail what the check says: the counts when it passes, each failing step when it does not
     * @param gaps   one line per declared gap or unregistered step, with its GAP- id, state, route and owner
     * @param onCapabilities the steps that rest on something that stands: a confirmed ISC capability, a confirmed
     *               builder block, or a gap resolved on a live capability
     * @param promised the ACCEPTED, unresolved gaps the check counted as covered, one per step (audit item 8)
     */
    public record Verdict(boolean ok, String detail, List<String> gaps, List<String> failures,
                          int onCapabilities, List<PromisedGap> promised) {

        public Verdict(boolean ok, String detail, List<String> gaps, List<String> failures) {
            this(ok, detail, gaps, failures, 0, List.of());
        }

        public Verdict {
            promised = promised == null ? List.of() : List.copyOf(promised);
        }

        /**
         * What the steps the check counted as covered rest on (audit item 8): CAPABILITIES when none rests on a
         * promise, PROMISES when every one does, MIXED otherwise; null when no step was counted.
         */
        public String readyOn() {
            return CapabilityGuarantee.readyOn(onCapabilities, promised.size());
        }
    }

    public static final String ON_CAPABILITIES = "CAPABILITIES";
    public static final String ON_PROMISES = "PROMISES";
    public static final String ON_MIXED = "MIXED";

    /** CAPABILITIES, PROMISES or MIXED from the steps on something that stands and those on a promise; null for none. */
    public static String readyOn(int onCapabilities, int onPromises) {
        if (onCapabilities + onPromises == 0) {
            return null;
        }
        return onPromises == 0 ? ON_CAPABILITIES : onCapabilities == 0 ? ON_PROMISES : ON_MIXED;
    }

    /**
     * A step the guarantee counted as covered on a promise (audit item 8, workstream G): a gap a person accepted
     * with a route and an owner that nothing has resolved yet. ISC_BUILDS and ISC_ACQUIRES are ISC's promises
     * ({@link #isc()}); BUILDER_BUILDS is the builder's own work, promised in the same way.
     *
     * @param capability the gap's capability reference, as {@link #display} shows it (quoted when it is not an id)
     * @param owner      the owning function code
     */
    public record PromisedGap(String gap, String route, String state,
                              @com.fasterxml.jackson.annotation.JsonInclude(
                                      com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String capability,
                              @com.fasterxml.jackson.annotation.JsonInclude(
                                      com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String owner,
                              @com.fasterxml.jackson.annotation.JsonIgnore String stepKey) {

        /** ISC builds or acquires it: the acceptance's "promised capability", and the blueprint's PROMISED_CAPABILITY. */
        @com.fasterxml.jackson.annotation.JsonIgnore
        public boolean isc() {
            return CapabilityGap.Route.ISC_BUILDS.name().equals(route) || CapabilityGap.Route.ISC_ACQUIRES.name().equals(route);
        }

        static PromisedGap of(CapabilityGap gap) {
            return new PromisedGap(gap.getPublicId(), gap.getRoute() == null ? null : gap.getRoute().name(),
                    gap.getState().name(), gap.getCapabilityRef() == null ? null : display(gap.getCapabilityRef()),
                    gap.getOwnerFunction() == null || gap.getOwnerFunction().isBlank() ? null : gap.getOwnerFunction(),
                    gap.getStepKey());
        }
    }

    private final CapabilityStandings standings;
    private final CapabilityGapService gaps;

    public CapabilityGuarantee(CapabilityStandings standings, CapabilityGapService gaps) {
        this.standings = standings;
        this.gaps = gaps;
    }

    @Transactional(readOnly = true)
    public Verdict check(UUID experienceId, List<StepInput> steps) {
        var filed = gaps.byStep(experienceId);
        var failures = new ArrayList<String>();
        var lines = new ArrayList<String>();
        int isc = 0;
        int blocks = 0;
        int owned = 0;
        int resolved = 0;
        var promised = new ArrayList<PromisedGap>();
        for (var step : steps) {
            var label = step.label();
            var raw = step.capabilityRef();
            if (raw == null || raw.isBlank()) {
                failures.add(label + " names no capability");
                continue;
            }
            var standing = standings.of(raw);
            var cap = display(raw);
            switch (standing.status()) {
                case ISC_CONFIRMED -> isc++;
                case BUILDER_CONFIRMED -> blocks++;
                case ISC_PROPOSED, BUILDER_ANNOUNCED ->
                        failures.add(label + ": " + cap + " is " + standing.words());
                case RETIRED, GAP, UNKNOWN -> {
                    var gap = filed.get(step.stepKey());
                    if (standing.status() == CapabilityStandings.Status.RETIRED && !step.declaredGap()) {
                        failures.add(label + ": " + cap + " is " + standing.words());
                    } else if (!step.declaredGap()) {
                        lines.add(cap + " — " + step.label());
                        failures.add(label + ": " + cap + " is not in ISC's register and not declared a gap");
                    } else if (gap == null || gap.getState() == CapabilityGap.State.WITHDRAWN) {
                        lines.add(cap + " — " + step.label() + " (no gap filed)");
                        failures.add(label + ": the declared gap " + cap + " was never filed for ISC to own; "
                                + "propose the journey again to file it");
                    } else {
                        lines.add(line(gap, step.label()));
                        switch (gap.getState()) {
                            case OPEN -> failures.add(label + ": " + gap.getPublicId() + " is open, nobody in ISC "
                                    + "owns it yet; a person accepts it with a route and an owner");
                            case DECLINED -> failures.add(label + ": " + gap.getPublicId() + " was declined by "
                                    + gap.getDecidedBy() + "; the experience has to change");
                            case RESOLVED -> {
                                if (gaps.resolvedOnRetired(gap)) {
                                    failures.add(label + ": " + gap.getPublicId() + " was resolved by a capability "
                                            + "since retired");
                                } else {
                                    owned++;
                                    resolved++;
                                }
                            }
                            default -> {
                                owned++;
                                // ACCEPTED: owned, not yet built or acquired — counted as covered on a promise.
                                if (promised.stream().noneMatch(p -> p.gap().equals(gap.getPublicId()))) {
                                    promised.add(PromisedGap.of(gap));
                                }
                            }
                        }
                    }
                }
            }
        }
        var ok = failures.isEmpty();
        var detail = ok ? summary(isc, blocks, owned) : String.join("; ", failures);
        return new Verdict(ok, detail, List.copyOf(lines), List.copyOf(failures), isc + blocks + resolved, promised);
    }

    /**
     * The references among an experience's {@code capabilityRefs} that nothing guarantees: not a confirmed ISC
     * capability or builder block, and not the reference of a gap a person of ISC owns. A declared gap of the
     * journey nobody owns is unaccounted too.
     *
     * @param journeyGapRefs the references the journey's declared gap steps carry
     */
    @Transactional(readOnly = true)
    public List<String> unaccounted(UUID experienceId, List<String> refs, List<String> journeyGapRefs) {
        var owned = ownedGapRefs(experienceId);
        var out = new ArrayList<String>();
        for (var ref : refs) {
            if (!standings.of(ref).status().guaranteed() && !owned.contains(ref)) {
                out.add(ref);
            }
        }
        for (var ref : journeyGapRefs) {
            if (ref != null && !owned.contains(ref) && !standings.of(ref).status().guaranteed() && !out.contains(ref)) {
                out.add(ref);
            }
        }
        return out;
    }

    /** A registry id as it is; anything else quoted, since it is someone's words. */
    static String display(String ref) {
        return ref != null && ref.matches("[A-Za-z0-9][A-Za-z0-9_.:/-]{0,127}") ? ref
                : com.isc.edrak.common.QuotedData.json(ref, 160);
    }

    /**
     * The capability references of this experience's owned gaps (ACCEPTED, or RESOLVED on a live capability): what
     * the capabilities facet counts as covered among the references the register does not hold.
     */
    @Transactional(readOnly = true)
    public Set<String> ownedGapRefs(UUID experienceId) {
        var out = new LinkedHashSet<String>();
        for (var gap : gaps.byStep(experienceId).values()) {
            if (gap.getState() == CapabilityGap.State.ACCEPTED
                    || (gap.getState() == CapabilityGap.State.RESOLVED && !gaps.resolvedOnRetired(gap))) {
                out.add(gap.getCapabilityRef());
            }
        }
        return out;
    }

    /** The experience's live gaps as the builder's package carries them: id, step, what is missing, who closes it. */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> forPackage(UUID experienceId) {
        return forPackage(experienceId, null);
    }

    /**
     * The same, only for the steps of the journey the package carries: a gap of a step the journey no longer has is
     * not the builder's to hear about, whatever became of it.
     *
     * @param currentSteps the step keys of the journey handed over; null for every step
     */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> forPackage(UUID experienceId, java.util.Collection<String> currentSteps) {
        var out = new ArrayList<Map<String, Object>>();
        for (var gap : gaps.byStep(experienceId).values()) {
            if (gap.getState() == CapabilityGap.State.WITHDRAWN
                    || (currentSteps != null && !currentSteps.contains(gap.getStepKey()))) {
                continue;
            }
            var m = new LinkedHashMap<String, Object>();
            m.put("gap", gap.getPublicId());
            m.put("step", gap.getStepKey());
            m.put("capability", gap.getCapabilityRef());
            m.put("missing", gap.getMissing());
            m.put("state", gap.getState().name());
            m.put("route", gap.getRoute() == null ? "" : gap.getRoute().name());
            m.put("ownerFunction", gap.getOwnerFunction() == null ? "" : gap.getOwnerFunction());
            m.put("dueOn", gap.getDueOn() == null ? "" : gap.getDueOn().toString());
            m.put("resolvedBy", gaps.resolvedBy(gap).orElse(""));
            out.add(m);
        }
        return out;
    }

    /** One gap in a line a person reads: its id, the step, and who closes it. */
    public static String line(CapabilityGap gap, String label) {
        var who = switch (gap.getState()) {
            case OPEN -> "OPEN: no owner yet";
            case ACCEPTED -> "ACCEPTED: " + routeWords(gap.getRoute()) + ", owner " + gap.getOwnerFunction()
                    + (gap.getDueOn() == null ? "" : ", due " + gap.getDueOn());
            case RESOLVED -> "RESOLVED: " + routeWords(gap.getRoute()) + ", owner " + gap.getOwnerFunction();
            case DECLINED -> "DECLINED by " + gap.getDecidedBy();
            case WITHDRAWN -> "WITHDRAWN";
        };
        return gap.getPublicId() + " " + gap.getCapabilityRef() + " — " + label + " (" + who + ")";
    }

    /** The route in words: who closes the gap. */
    public static String routeWords(CapabilityGap.Route route) {
        if (route == null) {
            return "no route yet";
        }
        return switch (route) {
            case ISC_BUILDS -> "ISC builds it";
            case ISC_ACQUIRES -> "ISC acquires it";
            case BUILDER_BUILDS -> "the builder builds it";
        };
    }

    private static String summary(int isc, int blocks, int owned) {
        if (isc + blocks + owned == 0) {
            return "no step to verify";
        }
        var parts = new ArrayList<String>();
        if (isc > 0) parts.add(isc + " step(s) on confirmed ISC capabilities");
        if (blocks > 0) parts.add(blocks + " on confirmed builder blocks");
        if (owned > 0) parts.add(owned + " gap(s) owned in ISC");
        return String.join(", ", parts);
    }
}
