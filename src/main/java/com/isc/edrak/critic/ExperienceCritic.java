package com.isc.edrak.critic;

import com.isc.edrak.assembly.AssemblyService;
import com.isc.edrak.common.PublicIdSequence;
import com.isc.edrak.constitution.ConstitutionService;
import com.isc.edrak.decision.DecisionService;
import com.isc.edrak.experience.ExperienceLifecycleService;
import com.isc.edrak.experience.ExperienceNotFoundException;
import com.isc.edrak.experience.ExperienceVersionRepository;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The Experience Critic (specification sections 13 and 22, M9).
 *
 * <p>The first thing in Edrak that judges rather than remembers, and the design
 * is shaped by being careful about what that licenses.
 *
 * <p>It produces findings, never decisions. Section 2's rule — no agent writes
 * corporate truth — does not stop applying because the subject is a design
 * instead of a claim, so a critique is evidence put in front of a person, and
 * nothing here changes an experience's state. A violation does not block
 * confirmation; it tells the authority who is about to confirm what they are
 * confirming.
 *
 * <p>It judges only against confirmed principles. Each check names the section
 * 13 principle it enforces, and runs only while that principle is confirmed, so
 * retiring a principle stops it being enforced. That is what it means for the
 * Constitution to be governed data rather than code — and it means a finding
 * can always be traced to a versioned standard with an owner, rather than being
 * Edrak's opinion.
 *
 * <p>It reports what it could not decide. Several principles have no
 * mechanically decidable test: whether communication supports reassurance is a
 * judgement about language. Those are listed as deferred rather than passed
 * over in silence, because an author reading a clean report would otherwise
 * reasonably believe the whole Constitution had been checked.
 */
@Service
public class ExperienceCritic {

    static final String ACTION_CRITIQUE = "EXPERIENCE_CRITIQUED";
    static final String OBJECT_CRITIQUE = "CRITIQUE";

    private final List<PrincipleCheck> checks;
    private final ExperienceLifecycleService experienceService;
    private final ExperienceVersionRepository experienceVersionRepository;
    private final com.isc.edrak.experience.ExperienceRepository experienceRepository;
    private final AssemblyService assemblyService;
    private final ConstitutionService constitutionService;
    private final DecisionService decisionService;
    private final CritiqueRepository critiqueRepository;
    private final AuditService auditService;
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.session.observability.RelationshipMetrics> metrics;
    private final PublicIdSequence publicIdSequence;
    private final Clock clock;

    public ExperienceCritic(List<PrincipleCheck> checks,
                            ExperienceLifecycleService experienceService,
                            ExperienceVersionRepository experienceVersionRepository,
                            com.isc.edrak.experience.ExperienceRepository experienceRepository,
                            AssemblyService assemblyService,
                            ConstitutionService constitutionService,
                            DecisionService decisionService,
                            CritiqueRepository critiqueRepository,
                            AuditService auditService,
                            PublicIdSequence publicIdSequence,
                            Clock clock,
                            org.springframework.beans.factory.ObjectProvider<com.isc.edrak.session.observability.RelationshipMetrics> metrics) {
        this.metrics = metrics;
        this.checks = checks;
        this.experienceService = experienceService;
        this.experienceVersionRepository = experienceVersionRepository;
        this.experienceRepository = experienceRepository;
        this.assemblyService = assemblyService;
        this.constitutionService = constitutionService;
        this.decisionService = decisionService;
        this.critiqueRepository = critiqueRepository;
        this.auditService = auditService;
        this.publicIdSequence = publicIdSequence;
        this.clock = clock;
    }

    /**
     * Critiques an experience against the Constitution as it currently stands.
     *
     * @param version the exact experience version, or null for the confirmed
     *                one. A proposal can be critiqued before it is confirmed,
     *                which is the point: the findings are most useful while
     *                the design can still change.
     */
    @Transactional
    public CritiqueReport critique(String reference, Long version, CallerIdentity caller) {
        // A critique is a write: it leaves a CRT- record with the caller's name
        // on it. The read scope asks the enterprise what it knows and records
        // nothing, so it cannot be what licenses a governed row either. Asked
        // before anything is looked up, so a caller who may not critique learns
        // nothing about which experiences or versions exist.
        if (!caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            auditService.recordDenied(caller, ACTION_CRITIQUE, OBJECT_CRITIQUE, null, null, null,
                    Map.of("reason", "missing scope " + CallerIdentity.SCOPE_PROPOSE));
            throw new NotAuthorizedException(
                    "Critiquing an experience requires the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE));
        }

        var experience = experienceService.require(reference);
        var versions = experienceVersionRepository.findByExperienceIdOrderByVersionAsc(experience.getId());
        if (versions.stream().noneMatch(v -> visibleTo(caller, v))) {
            // Every version is outside what this caller may read, so the
            // experience itself is: answered exactly as one that does not exist.
            auditService.recordDenied(caller, ACTION_CRITIQUE, OBJECT_CRITIQUE,
                    experience.getId(), experience.getPublicId(), version,
                    Map.of("reason", "no version visible to the caller"));
            throw new ExperienceNotFoundException(reference);
        }
        var subjectVersion = version == null
                ? experienceVersionRepository
                        .findByExperienceIdAndState(experience.getId(), LifecycleState.CONFIRMED)
                        .orElseThrow(() -> new ExperienceNotFoundException(
                                "%s (no confirmed version)".formatted(reference)))
                : experienceVersionRepository
                        .findByExperienceIdAndVersion(experience.getId(), version)
                        .orElseThrow(() -> new ExperienceNotFoundException(reference, version));

        if (!visibleTo(caller, subjectVersion)) {
            // The same sentence an absent version gets. A distinct refusal would
            // confirm the version exists, and the findings would describe a
            // design the caller is not allowed to see.
            auditService.recordDenied(caller, ACTION_CRITIQUE, OBJECT_CRITIQUE,
                    experience.getId(), experience.getPublicId(), subjectVersion.getVersion(),
                    Map.of("classification", subjectVersion.getClassification().name(),
                            "state", subjectVersion.getState().name()));
            throw version == null
                    ? new ExperienceNotFoundException("%s (no confirmed version)".formatted(reference))
                    : new ExperienceNotFoundException(reference, version);
        }

        // The assembly is optional: an experience can be critiqued before
        // anyone has composed it, and the checks that need one say so.
        var assembly = confirmedAssemblyOf(reference);

        var confirmedVersions = constitutionService.confirmedPrinciples();
        var confirmed = confirmedVersions.stream()
                .map(principle -> principle.getPrinciple().getCode())
                .toList();
        // The digest keeps each principle's version too: a principle whose text was
        // reconfirmed can change a verdict without the list of codes changing.
        var confirmedForDigest = confirmedVersions.stream()
                .map(principle -> principle.getPrinciple().getCode() + ":" + principle.getVersion())
                .toList();
        var decisionCount = decisionService.confirmedForExperience(experience.getId()).size();
        var subject = new CritiqueSubject(subjectVersion, assembly, confirmed, decisionCount,
                caller);

        var findings = new ArrayList<CritiqueFindingDraft>();
        var checked = new ArrayList<String>();
        for (var check : checks) {
            if (!confirmed.contains(check.principleCode())) {
                // The principle is not confirmed, so there is no standard to
                // enforce. A check that ran anyway would be Edrak's opinion.
                continue;
            }
            checked.add(check.principleCode());
            var found = check.check(subject);
            found.forEach(f -> metrics.ifAvailable(m -> m.constitutionConcern(f.principleCode(), f.severity().name())));
            findings.addAll(found);
        }

        // Confirmed principles nothing can decide mechanically.
        var deferred = confirmed.stream().filter(code -> !checked.contains(code)).toList();

        var critique = critiqueRepository.save(new Critique(
                publicIdSequence.nextCritiquePublicId(),
                experience.getId(),
                subjectVersion.getVersion(),
                assembly == null ? null : assembly.getId(),
                checked,
                deferred,
                findings,
                caller.subject(),
                clock.instant(),
                inputsDigest(confirmedForDigest, decisionCount)));

        auditService.recordAllowed(caller, ACTION_CRITIQUE, OBJECT_CRITIQUE,
                critique.getId(), critique.getPublicId(), subjectVersion.getVersion(),
                Map.of("experience", experience.getCode(),
                        "violations", critique.getViolationCount(),
                        "advisories", critique.getAdvisoryCount(),
                        "principlesChecked", checked.size(),
                        "principlesDeferred", deferred.size()));

        return CritiqueReport.of(critique, experience.getCode(), subjectVersion.getVersion(),
                assembly);
    }

    /**
     * Whether this version of the experience is still a proposal. ADR-012 amendment 1: a version just proposed
     * cannot yet have a confirmed decision behind it, so its reasoning is asked of the person in the conversation
     * rather than raised against it as a violation. False when the version cannot be read: then nothing is held back.
     */
    @Transactional(readOnly = true)
    public boolean proposed(String reference, long version) {
        try {
            var experience = experienceService.require(reference);
            return experienceVersionRepository.findByExperienceIdAndVersion(experience.getId(), version)
                    .map(v -> v.getState() == LifecycleState.PROPOSED).orElse(false);
        } catch (RuntimeException unread) {
            return false;
        }
    }

    /**
     * The two inputs that are not already part of a critique's identity: the
     * Constitution's confirmed principles with their versions, and how many
     * decisions are confirmed for the experience. A verdict cannot change
     * unless one of these, the experience's version or the assembly's changes
     * — which is what makes reuse safe without a clock.
     */
    static String inputsDigest(List<String> confirmedPrinciples, int decisionCount) {
        var basis = String.join(",", confirmedPrinciples.stream().sorted().toList()) + "|decisions=" + decisionCount;
        try {
            var digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(basis.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /**
     * The critique this experience already has, if nothing it was computed
     * from has changed: the experience's version, the assembly's, the
     * Constitution's confirmed principles and the decisions confirmed for it.
     *
     * <p>It used to be "a critique from the last ten minutes", which made a
     * reading of an untouched experience cost three and a half seconds of
     * graph queries whenever a person came back after lunch. A clock is a
     * guess about change; these four are the change itself.
     */
    @Transactional(readOnly = true)
    public java.util.Optional<CritiqueReport> reusable(String reference, long version, CallerIdentity caller) {
        var experience = experienceService.require(reference);
        var subjectVersion = experienceVersionRepository.findByExperienceIdAndVersion(experience.getId(), version).orElse(null);
        if (subjectVersion == null || !visibleTo(caller, subjectVersion)) {
            return java.util.Optional.empty();
        }
        var assembly = confirmedAssemblyOf(reference);
        var assemblyId = assembly == null ? null : assembly.getId();
        var confirmed = constitutionService.confirmedPrinciples().stream()
                .map(principle -> principle.getPrinciple().getCode() + ":" + principle.getVersion())
                .toList();
        var digest = inputsDigest(confirmed, decisionService.confirmedForExperience(experience.getId()).size());
        return critiqueRepository.findByExperienceIdOrderByCreatedAtDesc(experience.getId()).stream()
                .filter(c -> c.getExperienceVersion() == version && java.util.Objects.equals(c.getAssemblyVersionId(), assemblyId)
                        && digest.equals(c.getInputsDigest()))
                .findFirst()
                .map(c -> CritiqueReport.of(c, experience.getCode(), version, assembly));
    }

    /** Earlier critiques of this experience, newest first. */
    @Transactional(readOnly = true)
    public List<CritiqueReport> history(String reference, CallerIdentity caller) {
        var experience = experienceService.require(reference);
        // A critique's findings describe the version it judged, so they are
        // read through that version's gate: a finding about a design the caller
        // may not see is a description of that design.
        var visible = versionsVisibleTo(experience.getId(), caller);
        if (visible.isEmpty()) {
            throw new ExperienceNotFoundException(reference);
        }
        return critiqueRepository
                .findByExperienceIdOrderByCreatedAtDesc(experience.getId()).stream()
                .filter(critique -> visible.contains(critique.getExperienceVersion()))
                .map(critique -> CritiqueReport.of(critique, experience.getCode(),
                        critique.getExperienceVersion(), null))
                .toList();
    }

    /**
     * The versions of this experience the caller may see. Anything that shows
     * a critique reads it through these, wherever it is shown: the MCP
     * history of an experience listed every critique until 10 October 2026.
     */
    @Transactional(readOnly = true)
    public java.util.Set<Long> versionsVisibleTo(java.util.UUID experienceId, CallerIdentity caller) {
        return experienceVersionRepository.findByExperienceIdOrderByVersionAsc(experienceId).stream()
                .filter(v -> visibleTo(caller, v))
                .map(com.isc.edrak.experience.ExperienceVersion::getVersion)
                .collect(java.util.stream.Collectors.toSet());
    }

    /** One thing the Constitution says about a design that is still being drawn. */
    public record Advice(String principleCode, String severity, String step, String message) {
    }

    /**
     * What the Constitution says about a design before anyone confirms it.
     *
     * <p>A critique is the enterprise's judgement of what it has settled: it
     * reads the confirmed assembly, writes a governed report, and is reused
     * until something it rests on changes. That is right for a record and
     * useless for a draft — by the time an author can be told, the design is
     * already the enterprise's. So the Constitution could only ever grade a
     * finished thing.
     *
     * <p>This runs exactly the same checks, against the design as it currently
     * stands — the confirmed assembly, or the latest proposal when nothing is
     * confirmed — and <strong>writes nothing at all</strong>. No critique row,
     * no governed verdict, no reuse. It is the blueprint talking back while the
     * drawing can still change, and a draft's shortcomings are not the
     * enterprise's record of anything.
     *
     * <p>Only principles that are confirmed are enforced, exactly as in a
     * critique: a check whose principle ISC has not confirmed would be
     * EdrakQi's opinion.
     */
    @Transactional(readOnly = true)
    public List<Advice> advise(String reference, CallerIdentity caller) {
        // Asked, never thrown. This runs inside a conversation's transaction,
        // and an exception here — even one caught immediately — marks that
        // transaction rollback-only and takes the turn's own writes down with
        // it at commit.
        var experience = experienceRepository.findByCode(reference)
                .or(() -> experienceRepository.findByPublicId(reference))
                .orElse(null);
        if (experience == null) {
            return List.of();
        }
        var versions = experienceVersionRepository.findByExperienceIdOrderByVersionAsc(experience.getId());
        if (versions.isEmpty()) {
            return List.of();
        }
        var subjectVersion = versions.get(versions.size() - 1);
        if (!caller.mayRead(subjectVersion.getClassification())) {
            return List.of();
        }
        var assembly = assemblyService.findConfirmedOrProposed(reference).orElse(null);
        var confirmed = constitutionService.confirmedPrinciples().stream()
                .map(principle -> principle.getPrinciple().getCode())
                .toList();
        var decisionCount = decisionService.confirmedForExperience(experience.getId()).size();
        var subject = new CritiqueSubject(subjectVersion, assembly, confirmed, decisionCount, caller);

        var advice = new ArrayList<Advice>();
        for (var check : checks) {
            if (!confirmed.contains(check.principleCode())) {
                continue;
            }
            for (var found : check.check(subject)) {
                advice.add(new Advice(found.principleCode(), found.severity().name(), found.stepKey(), found.message()));
            }
        }
        return List.copyOf(advice);
    }

    /**
     * Whether this caller may see this version at all: its classification, and,
     * for a proposal, whether the caller may look at work not yet confirmed.
     */
    private static boolean visibleTo(CallerIdentity caller, com.isc.edrak.experience.ExperienceVersion version) {
        return caller.mayRead(version.getClassification())
                && (version.getState() != LifecycleState.PROPOSED || caller.mayReadProposals());
    }

    private com.isc.edrak.assembly.AssemblyVersion confirmedAssemblyOf(String reference) {
        // Asked rather than caught: a repository method that throws inside this
        // transaction would mark it rollback-only, and the critique this method
        // is about to write would be lost at commit.
        return assemblyService.findConfirmed(reference).orElse(null);
    }
}
