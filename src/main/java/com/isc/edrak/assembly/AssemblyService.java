package com.isc.edrak.assembly;

import com.isc.edrak.common.Classification;
import com.isc.edrak.common.PublicIdSequence;
import com.isc.edrak.experience.ExperienceLifecycleService;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.ValidationDecision;
import com.isc.edrak.governance.ValidationRecord;
import com.isc.edrak.governance.ValidationRecordRepository;
import com.isc.edrak.observability.CorrelationId;
import com.isc.edrak.outbox.EventType;
import com.isc.edrak.outbox.OutboxRecorder;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Governed assembly lifecycle (specification sections 6.2, 14 and 14.1).
 *
 * <p>An assembly is validated at every write and again at confirmation, and the
 * two are not the same check. Proposing validates so the author sees what is
 * wrong while they can still fix it; confirming validates because the registry
 * moves underneath a proposal — a capability that resolved on Tuesday can be
 * retired by Thursday, and section 14.1's rules are about what is true when the
 * enterprise commits, not about what was true when someone drafted it.
 *
 * <p>An invalid assembly is refused at confirmation rather than confirmed with
 * a warning. Section 14.1 says a confirmed EAL validates; an assembly that
 * names a capability nobody has is not a slightly imperfect record of intent,
 * it is a plan that cannot run.
 */
@Service
public class AssemblyService {

    static final String ACTION_PROPOSE = "ASSEMBLY_PROPOSED";
    static final String ACTION_CONFIRM = "ASSEMBLY_CONFIRMED";
    static final String ACTION_REJECT = "ASSEMBLY_REJECTED";
    static final String ACTION_SUPERSEDE = "ASSEMBLY_SUPERSEDED";
    static final String OBJECT_ASSEMBLY_VERSION = "ASSEMBLY_VERSION";

    private final AssemblyRepository assemblyRepository;
    private final AssemblyVersionRepository versionRepository;
    private final ExperienceLifecycleService experienceService;
    private final com.isc.edrak.experience.ExperienceRepository experienceRepository;
    private final EalParser parser;
    private final EalValidator validator;
    private final ValidationRecordRepository validationRepository;
    private final AuthorityService authorityService;
    private final AuditService auditService;
    private final OutboxRecorder outboxRecorder;
    private final PublicIdSequence publicIdSequence;
    private final Clock clock;

    public AssemblyService(AssemblyRepository assemblyRepository,
                           AssemblyVersionRepository versionRepository,
                           ExperienceLifecycleService experienceService,
                           com.isc.edrak.experience.ExperienceRepository experienceRepository,
                           EalParser parser,
                           EalValidator validator,
                           ValidationRecordRepository validationRepository,
                           AuthorityService authorityService,
                           AuditService auditService,
                           OutboxRecorder outboxRecorder,
                           PublicIdSequence publicIdSequence,
                           Clock clock) {
        this.assemblyRepository = assemblyRepository;
        this.versionRepository = versionRepository;
        this.experienceService = experienceService;
        this.experienceRepository = experienceRepository;
        this.parser = parser;
        this.validator = validator;
        this.validationRepository = validationRepository;
        this.authorityService = authorityService;
        this.auditService = auditService;
        this.outboxRecorder = outboxRecorder;
        this.publicIdSequence = publicIdSequence;
        this.clock = clock;
    }

    /** Reads the pains tied to an experience, to hold a step's {@code removes} to them. Optional for unit wiring. */
    private org.springframework.jdbc.core.JdbcTemplate jdbc;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setJdbc(org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * A step may say it removes only a pain tied to the experience it designs (a pain relationship proposed or
     * confirmed, not archived or merged): stage 2, the owner's goal of 11 November 2026. Any other reference is
     * refused, naming the pains that are tied, so a design never claims a pain outside its own context.
     */
    private void requireTiedPains(com.isc.edrak.experience.Experience experience, EalDocument parsed) {
        var named = new java.util.LinkedHashSet<String>();
        parsed.steps().forEach(s -> named.addAll(s.removes()));
        if (named.isEmpty() || jdbc == null) {
            return;
        }
        var tied = new java.util.LinkedHashSet<>(jdbc.queryForList("""
                select distinct p.public_id from pain_relationship r join pain p on p.id = r.pain_id
                where r.experience_id = ? and r.state in ('PROPOSED', 'CONFIRMED')
                  and p.archived_at is null and p.merged_into is null order by p.public_id""", String.class,
                experience.getId()));
        var foreign = named.stream().filter(p -> !tied.contains(p)).toList();
        if (!foreign.isEmpty()) {
            throw new com.isc.edrak.governance.RefusedException("REMOVES_PAIN_NOT_TIED", 422,
                    "A step says it removes " + String.join(", ", foreign) + ", which " + (foreign.size() == 1 ? "is"
                            : "are") + " not tied to " + experience.getPublicId() + ".",
                    tied.isEmpty() ? "Tie the pain to the experience first (FELT_IN, REMOVES …), then name it."
                            : "Name only pains tied to the experience: " + String.join(", ", tied) + ".",
                    "removes");
        }
    }

    /** ADR-086: where a journey's declared gaps become ISC's demand. Optional, so the assembly stands without it. */
    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.capabilitygap.CapabilityGapService> capabilityGaps;

    @org.springframework.beans.factory.annotation.Autowired
    void setCapabilityGaps(
            org.springframework.beans.factory.ObjectProvider<com.isc.edrak.capabilitygap.CapabilityGapService> capabilityGaps) {
        this.capabilityGaps = capabilityGaps;
    }

    /**
     * ADR-086: a valid journey's declared gaps are filed, once per experience and step, as ISC's demand waiting for
     * an owner; an open gap the journey no longer declares is withdrawn. A design the validator refuses files none.
     */
    private void fileCapabilityGaps(com.isc.edrak.experience.Experience experience, String assemblyPublicId,
                                    long version, AssemblyVersion saved, EalDocument parsed,
                                    EalValidator.EalValidationReport report, CallerIdentity caller) {
        var service = capabilityGaps == null ? null : capabilityGaps.getIfAvailable();
        if (service == null || !report.isValid()) {
            return;
        }
        var declared = new java.util.HashSet<>(report.capabilityGaps());
        var steps = parsed.steps().stream().filter(s -> declared.contains(s.id()))
                .map(s -> new com.isc.edrak.capabilitygap.CapabilityGapService.GapStep(s.id(), s.capability(),
                        "Step " + s.id() + " brings about " + String.join(", ", s.produces())
                                + "; nothing in ISC's register serves it."))
                .toList();
        service.fileForJourney(experience, assemblyPublicId, version, saved.getClassification(), steps, caller);
    }

    /**
     * Proposes an assembly from an EAL document.
     *
     * <p>A document that fails validation is still stored, as a proposal with
     * its findings attached. Refusing to store it would leave the author with
     * an error message and nothing to correct, and would lose the record that
     * this composition was attempted — which is exactly the memory section 12
     * asks Edrak to keep.
     */
    @Transactional
    public AssemblyVersion propose(String ealDocument, Classification classification,
                                   String ownerFunction, LocalDate effectiveFrom,
                                   CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            auditService.recordDenied(caller, ACTION_PROPOSE, OBJECT_ASSEMBLY_VERSION,
                    null, null, null,
                    Map.of("reason", "missing scope " + CallerIdentity.SCOPE_PROPOSE));
            throw new NotAuthorizedException(
                    "Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE));
        }

        var parsed = parser.parse(ealDocument);
        var experience = experienceService.require(parsed.experience());
        requireTiedPains(experience, parsed);
        var now = clock.instant();

        var assembly = assemblyRepository.findByExperienceId(experience.getId())
                .orElseGet(() -> assemblyRepository.save(new Assembly(
                        publicIdSequence.nextAssemblyPublicId(), experience.getId(),
                        caller.subject(), now)));

        var nextVersion = versionRepository.highestVersion(assembly.getId()) + 1;
        var incumbent = versionRepository
                .findByAssemblyIdAndState(assembly.getId(), LifecycleState.CONFIRMED)
                .map(AssemblyVersion::getVersion)
                .orElse(null);

        var version = new AssemblyVersion(assembly, nextVersion, ealDocument, parsed,
                classification == null ? Classification.INTERNAL : classification,
                ownerFunction, effectiveFrom, incumbent, caller.subject(), now);
        var saved = versionRepository.save(version);

        var report = revalidate(saved, parsed);
        fileCapabilityGaps(experience, assembly.getPublicId(), nextVersion, saved, parsed, report, caller);

        auditService.recordAllowed(caller, ACTION_PROPOSE, OBJECT_ASSEMBLY_VERSION,
                saved.getId(), assembly.getPublicId(), nextVersion,
                Map.of("experience", parsed.experience(),
                        "steps", parsed.steps().size(),
                        "valid", report.isValid(),
                        "errors", report.errors().size(),
                        "capabilityGaps", report.capabilityGaps().size()));
        outboxRecorder.record(EventType.ASSEMBLY_PROPOSED, OutboxRecorder.AGGREGATE_ASSEMBLY,
                assembly.getId(), assembly.getPublicId(), nextVersion,
                Map.of("experience", parsed.experience()));
        return saved;
    }

    /**
     * Confirms an assembly, after re-validating it (section 14.1).
     *
     * <p>Re-validation is the point of this method as much as the state change
     * is. The document has not moved, but the registry and the Constitution may
     * have, and section 14.1 is a statement about what holds when the
     * enterprise commits.
     */
    @Transactional
    public AssemblyVersion confirm(String reference, long version, String reason,
                                   CallerIdentity caller) {
        var candidate = requireVersion(reference, version);
        requireValidationAuthority(caller, candidate, ACTION_CONFIRM);

        var parsed = parser.parse(candidate.getEalDocument());
        var report = revalidate(candidate, parsed);
        if (!report.isValid()) {
            auditService.recordDenied(caller, ACTION_CONFIRM, OBJECT_ASSEMBLY_VERSION,
                    candidate.getId(), candidate.getAssembly().getPublicId(), version,
                    Map.of("errors", report.errors().stream().map(EalFinding::code).toList()));
            throw new InvalidAssemblyException(
                    candidate.getAssembly().getPublicId(), report.errors());
        }

        var now = clock.instant();
        var today = LocalDate.ofInstant(now, ZoneOffset.UTC);
        var publicId = candidate.getAssembly().getPublicId();

        var incumbent = versionRepository.findAndLockByAssemblyIdAndState(
                candidate.getAssembly().getId(), LifecycleState.CONFIRMED);
        incumbent.ifPresent(previous -> {
            var supersededFrom = candidate.getEffectiveFrom() == null
                    ? today
                    : candidate.getEffectiveFrom().minusDays(1);
            previous.markSuperseded(supersededFrom);
            versionRepository.saveAndFlush(previous);
            validationRepository.save(new ValidationRecord(
                    previous.getId(), OBJECT_ASSEMBLY_VERSION, ValidationDecision.SUPERSEDE,
                    "Superseded by version %d.".formatted(version),
                    caller.subject(), caller.function(), authorityService.authorityLevelOf(caller),
                    now, CorrelationId.current()));
            auditService.recordAllowed(caller, ACTION_SUPERSEDE, OBJECT_ASSEMBLY_VERSION,
                    previous.getId(), publicId, previous.getVersion(),
                    Map.of("supersededBy", version));
            outboxRecorder.record(EventType.ASSEMBLY_SUPERSEDED,
                    OutboxRecorder.AGGREGATE_ASSEMBLY, previous.getAssembly().getId(),
                    publicId, previous.getVersion(), Map.of("state", "SUPERSEDED"));
        });

        // Older proposals of the same assembly are overtaken: a person decides the latest, not each draft.
        for (var older : versionRepository.findByAssemblyIdOrderByVersionAsc(candidate.getAssembly().getId())) {
            if (older.getState() == LifecycleState.PROPOSED && older.getVersion() < version) {
                older.transitionTo(LifecycleState.REJECTED);
                older.recordDecision(caller.subject(), authorityService.authorityLevelOf(caller), now);
                validationRepository.save(new ValidationRecord(older.getId(), OBJECT_ASSEMBLY_VERSION, ValidationDecision.REJECT,
                        "Overtaken by the confirmation of version %d.".formatted(version), caller.subject(), caller.function(),
                        authorityService.authorityLevelOf(caller), now, CorrelationId.current()));
                auditService.recordAllowed(caller, ACTION_REJECT, OBJECT_ASSEMBLY_VERSION, older.getId(), publicId, older.getVersion(), Map.of("overtakenBy", version));
                outboxRecorder.record(EventType.ASSEMBLY_REJECTED, OutboxRecorder.AGGREGATE_ASSEMBLY, candidate.getAssembly().getId(), publicId, older.getVersion(), Map.of("state", "REJECTED"));
            }
        }

        candidate.transitionTo(LifecycleState.CONFIRMED);
        candidate.recordDecision(caller.subject(), authorityService.authorityLevelOf(caller), now);
        validationRepository.save(new ValidationRecord(
                candidate.getId(), OBJECT_ASSEMBLY_VERSION, ValidationDecision.APPROVE, reason,
                caller.subject(), caller.function(), authorityService.authorityLevelOf(caller),
                now, CorrelationId.current()));

        var detail = new HashMap<String, Object>();
        detail.put("reason", reason);
        detail.put("capabilityGaps", report.capabilityGaps());
        incumbent.ifPresent(previous -> detail.put("supersededVersion", previous.getVersion()));
        auditService.recordAllowed(caller, ACTION_CONFIRM, OBJECT_ASSEMBLY_VERSION,
                candidate.getId(), publicId, version, detail);
        outboxRecorder.record(EventType.ASSEMBLY_CONFIRMED, OutboxRecorder.AGGREGATE_ASSEMBLY,
                candidate.getAssembly().getId(), publicId, version,
                Map.of("state", candidate.getState().name()));
        return candidate;
    }

    @Transactional
    public AssemblyVersion reject(String reference, long version, String reason,
                                  CallerIdentity caller) {
        var candidate = requireVersion(reference, version);
        requireValidationAuthority(caller, candidate, ACTION_REJECT);

        var now = clock.instant();
        var publicId = candidate.getAssembly().getPublicId();
        candidate.transitionTo(LifecycleState.REJECTED);
        candidate.recordDecision(caller.subject(), authorityService.authorityLevelOf(caller), now);
        validationRepository.save(new ValidationRecord(
                candidate.getId(), OBJECT_ASSEMBLY_VERSION, ValidationDecision.REJECT, reason,
                caller.subject(), caller.function(), authorityService.authorityLevelOf(caller),
                now, CorrelationId.current()));
        auditService.recordAllowed(caller, ACTION_REJECT, OBJECT_ASSEMBLY_VERSION,
                candidate.getId(), publicId, version, Map.of("reason", String.valueOf(reason)));
        outboxRecorder.record(EventType.ASSEMBLY_REJECTED, OutboxRecorder.AGGREGATE_ASSEMBLY,
                candidate.getAssembly().getId(), publicId, version,
                Map.of("state", candidate.getState().name()));
        return candidate;
    }

    /**
     * ADR-093, amendment of 31 October 2026: EdrakQi takes back a journey it drafted itself, because it drafts it
     * anew. Only the system subject that proposed the version, and only while it is PROPOSED: PROPOSED → REJECTED with
     * the reason, through the path {@link #reject} takes (validation record, audit, outbox ASSEMBLY_REJECTED), as the
     * system's withdrawal of a moved suggestion does. A version a person proposed or decided is never touched; empty,
     * and nothing written, when the version is no longer PROPOSED.
     */
    @Transactional
    public java.util.Optional<AssemblyVersion> withdrawOwnDraft(String reference, long version, String reason,
                                                                CallerIdentity caller) {
        var candidate = requireVersion(reference, version);
        if (caller.actorType() != com.isc.edrak.security.ActorType.SYSTEM
                || !caller.subject().equals(candidate.getCreatedBy())) {
            auditService.recordDenied(caller, ACTION_REJECT, OBJECT_ASSEMBLY_VERSION, candidate.getId(), reference,
                    version, Map.of("reason", "only the system that drafted it takes back its own draft"));
            throw new NotAuthorizedException("Only the system that drafted a journey takes it back.");
        }
        if (candidate.getState() != LifecycleState.PROPOSED) {
            return java.util.Optional.empty();
        }
        var now = clock.instant();
        var level = authorityService.authorityLevelOf(caller);
        var publicId = candidate.getAssembly().getPublicId();
        candidate.transitionTo(LifecycleState.REJECTED);
        candidate.recordDecision(caller.subject(), level, now);
        validationRepository.save(new ValidationRecord(candidate.getId(), OBJECT_ASSEMBLY_VERSION,
                ValidationDecision.REJECT, reason, caller.subject(), caller.function(), level, now,
                CorrelationId.current()));
        auditService.recordAllowed(caller, ACTION_REJECT, OBJECT_ASSEMBLY_VERSION, candidate.getId(), publicId,
                version, Map.of("reason", String.valueOf(reason), "withdrawnBy", caller.subject()));
        outboxRecorder.record(EventType.ASSEMBLY_REJECTED, OutboxRecorder.AGGREGATE_ASSEMBLY,
                candidate.getAssembly().getId(), publicId, version, Map.of("state", candidate.getState().name()));
        return java.util.Optional.of(candidate);
    }

    /**
     * The experience code an assembly composes for.
     *
     * <p>Read from the document's first line rather than joined from the
     * experience table: section 6.1 makes the EAL canonical, and this is the
     * one place the code appears in it.
     */
    @Transactional(readOnly = true)
    public String experienceCodeOf(AssemblyVersion version) {
        return parser.parse(version.getEalDocument()).experience();
    }

    /** Validates without changing anything — a dry run before proposing. */
    @Transactional(readOnly = true)
    public EalValidator.EalValidationReport dryRun(String ealDocument) {
        return validator.validate(parser.parse(ealDocument));
    }

    @Transactional(readOnly = true)
    public Assembly require(String reference) {
        return assemblyRepository.findByPublicId(reference)
                .or(() -> assemblyRepository.findByExperienceId(
                        experienceService.require(reference).getId()))
                .orElseThrow(() -> new AssemblyNotFoundException(reference));
    }

    /**
     * The confirmed assembly, or empty when there is none.
     *
     * <p>Exists so a caller does not have to catch its way to that answer. A
     * repository method that throws inside a shared transaction marks it
     * rollback-only, and catching the exception does not undo that — the
     * caller's own writes are lost at commit, which is a failure that shows up
     * far from its cause.
     */
    @Transactional(readOnly = true)
    public java.util.Optional<AssemblyVersion> findConfirmed(String reference) {
        return assemblyRepository.findByPublicId(reference)
                .or(() -> experienceRepository.findByCode(reference)
                        .or(() -> experienceRepository.findByPublicId(reference))
                        .flatMap(experience -> assemblyRepository
                                .findByExperienceId(experience.getId())))
                .flatMap(assembly -> versionRepository
                        .findByAssemblyIdAndState(assembly.getId(), LifecycleState.CONFIRMED));
    }

    /**
     * The design as it currently stands: the confirmed one, or the latest
     * proposal when nobody has confirmed anything yet.
     *
     * <p>For advice rather than judgement. A governed critique speaks about
     * what the enterprise has settled, so it reads the confirmed assembly and
     * nothing else. But the Constitution is meant to shape a design while it is
     * being drawn, and a design being drawn is a proposal — so something has to
     * be able to look at one.
     */
    @Transactional(readOnly = true)
    public java.util.Optional<AssemblyVersion> findConfirmedOrProposed(String reference) {
        return findConfirmed(reference).or(() -> assemblyRepository.findByPublicId(reference)
                .or(() -> experienceRepository.findByCode(reference)
                        .or(() -> experienceRepository.findByPublicId(reference))
                        .flatMap(experience -> assemblyRepository.findByExperienceId(experience.getId())))
                .flatMap(assembly -> versionRepository
                        .findByAssemblyIdOrderByVersionAsc(assembly.getId()).stream()
                        .filter(version -> version.getState() == LifecycleState.PROPOSED)
                        .reduce((first, second) -> second)));
    }

    @Transactional(readOnly = true)
    public AssemblyVersion requireConfirmed(String reference) {
        var assembly = require(reference);
        // Same refusal as an assembly that was never created, for the reason
        // ExperienceRecallService#visible gives: two different wordings let a
        // caller probe identifiers and learn which ones exist without being
        // permitted to read any of them.
        return versionRepository
                .findByAssemblyIdAndState(assembly.getId(), LifecycleState.CONFIRMED)
                .orElseThrow(() -> new AssemblyNotFoundException(reference));
    }

    @Transactional(readOnly = true)
    public AssemblyVersion requireVersion(String reference, long version) {
        var assembly = require(reference);
        return versionRepository
                .findWithDerivedByAssemblyIdAndVersion(assembly.getId(), version)
                .orElseThrow(() -> new AssemblyNotFoundException(reference, version));
    }

    @Transactional(readOnly = true)
    public List<AssemblyVersion> history(String reference) {
        return versionRepository.findByAssemblyIdOrderByVersionAsc(require(reference).getId());
    }

    /**
     * Re-derives the nodes and edges from the document and records the findings.
     *
     * <p>The derivation is replaced wholesale rather than patched. Section 6.1
     * makes the EAL canonical, so the rows exist only to reflect it; reconciling
     * them incrementally would create a way for them to disagree with the
     * document they came from.
     */
    private EalValidator.EalValidationReport revalidate(AssemblyVersion version,
                                                        EalDocument parsed) {
        var report = validator.validate(parsed);

        // The old derivation goes first, and its deletion is flushed before the
        // new rows are built. Orphan removal runs its deletes after the inserts
        // within one flush, so a re-derivation of an unchanged document would
        // collide with itself on (assembly_version_id, node_key).
        version.clearDerived();
        versionRepository.saveAndFlush(version);

        var nodes = new ArrayList<AssemblyNode>();
        var ordinal = 0;
        for (var step : parsed.steps()) {
            nodes.add(new AssemblyNode(version, step, ordinal++,
                    report.resolvedCapabilities().get(step.id())));
        }
        var edges = new ArrayList<AssemblyEdge>();
        for (var edge : report.edges()) {
            edges.add(new AssemblyEdge(version, edge.from(), edge.to(), edge.outcome()));
        }
        version.replaceDerived(nodes, edges);
        version.recordValidation(reportAsMap(report), report.isValid());
        return report;
    }

    private static Map<String, Object> reportAsMap(EalValidator.EalValidationReport report) {
        var findings = new ArrayList<Map<String, Object>>();
        for (var finding : report.findings()) {
            var entry = new LinkedHashMap<String, Object>();
            entry.put("severity", finding.severity());
            entry.put("code", finding.code());
            entry.put("step", finding.step());
            entry.put("message", finding.message());
            findings.add(entry);
        }
        var map = new LinkedHashMap<String, Object>();
        map.put("valid", report.isValid());
        map.put("findings", findings);
        map.put("capabilityGaps", report.capabilityGaps());
        return map;
    }

    private void requireValidationAuthority(CallerIdentity caller, AssemblyVersion version,
                                            String action) {
        // An assembly inherits the domains of the experience it composes: it is
        // a statement about how that experience is delivered, so the function
        // that owns the experience is the one that may commit to it.
        var domains = experienceDomains(version);
        if (authorityService.canValidate(caller, domains)) {
            return;
        }
        auditService.recordDenied(caller, action, OBJECT_ASSEMBLY_VERSION,
                version.getId(), version.getAssembly().getPublicId(), version.getVersion(),
                Map.of("function", String.valueOf(caller.function()), "domains", domains));
        if (caller.isAgent()) {
            throw new NotAuthorizedException(
                    "Agent callers may propose assemblies but never confirm them "
                            + "(agent-write-mode is PROPOSE_ONLY).");
        }
        throw new NotAuthorizedException(
                "Function %s holds no validation authority over domains %s."
                        .formatted(caller.function(), domains));
    }

    private List<String> experienceDomains(AssemblyVersion version) {
        return experienceService.domainsOf(version.getAssembly().getExperienceId());
    }
}
