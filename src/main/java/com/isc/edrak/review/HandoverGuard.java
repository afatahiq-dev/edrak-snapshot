package com.isc.edrak.review;

import com.isc.edrak.aspectauthority.gate.ConstitutionalGateVerdicts;
import com.isc.edrak.aspectauthority.gate.GateVerdict;
import com.isc.edrak.assembly.AssemblyVersion;
import com.isc.edrak.experience.Experience;
import com.isc.edrak.experience.ExperienceVersion;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.security.CallerIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Holds a person's hand-off to the builder to EdrakQi's constitutional gate, by mode (ADR-068 amendment 1).
 *
 * <p>The implementation audit of 2 November 2026 found the gate "no automatic phase-two hand-off without an approved
 * blueprint" PARTIAL: EdrakQi's own hand-off needs a stored PASS on the very version, but a person could hand over on a
 * FAIL (BLD-00000003 reached the builder while CGV-00000029 was FAIL), and against an assembly bound to another version
 * of the experience (ASM-00000003 v2, bound to v1, handed over against v3). This class asks, on every person's
 * hand-off, what the gate said on the version handed over and whether the assembly is bound to it, and then, as
 * {@link HandoverGateProperties#getGateMode()} says:
 *
 * <ul>
 *   <li>{@code WATCH} (default, the owner has not chosen): the hand-off goes through; what {@code REFUSE} would refuse
 *       is audited {@code HANDOVER_WOULD_REFUSE} and kept on the build request;</li>
 *   <li>{@code REQUIRE_REASON}: refused 409 unless the person writes a reason, which is the override (ADR-095 §3:
 *       written, shown, one version only, counted monthly), audited {@code HANDOVER_GATE_OVERRIDDEN} and kept on the
 *       build request. No reason covers a mandatory requirement (ADR-095 §6.4) or an assembly bound to another
 *       version: that one is re-bound, not argued past;</li>
 *   <li>{@code REFUSE}: refused 409, no override.</li>
 * </ul>
 *
 * <p>EdrakQi's own hand-off keeps its own checks (a stored, latest PASS on the version) and gains the assembly check
 * here, which it never overrides ({@link #checkEdrakQi}).
 *
 * <p>What the gate said is written onto the build request in the transaction that issues it, when
 * {@link BuildRequestStore.Issued} is heard, so the hand-off itself carries one call to this class.
 */
@Component
public class HandoverGuard {

    public static final String GATE_NOT_PASSED = "GATE_NOT_PASSED";
    public static final String GATE_NOT_RUN = "GATE_NOT_RUN";
    public static final String MANDATORY_REQUIREMENT_FAILED = "MANDATORY_REQUIREMENT_FAILED";
    public static final String ASSEMBLY_ON_ANOTHER_VERSION = "ASSEMBLY_ON_ANOTHER_VERSION";

    public static final String ACTION_OVERRIDDEN = "HANDOVER_GATE_OVERRIDDEN";
    public static final String ACTION_WOULD_REFUSE = "HANDOVER_WOULD_REFUSE";
    public static final String ACTION_REFUSED = "HANDOVER_GATE_REFUSED";

    public static final String PASSED = "PASSED";
    public static final String OVERRIDDEN = "OVERRIDDEN";
    public static final String WOULD_REFUSE = "WOULD_REFUSE";

    /** ADR-095 §6.4: the facets that are mandatory requirements. As {@code ShadowCapabilityVerdicts} reads them. */
    static final Set<String> MANDATORY_FACETS = Set.of("compliance", "data-consent");
    /** ADR-095 §6.4: the kept-manual areas, whose every decision is a mandatory requirement. As V144 records them. */
    static final Set<String> MANDATORY_AREAS = Set.of("kyc", "aml", "health-consultation", "telemedicine",
            "utility-bills", "pension", "merchant");

    /** The gate's check keys this class reads ({@code GateRules}, package-private there). */
    static final String CHECK_ASPECT_EVIDENCE = "aspect-evidence";
    static final String CHECK_VISION_ADDRESSED = "vision-addressed";

    static final int REASON_MAX = 2000;

    private static final Logger log = LoggerFactory.getLogger(HandoverGuard.class);

    /** One failed check of the verdict, as the gate recorded it; on a HOLD, its reason with no label. */
    public record FailedCheck(String key, String label, String detail) {
    }

    /**
     * What the guard found and did.
     *
     * @param allowed          the hand-off may go on
     * @param outcome          PASSED, OVERRIDDEN or WOULD_REFUSE when allowed; null when refused
     * @param code             the refusal code that applies, or null when the gate passed and the assembly is bound
     * @param mode             the mode it was asked under
     * @param verdictRef       the CGV- verdict on this version, or null when none
     * @param verdict          PASS, HOLD or FAIL, or null when none
     * @param failedChecks     the verdict's failed checks (or its HOLD reasons)
     * @param mandatory        the failure touches a mandatory requirement (ADR-095 §6.4)
     * @param mandatoryBecause why, in words, one line per requirement
     * @param overridden       a person's written reason carried it past the gate
     * @param overridePossible a reason would carry a refused hand-off past the gate (REQUIRE_REASON only)
     * @param assemblyRef      the assembly handed over with it, or null
     * @param assemblyBoundTo  the experience version that assembly is bound to, or null
     */
    public record Decision(boolean allowed, String outcome, String code, String mode, String verdictRef,
                           String verdict, List<FailedCheck> failedChecks, boolean mandatory,
                           List<String> mandatoryBecause, boolean overridden, boolean overridePossible,
                           String assemblyRef, Long assemblyBoundTo) {
    }

    /** A hand-off the guard refused, with what the console needs to show it and offer a reason box. */
    public static class Refused extends RefusedException {

        private final transient Decision decision;

        Refused(Decision decision, String reason, String remedy) {
            super(decision.code(), 409, reason, remedy);
            this.decision = decision;
        }

        public Decision decision() {
            return decision;
        }
    }

    /** What was found before the build request existed, waiting for {@link BuildRequestStore.Issued}. */
    private record Pending(String experienceRef, long version, Decision decision, CallerIdentity caller,
                           String overrideReason, java.util.UUID versionId) {
    }

    private static final ThreadLocal<Pending> PENDING = new ThreadLocal<>();

    private final HandoverGateProperties properties;
    private final ObjectProvider<ConstitutionalGateVerdicts> verdicts;
    private final ExperienceJourneyService journeys;
    private final BuildRequestStore store;
    private final AuditService audit;

    public HandoverGuard(HandoverGateProperties properties, ObjectProvider<ConstitutionalGateVerdicts> verdicts,
                         ExperienceJourneyService journeys, BuildRequestStore store, AuditService audit) {
        this.properties = properties;
        this.verdicts = verdicts;
        this.journeys = journeys;
        this.store = store;
        this.audit = audit;
    }

    public HandoverGateProperties.Mode mode() {
        return properties.getGateMode();
    }

    /**
     * A person's hand-off of the confirmed version {@code v}: the assembly the journey draws, if it is drawn from one,
     * is the one handed over.
     */
    Decision checkPerson(Experience e, ExperienceVersion v, ExperienceJourneyService.Journey journey,
                         CallerIdentity caller, String overrideReason) {
        return check(e.getPublicId(), v, assemblyOf(e, journey), caller, overrideReason);
    }

    /**
     * Asks the gate about a person's hand-off of {@code v} with {@code assembly}, and refuses, records or lets it
     * through as the mode says.
     *
     * @throws Refused when the mode refuses it
     */
    public Decision check(String experienceRef, ExperienceVersion v, AssemblyVersion assembly, CallerIdentity caller,
                          String overrideReason) {
        clear();
        var mode = mode();
        var reason = overrideReason == null || overrideReason.isBlank() ? null : overrideReason.strip();
        if (reason != null && reason.length() > REASON_MAX) {
            throw new IllegalArgumentException("The reason for handing over past the gate is at most " + REASON_MAX
                    + " characters.");
        }
        var f = assess(experienceRef, v.getVersion(), v.getDomainCodes(), assembly);
        Decision decision;
        if (f.code() == null) {
            decision = f.decide(mode, true, PASSED, false, false);
        } else if (mode == HandoverGateProperties.Mode.WATCH) {
            decision = f.decide(mode, true, WOULD_REFUSE, false, false);
        } else {
            var overridable = mode == HandoverGateProperties.Mode.REQUIRE_REASON
                    && !ASSEMBLY_ON_ANOTHER_VERSION.equals(f.code()) && !f.mandatory();
            if (overridable && reason != null) {
                decision = f.decide(mode, true, OVERRIDDEN, true, true);
            } else {
                var refused = f.decide(mode, false, null, false, overridable);
                audit.recordDenied(caller, ACTION_REFUSED, AuditService.OBJECT_EXPERIENCE_VERSION, v.getId(),
                        experienceRef, v.getVersion(), detail(refused, reason, null));
                throw new Refused(refused, f.message(experienceRef, v.getVersion()), remedy(refused));
            }
        }
        stash(new Pending(experienceRef, v.getVersion(), decision, caller, reason, v.getId()));
        return decision;
    }

    /**
     * EdrakQi's own hand-off (ADR-068): its PASS checks stay in {@link BuildHandoverService#handOverByEdrakQi}; this
     * adds the assembly's binding, which EdrakQi never overrides, and keeps the verdict on the build request.
     *
     * @throws RefusedException {@code ASSEMBLY_ON_ANOTHER_VERSION} when the assembly is bound to another version
     */
    Decision checkEdrakQi(Experience e, ExperienceVersion v, ExperienceJourneyService.Journey journey,
                          GateVerdict verdict) {
        clear();
        var asm = assemblyOf(e, journey);
        if (asm != null && asm.getExperienceVersion() != v.getVersion()) {
            throw new RefusedException(ASSEMBLY_ON_ANOTHER_VERSION, 409, asm.getAssembly().getPublicId() + " v"
                    + asm.getVersion() + " is bound to " + e.getPublicId() + " v" + asm.getExperienceVersion()
                    + ", not v" + v.getVersion() + "; EdrakQi hands over only an assembly bound to the version handed over.",
                    "Propose the assembly again against v" + v.getVersion() + " and confirm it.");
        }
        var decision = new Decision(true, PASSED, null, mode().name(), verdict.id(), verdict.verdict().name(),
                List.of(), false, List.of(), false, false, asm == null ? null : asm.getAssembly().getPublicId(),
                asm == null ? null : asm.getExperienceVersion());
        stash(new Pending(e.getPublicId(), v.getVersion(), decision, CallerIdentity.system("edrakqi"), null, v.getId()));
        return decision;
    }

    /**
     * The build request now exists, in the hand-off's transaction: what the gate said is written on it, and an
     * override or a would-refuse is audited with the request's id.
     */
    @EventListener
    public void onIssued(BuildRequestStore.Issued issued) {
        var p = PENDING.get();
        PENDING.remove();
        if (p == null || !p.experienceRef().equals(issued.experiencePublicId()) || p.version() != issued.experienceVersion()) {
            return;
        }
        var d = p.decision();
        store.recordGate(issued.publicId(), new BuildRequestStore.HandoverGate(d.mode(), d.outcome(), d.verdictRef(),
                d.verdict() == null ? null : "PASS".equals(d.verdict()), d.code(),
                d.failedChecks().stream().map(FailedCheck::key).toList(), d.mandatory(), p.overrideReason()));
        if (OVERRIDDEN.equals(d.outcome()) || WOULD_REFUSE.equals(d.outcome())) {
            audit.recordAllowed(p.caller(), OVERRIDDEN.equals(d.outcome()) ? ACTION_OVERRIDDEN : ACTION_WOULD_REFUSE,
                    AuditService.OBJECT_EXPERIENCE_VERSION, p.versionId(), p.experienceRef(), p.version(),
                    detail(d, p.overrideReason(), issued.publicId()));
            log.info("Build request {} for {} v{} went past the gate: {} ({}, mode {})", issued.publicId(),
                    p.experienceRef(), p.version(), d.outcome(), d.code(), d.mode());
        }
    }

    // ── what the gate said ────────────────────────────────────────────────

    /** What was found, before the mode is applied. */
    record Finding(String code, String verdictRef, String verdict, List<FailedCheck> failedChecks, boolean mandatory,
                   List<String> mandatoryBecause, String assemblyRef, Long assemblyVersion, Long assemblyBoundTo,
                   String latestElsewhere) {

        Decision decide(HandoverGateProperties.Mode mode, boolean allowed, String outcome, boolean overridden,
                        boolean overridePossible) {
            return new Decision(allowed, outcome, code, mode.name(), verdictRef, verdict, failedChecks, mandatory,
                    mandatoryBecause, overridden, overridePossible, assemblyRef, assemblyBoundTo);
        }

        String message(String experienceRef, long version) {
            var what = experienceRef + " v" + version;
            return switch (code) {
                case ASSEMBLY_ON_ANOTHER_VERSION -> assemblyRef + " v" + assemblyVersion + " is bound to " + experienceRef
                        + " v" + assemblyBoundTo + ", not v" + version + ": the builder would build another version's "
                        + "assembly.";
                case GATE_NOT_RUN -> "The constitutional gate has no verdict on " + what
                        + (latestElsewhere == null ? "" : " (its latest, " + latestElsewhere + ", is on another version)")
                        + "; a hand-off the gate has not judged counts as not passed."
                        + (mandatory ? " " + String.join("; ", mandatoryBecause) + "." : "");
                case MANDATORY_REQUIREMENT_FAILED -> verdictRef + " is " + verdict + " on " + what + " and the failure "
                        + "touches a mandatory requirement (ADR-095 §6.4): " + String.join("; ", mandatoryBecause)
                        + ". No reason overturns it.";
                default -> verdictRef + " is " + verdict + " on " + what + ": "
                        + String.join("; ", failedChecks.stream().map(c -> c.key()
                        + (c.detail() == null || c.detail().isBlank() ? "" : " (" + c.detail() + ")")).toList()) + ".";
            };
        }
    }

    Finding assess(String experienceRef, long version, Collection<String> areas, AssemblyVersion assembly) {
        var areaReasons = new ArrayList<String>();
        for (var a : areas == null ? List.<String>of() : areas) {
            if (a != null && MANDATORY_AREAS.contains(a.strip().toLowerCase(Locale.ROOT))) {
                areaReasons.add("the area " + a.strip() + " is kept manual, every decision in it a mandatory requirement");
            }
        }
        String asmRef = assembly == null ? null : assembly.getAssembly().getPublicId();
        Long asmVersion = assembly == null ? null : assembly.getVersion();
        Long boundTo = assembly == null ? null : assembly.getExperienceVersion();
        var gate = verdicts.getIfAvailable();
        var latest = gate == null ? null : gate.latest(experienceRef).orElse(null);
        var onThis = latest != null && latest.experienceVersion() == version ? latest : null;
        var failed = new ArrayList<FailedCheck>();
        var mandatoryBecause = new ArrayList<String>(areaReasons);
        if (onThis != null && !onThis.passed()) {
            var checks = onThis.checks() == null ? List.<GateVerdict.Check>of() : onThis.checks();
            checks.stream().filter(c -> !c.ok()).forEach(c -> failed.add(new FailedCheck(c.key(), c.label(), c.detail())));
            if (failed.isEmpty()) { // a HOLD: the floor held, the model or its absence held it
                (onThis.reasons() == null ? List.<String>of() : onThis.reasons())
                        .forEach(r -> failed.add(new FailedCheck(r, null, null)));
            }
            mandatoryBecause.addAll(mandatoryChecks(checks));
        }
        String code;
        if (boundTo != null && boundTo != version) {
            code = ASSEMBLY_ON_ANOTHER_VERSION;
        } else if (onThis == null) {
            code = GATE_NOT_RUN;
        } else if (onThis.passed()) {
            code = null;
        } else {
            code = mandatoryBecause.isEmpty() ? GATE_NOT_PASSED : MANDATORY_REQUIREMENT_FAILED;
        }
        var passedGate = onThis != null && onThis.passed();
        var mandatory = !passedGate && !mandatoryBecause.isEmpty();
        return new Finding(code, onThis == null ? null : onThis.id(), onThis == null ? null : onThis.verdict().name(),
                List.copyOf(failed), mandatory, mandatory ? List.copyOf(mandatoryBecause) : List.of(), asmRef,
                asmVersion, boundTo, onThis == null && latest != null ? latest.id() + " on v" + latest.experienceVersion() : null);
    }

    /**
     * Which failed checks of a verdict fall on a mandatory facet (ADR-095 §6.4). The gate's checks carry a key, a label
     * and a detail in words, not the facets they rest on, so only two can be read: {@code aspect-evidence} names the
     * titles of the facets resting on proposed evidence alone, and {@code vision-addressed} names {@code facet:<code>}
     * where a vision statement expects a facet no confirmed evidence carries. The others (version, readiness, critic,
     * principles, vision) do not name a facet; they count as mandatory only through the experience's area.
     */
    static List<String> mandatoryChecks(List<GateVerdict.Check> checks) {
        var out = new ArrayList<String>();
        for (var c : checks) {
            if (c.ok() || c.detail() == null) {
                continue;
            }
            for (var facet : MANDATORY_FACETS.stream().sorted().toList()) {
                if (CHECK_ASPECT_EVIDENCE.equals(c.key())
                        && c.detail().contains(ExperienceFacets.byCode(facet).title())) {
                    out.add("the facet " + facet + " rests on proposed evidence alone");
                } else if (CHECK_VISION_ADDRESSED.equals(c.key()) && c.detail().contains("facet:" + facet)) {
                    out.add("a vision statement expects facet:" + facet + " and no confirmed evidence bound to the "
                            + "experience carries it");
                }
            }
        }
        return out;
    }

    private AssemblyVersion assemblyOf(Experience e, ExperienceJourneyService.Journey journey) {
        return journey.graph() != null && "ASSEMBLY".equals(journey.graph().source())
                ? journeys.latestAssembly(e).orElse(null) : null;
    }

    private static String remedy(Decision d) {
        return switch (d.code()) {
            case ASSEMBLY_ON_ANOTHER_VERSION -> "Propose the assembly again against the confirmed version of the "
                    + "experience and confirm it; no reason covers an assembly bound to another version.";
            case MANDATORY_REQUIREMENT_FAILED -> "Close the mandatory requirement on the record, then evaluate the gate "
                    + "again. No intervention overturns a refusal on one (ADR-095 §6.4).";
            case GATE_NOT_RUN -> d.overridePossible()
                    ? "Evaluate the gate on this version, or hand over with a written overrideReason: it is audited, "
                    + "kept on the build request and reported monthly."
                    : "Evaluate the gate on this version (POST /api/v1/journeys/{ref}/constitutional-gate/evaluate).";
            default -> d.overridePossible()
                    ? "Close what the gate found and evaluate it again, or hand over with a written overrideReason: it "
                    + "is audited, kept on the build request and reported monthly (ADR-095 §3)."
                    : "Close what the gate found and evaluate it again.";
        };
    }

    private static Map<String, Object> detail(Decision d, String reason, String buildRequest) {
        var m = new LinkedHashMap<String, Object>();
        if (buildRequest != null) {
            m.put("buildRequest", buildRequest);
        }
        m.put("mode", d.mode());
        m.put("code", d.code() == null ? "" : d.code());
        m.put("gateVerdict", d.verdictRef() == null ? "" : d.verdictRef());
        m.put("verdict", d.verdict() == null ? "" : d.verdict());
        m.put("failedChecks", d.failedChecks().stream().map(FailedCheck::key).toList());
        m.put("mandatory", d.mandatory());
        m.put("mandatoryBecause", d.mandatoryBecause());
        m.put("assembly", d.assemblyRef() == null ? "" : d.assemblyRef());
        m.put("assemblyBoundTo", d.assemblyBoundTo() == null ? "" : d.assemblyBoundTo());
        m.put("overridePossible", d.overridePossible());
        m.put("reason", reason == null ? "" : reason);
        return m;
    }

    private static void stash(Pending p) {
        PENDING.set(p);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            // A hand-off refused after this point (already handed over, a builder that fails) must not leave its
            // finding for the next hand-off on this thread.
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    PENDING.remove();
                }
            });
        }
    }

    private static void clear() {
        PENDING.remove();
    }
}
