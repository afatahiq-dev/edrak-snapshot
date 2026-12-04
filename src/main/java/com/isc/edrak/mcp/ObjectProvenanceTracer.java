package com.isc.edrak.mcp;

import com.isc.edrak.assembly.AssemblyNotFoundException;
import com.isc.edrak.assembly.AssemblyRepository;
import com.isc.edrak.assembly.AssemblyVersionRepository;
import com.isc.edrak.common.Classification;
import com.isc.edrak.common.PublicIds;
import com.isc.edrak.constitution.ConstitutionPrincipleRepository;
import com.isc.edrak.constitution.ConstitutionVersionRepository;
import com.isc.edrak.constitution.PrincipleNotFoundException;
import com.isc.edrak.decision.DecisionNotFoundException;
import com.isc.edrak.decision.DecisionRecordRepository;
import com.isc.edrak.experience.ExperienceNotFoundException;
import com.isc.edrak.experience.ExperienceRepository;
import com.isc.edrak.experience.ExperienceVersionRepository;
import com.isc.edrak.governance.AuditEvent;
import com.isc.edrak.governance.AuditEventRepository;
import com.isc.edrak.governance.AuditOutcome;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.ValidationRecordRepository;
import com.isc.edrak.knowledge.KnowledgeNotFoundException;
import com.isc.edrak.knowledge.KnowledgeQueryService;
import com.isc.edrak.knowledge.KnowledgeVersion;
import com.isc.edrak.learning.LearningNotFoundException;
import com.isc.edrak.learning.LearningRepository;
import com.isc.edrak.learning.LearningVersionRepository;
import com.isc.edrak.pattern.ExperiencePatternRepository;
import com.isc.edrak.pattern.ExperiencePatternVersionRepository;
import com.isc.edrak.pattern.PatternNotFoundException;
import com.isc.edrak.persona.PersonaNotFoundException;
import com.isc.edrak.persona.PersonaRepository;
import com.isc.edrak.persona.PersonaVersionRepository;
import com.isc.edrak.provenance.CitationService;
import com.isc.edrak.provenance.ObjectSourceRef;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.source.SourceFragment;
import com.isc.edrak.source.SourceKind;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * One provenance contract for every governed object (ADR-036, amendment 6).
 *
 * <p>{@code trace_provenance} answered "why does Edrak believe this?" for
 * knowledge only; a conversational proposal is an experience, a decision or a
 * learning as often as it is knowledge, so the answer has to take the same
 * shape whatever the object is: the object and its version, its lifecycle and
 * authority, the event that created it and who caused it, the evidence it
 * cites — a document span or a statement of a sealed conversation — the
 * governed objects it refers to, and the validation chain. An object nothing
 * evidences says so in words rather than with an empty list, because "no
 * provenance evidence" is a finding a validator acts on, not a blank.
 *
 * <p>Evidence is read here and nowhere in recall: a statement reaches an
 * agent only through the object that cites it (amendment 6). The speaker is
 * exposed as a function; the accountable principal behind that function is
 * returned only to a validator cleared to RESTRICTED (amendment 3).
 */
@Service
public class ObjectProvenanceTracer {

    static final String NO_EVIDENCE = "no provenance evidence";

    /**
     * Why a cited quote is not bound to a statement, when nothing judged it.
     * Derived rather than stored: the stored column is the condemnation marker,
     * and a seal no longer writes one.
     */
    static final String PENDING_REASON =
            "No sealed transcript has been shown to contain this quote. Seal the conversation it "
                    + "was spoken in and it binds; until then it is pending, and every confirmation "
                    + "refuses it.";

    private final KnowledgeQueryService knowledge;
    private final CitationService citations;
    private final ExperienceRepository experiences;
    private final ExperienceVersionRepository experienceVersions;
    private final DecisionRecordRepository decisions;
    private final LearningRepository learnings;
    private final LearningVersionRepository learningVersions;
    private final ExperiencePatternRepository patterns;
    private final ExperiencePatternVersionRepository patternVersions;
    private final AssemblyRepository assemblies;
    private final AssemblyVersionRepository assemblyVersions;
    private final ConstitutionPrincipleRepository principles;
    private final ConstitutionVersionRepository principleVersions;
    private final PersonaRepository personas;
    private final PersonaVersionRepository personaVersions;
    private final ValidationRecordRepository validations;
    private final AuditEventRepository audit;
    private final com.isc.edrak.graph.RelationshipService relationships;

    public ObjectProvenanceTracer(KnowledgeQueryService knowledge,
                                  CitationService citations,
                                  ExperienceRepository experiences,
                                  ExperienceVersionRepository experienceVersions,
                                  DecisionRecordRepository decisions,
                                  LearningRepository learnings,
                                  LearningVersionRepository learningVersions,
                                  ExperiencePatternRepository patterns,
                                  ExperiencePatternVersionRepository patternVersions,
                                  AssemblyRepository assemblies,
                                  AssemblyVersionRepository assemblyVersions,
                                  ConstitutionPrincipleRepository principles,
                                  ConstitutionVersionRepository principleVersions,
                                  PersonaRepository personas,
                                  PersonaVersionRepository personaVersions,
                                  ValidationRecordRepository validations,
                                  AuditEventRepository audit,
                                  com.isc.edrak.graph.RelationshipService relationships) {
        this.relationships = relationships;
        this.knowledge = knowledge;
        this.citations = citations;
        this.experiences = experiences;
        this.experienceVersions = experienceVersions;
        this.decisions = decisions;
        this.learnings = learnings;
        this.learningVersions = learningVersions;
        this.patterns = patterns;
        this.patternVersions = patternVersions;
        this.assemblies = assemblies;
        this.assemblyVersions = assemblyVersions;
        this.principles = principles;
        this.principleVersions = principleVersions;
        this.personas = personas;
        this.personaVersions = personaVersions;
        this.validations = validations;
        this.audit = audit;
    }

    /** The resolved object, in the few terms the trace needs from every type. */
    record Resolved(String objectType, String auditObjectType, String citationObjectType,
                    UUID versionId, UUID canonicalId, String publicId, Long version,
                    LifecycleState state, Classification classification,
                    Integer authorityLevel, String ownerFunction, String contentHash,
                    boolean contentIntact, LocalDate effectiveFrom, LocalDate effectiveTo,
                    String createdBy, Instant createdAt,
                    List<McpToolService.ObjectReference> references,
                    List<SourceFragment> attachedEvidence) {
    }

    @Transactional(readOnly = true)
    public McpToolService.ProvenanceTrace trace(String publicId, Long version, CallerIdentity caller,
                                                String correlationId) {
        var resolved = resolve(publicId, version, caller);

        var validationChain = validations
                .findByCanonicalObjectIdAndObjectTypeOrderByDecidedAtAsc(
                        resolved.versionId(), resolved.auditObjectType()).stream()
                .map(record -> new McpToolService.ValidationStep(
                        record.getDecision().name(),
                        record.getDecidedBy(),
                        record.getDecidedByFunction(),
                        record.getDecidedAuthority(),
                        record.getDecidedAt() == null ? null : record.getDecidedAt().toString(),
                        record.getReason()))
                .toList();

        var evidence = new ArrayList<McpToolService.EvidenceSpan>();
        // Evidence attached at creation (documents, through the knowledge
        // command) and evidence cited afterwards (ADR-036) are one list to the
        // reader; a fragment reached both ways appears once.
        var seen = new java.util.HashSet<UUID>();
        for (var fragment : resolved.attachedEvidence()) {
            if (seen.add(fragment.getId())) {
                evidence.add(span(fragment, null, null, true, null, caller));
            }
        }
        for (var citation : citations.citationsOf(resolved.citationObjectType(), resolved.versionId())) {
            var fragment = citation.getFragment();
            if (fragment != null && !seen.add(fragment.getId())) {
                continue;
            }
            evidence.add(span(fragment, citation.getQuote(), citation.getAssertion(),
                    citation.isResolved(), citation.getUnresolvedReason(), caller));
        }

        // Confirmed relationships are memory too (ADR-037): the objects this
        // one governs, requires, relates to or is governed by, with the reason.
        // Only those whose far end the caller may also read: the reader was
        // cleared for this object, not for everything it touches.
        var references = new ArrayList<>(resolved.references());
        for (var r : relationships.confirmedOf(resolved.canonicalId(), caller)) {
            var outgoing = r.getSourceObjectId().equals(resolved.canonicalId());
            var other = outgoing
                    ? relationships.publicIdOf(r.getTargetObjectType(), r.getTargetObjectId())
                    : relationships.publicIdOf(r.getSourceObjectType(), r.getSourceObjectId());
            references.add(new McpToolService.ObjectReference(
                    (outgoing ? "" : "inverse ") + r.getRelationshipType().name() + " " + r.getPublicId()
                            + (r.getRationale() == null ? "" : " — " + r.getRationale()),
                    other, null));
        }

        return new McpToolService.ProvenanceTrace(
                resolved.objectType(),
                resolved.canonicalId().toString(),
                resolved.publicId(),
                resolved.version(),
                resolved.state().name(),
                resolved.authorityLevel(),
                resolved.ownerFunction(),
                resolved.contentHash(),
                resolved.contentIntact(),
                resolved.effectiveFrom() == null ? null : resolved.effectiveFrom().toString(),
                resolved.effectiveTo() == null ? null : resolved.effectiveTo().toString(),
                origin(resolved),
                validationChain,
                List.copyOf(evidence),
                evidence.isEmpty() ? NO_EVIDENCE : null,
                List.copyOf(references),
                correlationId);
    }

    Resolved resolve(String publicId, Long version, CallerIdentity caller) {
        var prefix = publicId == null || publicId.indexOf('-') < 0
                ? "" : publicId.substring(0, publicId.indexOf('-'));
        var resolved = switch (prefix) {
            case PublicIds.KNOWLEDGE_PREFIX -> knowledge(publicId, version, caller);
            case PublicIds.EXPERIENCE_PREFIX -> experience(publicId, version, caller);
            case PublicIds.DECISION_PREFIX -> decision(publicId, caller);
            case PublicIds.LEARNING_PREFIX -> learning(publicId, version, caller);
            case PublicIds.PATTERN_PREFIX -> pattern(publicId, version, caller);
            case PublicIds.ASSEMBLY_PREFIX -> assembly(publicId, version, caller);
            case PublicIds.PRINCIPLE_PREFIX -> principle(publicId, version, caller);
            case PublicIds.PERSONA_PREFIX -> persona(publicId, version, caller);
            default -> throw new IllegalArgumentException(
                    "'" + publicId + "' is not a governed object id. trace_provenance resolves "
                            + "KN, EXP, DEC, LRN, PAT, ASM, PRN and PSN ids.");
        };
        // Section 17, the same refusal for every type: a caller not cleared for
        // the object learns nothing from the trace, and a proposal is visible
        // only to those who take part in proposing and validating.
        if (!caller.mayRead(resolved.classification())) {
            throw new NotAuthorizedException("Caller is not cleared to read this object.");
        }
        if (resolved.state() == LifecycleState.PROPOSED && !caller.mayReadProposals()) {
            throw new NotAuthorizedException("Caller is not entitled to read proposals.");
        }
        return resolved;
    }

    private Resolved knowledge(String publicId, Long version, CallerIdentity caller) {
        KnowledgeVersion found;
        if (version != null) {
            found = knowledge.exactVersion(publicId, version, caller);
        } else {
            try {
                found = knowledge.currentConfirmed(publicId, caller);
            } catch (KnowledgeNotFoundException noConfirmed) {
                // A proposal has provenance too — that is when it matters
                // most — so a reader entitled to proposals gets the latest.
                if (!caller.mayReadProposals()) {
                    throw noConfirmed;
                }
                var history = knowledge.history(publicId, caller);
                if (history.isEmpty()) {
                    throw noConfirmed;
                }
                found = history.getLast();
            }
        }
        var references = new ArrayList<McpToolService.ObjectReference>();
        found.getDomainCodes().forEach(domain -> references.add(reference("DOMAIN", domain, null)));
        return new Resolved("KNOWLEDGE", AuditService.OBJECT_KNOWLEDGE_VERSION,
                ObjectSourceRef.KNOWLEDGE_VERSION,
                found.getId(), found.getEntry().getId(), found.getEntry().getPublicId(),
                found.getVersion(), found.getState(), found.getClassification(),
                found.getAuthorityLevel(), found.getOwnerFunction(), found.getContentHash(),
                found.hasIntactContent(), found.getEffectiveFrom(), found.getEffectiveTo(),
                found.getCreatedBy(), found.getCreatedAt(), List.copyOf(references),
                found.getSourceRefs().stream()
                        .sorted(Comparator.comparing(SourceFragment::getLocator))
                        .toList());
    }

    private Resolved experience(String publicId, Long version, CallerIdentity caller) {
        var root = experiences.findByPublicId(publicId)
                .orElseThrow(() -> new ExperienceNotFoundException(publicId));
        var found = pick(version, caller,
                v -> experienceVersions.findByExperienceIdAndVersion(root.getId(), v),
                () -> experienceVersions.findByExperienceIdAndState(root.getId(), LifecycleState.CONFIRMED),
                () -> experienceVersions.findByExperienceIdOrderByVersionAsc(root.getId()).stream()
                        .max(Comparator.comparingLong(v -> v.getVersion())),
                () -> version == null ? new ExperienceNotFoundException(publicId)
                        : new ExperienceNotFoundException(publicId, version));
        var references = new ArrayList<McpToolService.ObjectReference>();
        found.getKnowledgeRefs().forEach(id -> references.add(reference("KNOWLEDGE", id, null)));
        found.getPatternCodes().forEach(code -> references.add(reference("PATTERN", code, null)));
        found.getPersonaCodes().forEach(code -> references.add(reference("PERSONA", code, null)));
        found.getPrincipleCodes().forEach(code -> references.add(reference("PRINCIPLE", code, null)));
        found.getCapabilityRefs().forEach(id -> references.add(reference("CAPABILITY", id, null)));
        found.getDomainCodes().forEach(code -> references.add(reference("DOMAIN", code, null)));
        return new Resolved("EXPERIENCE", AuditService.OBJECT_EXPERIENCE_VERSION,
                ObjectSourceRef.EXPERIENCE_VERSION,
                found.getId(), root.getId(), root.getPublicId(), found.getVersion(),
                found.getState(), found.getClassification(), found.getAuthorityLevel(),
                found.getOwnerFunction(), found.getContentHash(), found.hasIntactContent(),
                found.getEffectiveFrom(), found.getEffectiveTo(),
                found.getCreatedBy(), found.getCreatedAt(), List.copyOf(references), List.of());
    }

    private Resolved decision(String publicId, CallerIdentity caller) {
        var found = decisions.findByPublicId(publicId)
                .orElseThrow(() -> new DecisionNotFoundException(publicId));
        var references = new ArrayList<McpToolService.ObjectReference>();
        if (found.getExperienceId() != null) {
            experiences.findById(found.getExperienceId()).ifPresent(experience ->
                    references.add(reference("EXPERIENCE", experience.getPublicId(), null)));
        }
        found.getKnowledgeRefs().forEach(id -> references.add(reference("KNOWLEDGE", id, null)));
        found.getDomainCodes().forEach(code -> references.add(reference("DOMAIN", code, null)));
        return new Resolved("DECISION", AuditService.OBJECT_DECISION_RECORD,
                ObjectSourceRef.DECISION,
                found.getId(), found.getId(), found.getPublicId(), null,
                found.getState(), found.getClassification(), found.getAuthorityLevel(),
                found.getOwnerFunction(), found.getContentHash(), found.hasIntactContent(),
                found.getDecidedOn(), null,
                found.getCreatedBy(), found.getCreatedAt(), List.copyOf(references), List.of());
    }

    private Resolved learning(String publicId, Long version, CallerIdentity caller) {
        var root = learnings.findByPublicId(publicId)
                .orElseThrow(() -> new LearningNotFoundException(publicId));
        var found = pick(version, caller,
                v -> learningVersions.findByLearningIdAndVersion(root.getId(), v),
                () -> learningVersions.findByLearningIdAndState(root.getId(), LifecycleState.CONFIRMED),
                () -> learningVersions.findByState(LifecycleState.PROPOSED).stream()
                        .filter(v -> v.getLearning().getId().equals(root.getId()))
                        .max(Comparator.comparingLong(v -> v.getVersion())),
                () -> version == null ? new LearningNotFoundException(publicId)
                        : new LearningNotFoundException(publicId, version));
        var references = new ArrayList<McpToolService.ObjectReference>();
        experiences.findById(root.getExperienceId()).ifPresent(experience ->
                references.add(reference("EXPERIENCE", experience.getPublicId(),
                        found.getExperienceVersion())));
        found.getEvidence().forEach(episode ->
                references.add(reference("EPISODE", episode.getPublicId(), null)));
        found.getDomainCodes().forEach(code -> references.add(reference("DOMAIN", code, null)));
        return new Resolved("LEARNING", "LEARNING_VERSION", ObjectSourceRef.LEARNING_VERSION,
                found.getId(), root.getId(), root.getPublicId(), found.getVersion(),
                found.getState(), found.getClassification(), found.getAuthorityLevel(),
                found.getOwnerFunction(), found.getContentHash(), found.hasIntactContent(),
                found.getEffectiveFrom(), found.getEffectiveTo(),
                found.getCreatedBy(), found.getCreatedAt(), List.copyOf(references), List.of());
    }

    private Resolved pattern(String publicId, Long version, CallerIdentity caller) {
        var root = patterns.findByPublicId(publicId)
                .orElseThrow(() -> new PatternNotFoundException(publicId));
        var found = pick(version, caller,
                v -> patternVersions.findByPatternIdAndVersion(root.getId(), v),
                () -> patternVersions.findByPatternIdAndState(root.getId(), LifecycleState.CONFIRMED),
                () -> patternVersions.findByState(LifecycleState.PROPOSED).stream()
                        .filter(v -> v.getPattern().getId().equals(root.getId()))
                        .max(Comparator.comparingLong(v -> v.getVersion())),
                () -> new PatternNotFoundException(publicId));
        var references = new ArrayList<McpToolService.ObjectReference>();
        found.getCapabilityRefs().forEach(id -> references.add(reference("CAPABILITY", id, null)));
        found.getPrincipleCodes().forEach(code -> references.add(reference("PRINCIPLE", code, null)));
        found.getDomainCodes().forEach(code -> references.add(reference("DOMAIN", code, null)));
        return new Resolved("PATTERN", AuditService.OBJECT_PATTERN_VERSION, "PATTERN_VERSION",
                found.getId(), root.getId(), root.getPublicId(), found.getVersion(),
                found.getState(), found.getClassification(), found.getAuthorityLevel(),
                found.getOwnerFunction(), found.getContentHash(), found.hasIntactContent(),
                found.getEffectiveFrom(), found.getEffectiveTo(),
                found.getCreatedBy(), found.getCreatedAt(), List.copyOf(references), List.of());
    }

    private Resolved assembly(String publicId, Long version, CallerIdentity caller) {
        var root = assemblies.findByPublicId(publicId)
                .orElseThrow(() -> new AssemblyNotFoundException(publicId));
        var found = pick(version, caller,
                v -> assemblyVersions.findByAssemblyIdAndVersion(root.getId(), v),
                () -> assemblyVersions.findByAssemblyIdAndState(root.getId(), LifecycleState.CONFIRMED),
                () -> assemblyVersions.findByAssemblyIdOrderByVersionAsc(root.getId()).stream()
                        .max(Comparator.comparingLong(v -> v.getVersion())),
                () -> version == null ? new AssemblyNotFoundException(publicId)
                        : new AssemblyNotFoundException(publicId, version));
        var references = new ArrayList<McpToolService.ObjectReference>();
        experiences.findById(root.getExperienceId()).ifPresent(experience ->
                references.add(reference("EXPERIENCE", experience.getPublicId(),
                        found.getExperienceVersion())));
        found.getPrincipleCodes().forEach(code -> references.add(reference("PRINCIPLE", code, null)));
        return new Resolved("ASSEMBLY", "ASSEMBLY_VERSION", "ASSEMBLY_VERSION",
                found.getId(), root.getId(), root.getPublicId(), found.getVersion(),
                found.getState(), found.getClassification(), found.getAuthorityLevel(),
                found.getOwnerFunction(), found.getContentHash(), found.hasIntactContent(),
                found.getEffectiveFrom(), found.getEffectiveTo(),
                found.getCreatedBy(), found.getCreatedAt(), List.copyOf(references), List.of());
    }

    private Resolved principle(String publicId, Long version, CallerIdentity caller) {
        var root = principles.findByPublicId(publicId)
                .orElseThrow(() -> new PrincipleNotFoundException(publicId));
        var found = pick(version, caller,
                v -> principleVersions.findByPrincipleIdAndVersion(root.getId(), v),
                () -> principleVersions.findByPrincipleIdAndState(root.getId(), LifecycleState.CONFIRMED),
                () -> principleVersions.findByState(LifecycleState.PROPOSED).stream()
                        .filter(v -> v.getPrinciple().getId().equals(root.getId()))
                        .max(Comparator.comparingLong(v -> v.getVersion())),
                () -> new PrincipleNotFoundException(publicId));
        return new Resolved("PRINCIPLE", AuditService.OBJECT_PRINCIPLE_VERSION, "PRINCIPLE_VERSION",
                found.getId(), root.getId(), root.getPublicId(), found.getVersion(),
                found.getState(), found.getClassification(), found.getAuthorityLevel(),
                found.getOwnerFunction(), found.getContentHash(), found.hasIntactContent(),
                found.getEffectiveFrom(), found.getEffectiveTo(),
                found.getCreatedBy(), found.getCreatedAt(), List.of(), List.of());
    }

    private Resolved persona(String publicId, Long version, CallerIdentity caller) {
        var root = personas.findByPublicId(publicId)
                .orElseThrow(() -> new PersonaNotFoundException(publicId));
        var found = pick(version, caller,
                v -> personaVersions.findByPersonaIdAndVersion(root.getId(), v),
                () -> personaVersions.findByPersonaIdAndState(root.getId(), LifecycleState.CONFIRMED),
                () -> personaVersions.findByPersonaIdOrderByVersionDesc(root.getId()).stream().findFirst(),
                () -> version == null ? new PersonaNotFoundException(publicId)
                        : new PersonaNotFoundException(publicId, version));
        var references = new ArrayList<McpToolService.ObjectReference>();
        found.getDomainCodes().forEach(code -> references.add(reference("DOMAIN", code, null)));
        return new Resolved("PERSONA", AuditService.OBJECT_PERSONA_VERSION, "PERSONA_VERSION",
                found.getId(), root.getId(), root.getPublicId(), found.getVersion(),
                found.getState(), found.getClassification(), found.getAuthorityLevel(),
                found.getOwnerFunction(), found.getContentHash(), found.hasIntactContent(),
                found.getEffectiveFrom(), found.getEffectiveTo(),
                found.getCreatedBy(), found.getCreatedAt(), List.copyOf(references), List.of());
    }

    /**
     * Which version the trace is about: the one asked for; otherwise the
     * confirmed one; otherwise, for a caller entitled to proposals, the latest
     * — a proposal's provenance is what a validator reads before deciding.
     */
    private <V> V pick(Long version, CallerIdentity caller,
                       Function<Long, Optional<V>> exact,
                       java.util.function.Supplier<Optional<V>> confirmed,
                       java.util.function.Supplier<Optional<V>> latest,
                       java.util.function.Supplier<RuntimeException> notFound) {
        if (version != null) {
            return exact.apply(version).orElseThrow(notFound);
        }
        var current = confirmed.get();
        if (current.isPresent()) {
            return current.get();
        }
        if (caller.mayReadProposals()) {
            return latest.get().orElseThrow(notFound);
        }
        throw notFound.get();
    }

    /**
     * The event that brought the version into being, from the audit trail:
     * who proposed or recorded it, as what kind of actor, and when. The
     * accountable principal is in the audit plane by design; the trace repeats
     * only the actor and function the object itself already carries.
     */
    private McpToolService.Origin origin(Resolved resolved) {
        var created = audit.findByObjectIdAndObjectTypeOrderByOccurredAtAsc(
                        resolved.versionId(), resolved.auditObjectType()).stream()
                .filter(event -> event.getOutcome() == AuditOutcome.ALLOWED)
                .filter(event -> event.getAction().endsWith("_PROPOSED")
                        || event.getAction().endsWith("_RECORDED"))
                .findFirst();
        return created
                .map(event -> new McpToolService.Origin(
                        event.getAction(),
                        event.getActor(),
                        event.getActorType() == null ? null : event.getActorType().name(),
                        event.getAgentId(),
                        resolved.ownerFunction(),
                        event.getOccurredAt().toString(),
                        event.getCorrelationId()))
                .orElseGet(() -> new McpToolService.Origin(
                        null, resolved.createdBy(), null, null, resolved.ownerFunction(),
                        resolved.createdAt() == null ? null : resolved.createdAt().toString(),
                        null));
    }

    private McpToolService.EvidenceSpan span(SourceFragment fragment, String quote, String assertion,
                                             boolean resolved, String unresolvedReason,
                                             CallerIdentity caller) {
        if (fragment == null) {
            // A quote nobody has yet been shown to have said: cited, pending
            // or unresolved, and visible as such to the reader.
            //
            // The stored reason is the condemnation marker — a row that has one
            // is skipped by every later seal — and a seal no longer writes it.
            // So for a pending quote the column is empty, and saying nothing
            // here would leave a validator reading "unresolved" with no account
            // of why. The account is the same for all of them and does not need
            // storing: no sealed transcript has been shown to contain it yet.
            return new McpToolService.EvidenceSpan(
                    null, null, null, null, null, null, null, null, null,
                    null, null, null, null, null, null,
                    quote, assertion, false, unresolvedReason == null ? PENDING_REASON : unresolvedReason);
        }
        var artifact = fragment.getArtifact();
        // The reader was cleared for the object; the evidence beneath it is a
        // different object with its own clearance. A knowledge statement
        // distilled from a business's conversation may be INTERNAL while the
        // conversation it came from is not, and returning the excerpt on the
        // strength of the distillate's clearance is exactly the step
        // Architecture forbade on 1 October: access to a distillate never
        // implies access to its source evidence.
        //
        // The linkage survives — that evidence exists, and what kind it is —
        // because a reader is entitled to know an experience rests on
        // something. What it rests on, in whose words, from which business,
        // is the source's to grant.
        if (!caller.mayRead(artifact.getClassification())) {
            return new McpToolService.EvidenceSpan(
                    null, null, null, null, null, null, null, null,
                    artifact.getKind() == null ? SourceKind.DOCUMENT.name() : artifact.getKind().name(),
                    null, null, null, null, null, null,
                    null, assertion, resolved, unresolvedReason,
                    "This rests on evidence you are not cleared to read. Its existence is provenance; "
                            + "its content is the source's to grant.");
        }
        var conversation = artifact.getKind() == SourceKind.CONVERSATION;
        // Amendment 3: the person behind the function stays in the restricted
        // plane. A validator cleared to RESTRICTED sees who is accountable;
        // everyone else sees the function, which is what institutional memory
        // holds.
        var mayNamePrincipal = caller.hasScope(CallerIdentity.SCOPE_VALIDATE)
                && caller.mayRead(Classification.RESTRICTED);
        return new McpToolService.EvidenceSpan(
                artifact.getPublicId(),
                artifact.getSha256(),
                artifact.getObjectUri(),
                fragment.getLocatorType().name(),
                fragment.getLocator(),
                fragment.getExcerpt(),
                fragment.getExtractionMethod(),
                fragment.getExtractionVersion(),
                artifact.getKind() == null ? SourceKind.DOCUMENT.name() : artifact.getKind().name(),
                conversation ? artifact.getSessionId() : null,
                conversation ? fragment.getSequence() : null,
                conversation ? fragment.getSpeakerFunction() : null,
                conversation && mayNamePrincipal ? fragment.getSpeakerPrincipalRef() : null,
                conversation && fragment.getSpokenAt() != null ? fragment.getSpokenAt().toString() : null,
                conversation ? artifact.getProtocolVersion() : null,
                quote, assertion, resolved, unresolvedReason, null,
                // Whose account the words are. A statement an agent relayed is
                // that agent's report of what a person said, and a reader
                // weighing the citation must be able to tell it from the
                // person's own words (component audit 2026-10-10, §6).
                conversation ? fragment.testimony() : null,
                conversation ? fragment.getRelayedBy() : null);
    }

    private static McpToolService.ObjectReference reference(String type, String id, Long version) {
        return new McpToolService.ObjectReference(type, id, version);
    }

    /** Package view of what a trace read, for the read audit. */
    static Map<String, Object> auditDetail(String tool, McpToolService.ProvenanceTrace trace) {
        return Map.of("tool", tool, "objectType", trace.objectType(),
                "evidenceSpans", trace.evidence().size());
    }
}
