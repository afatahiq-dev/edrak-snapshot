package com.isc.edrak.assembly;

import com.isc.edrak.constitution.ConstitutionService;
import com.isc.edrak.decision.DecisionService;
import com.isc.edrak.experience.ExperienceRecallService;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.ValidationRecordRepository;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Why is the experience assembled this way? (Section 22, M8: "exact previous
 * assembly retrievable and explainable".)
 *
 * <p>Retrievable is the easy half. Explainable is the one that matters, and it
 * is the reason this is a service rather than a getter: an agent looking at a
 * composition needs to know not only what the steps are but why they are in
 * that order, what each one contributes, which of them rest on capabilities
 * nobody has built, which principles the composition claims to honour, what the
 * validator objected to, who committed to it, and what alternatives were
 * already refused.
 *
 * <p>Without that, an agent reading a four-step assembly will helpfully propose
 * removing the step it cannot see a reason for — and the reason is usually a
 * decision someone took deliberately, three quarters of a year ago, for a
 * cause that is still true.
 */
@Service
public class AssemblyExplanationService {

    static final String ACTION_EXPLAIN = "ASSEMBLY_EXPLAINED";

    private final AssemblyService assemblyService;
    private final ExperienceRecallService experienceRecallService;
    private final DecisionService decisionService;
    private final ConstitutionService constitutionService;
    private final ValidationRecordRepository validationRepository;
    private final AuditService auditService;

    public AssemblyExplanationService(AssemblyService assemblyService,
                                      ExperienceRecallService experienceRecallService,
                                      DecisionService decisionService,
                                      ConstitutionService constitutionService,
                                      ValidationRecordRepository validationRepository,
                                      AuditService auditService) {
        this.assemblyService = assemblyService;
        this.experienceRecallService = experienceRecallService;
        this.decisionService = decisionService;
        this.constitutionService = constitutionService;
        this.validationRepository = validationRepository;
        this.auditService = auditService;
    }

    /**
     * The confirmed assembly for an experience, explained.
     *
     * @param version the exact version, or null for the current confirmed one.
     *                "Exact previous assembly" is the M8 wording, and a
     *                superseded version has to stay retrievable for it to mean
     *                anything.
     */
    @Transactional(readOnly = true)
    public AssemblyExplanation explain(String reference, Long version, CallerIdentity caller) {
        var assembly = version == null
                ? assemblyService.requireConfirmed(reference)
                : assemblyService.requireVersion(reference, version);

        if (!caller.mayRead(assembly.getClassification())) {
            auditService.recordDenied(caller, ACTION_EXPLAIN, AssemblyService.OBJECT_ASSEMBLY_VERSION,
                    assembly.getId(), assembly.getAssembly().getPublicId(), assembly.getVersion(),
                    Map.of("classification", assembly.getClassification().name()));
            throw new NotAuthorizedException("Caller is not cleared to read this assembly.");
        }

        // The experience, read through its own gate. An assembly is only
        // meaningful against the outcome it composes for.
        var experience = experienceRecallService.confirmed(
                experienceCodeOf(assembly), caller);

        var steps = new ArrayList<ExplainedStep>();
        for (var node : assembly.getNodes()) {
            var producedFor = assembly.getEdges().stream()
                    .filter(edge -> edge.getFromNodeKey().equals(node.getNodeKey()))
                    .map(edge -> new Dependency(edge.getToNodeKey(), edge.getOutcome()))
                    .toList();
            var dependsOn = assembly.getEdges().stream()
                    .filter(edge -> edge.getToNodeKey().equals(node.getNodeKey()))
                    .map(edge -> new Dependency(edge.getFromNodeKey(), edge.getOutcome()))
                    .toList();
            steps.add(new ExplainedStep(
                    node.getNodeKey(),
                    node.getOrdinal(),
                    node.getCapabilityRef(),
                    node.isCapabilityGap(),
                    node.getCapabilityId() != null,
                    node.getRequiresOutcomes(),
                    node.getProducesOutcomes(),
                    dependsOn,
                    producedFor));
        }

        var principles = constitutionService.confirmedPrinciples(assembly.getPrincipleCodes())
                .stream()
                .map(principle -> new com.isc.edrak.recall.RecallResponse.RecalledPrinciple(
                        principle.getPrinciple().getPublicId(),
                        principle.getPrinciple().getCode(),
                        principle.getVersion(),
                        principle.getTitle(),
                        principle.getInterpretation(),
                        principle.getNormativeTest(),
                        principle.getAntiPatterns(),
                        principle.getAuthorityLevel()))
                .toList();

        // The decisions behind the experience, which are usually the answer to
        // "why is this step here" and the reason not to remove it.
        var decisions = decisionService
                .confirmedForExperience(assembly.getAssembly().getExperienceId()).stream()
                .filter(decision -> caller.mayRead(decision.getClassification()))
                .map(decision -> new ExplainedDecision(
                        decision.getPublicId(),
                        decision.getTitle(),
                        decision.getDecision(),
                        decision.getRationale(),
                        decision.getAlternatives(),
                        decision.getDecidedOn() == null ? null : decision.getDecidedOn().toString()))
                .toList();

        // Typed, per ADR-028. canonical_object_id addresses eight tables, and
        // an assembly version sharing a UUID with an object of another type
        // would otherwise have that object's approval read out here as its own.
        var chain = validationRepository
                .findByCanonicalObjectIdAndObjectTypeOrderByDecidedAtAsc(
                        assembly.getId(), AssemblyService.OBJECT_ASSEMBLY_VERSION).stream()
                .map(record -> new ValidationStep(
                        record.getDecision().name(),
                        record.getDecidedBy(),
                        record.getDecidedByFunction(),
                        record.getDecidedAuthority(),
                        record.getDecidedAt() == null ? null : record.getDecidedAt().toString(),
                        record.getReason()))
                .toList();

        auditService.recordRead(caller, ACTION_EXPLAIN, AssemblyService.OBJECT_ASSEMBLY_VERSION,
                assembly.getId(), assembly.getAssembly().getPublicId(), assembly.getVersion(),
                Map.of("experience", experience.code(), "steps", steps.size()));

        return new AssemblyExplanation(
                assembly.getAssembly().getPublicId(),
                assembly.getVersion(),
                assembly.getState().name(),
                experience.code(),
                experience.canonicalPublicId(),
                assembly.getExperienceVersion(),
                // Whether the composition still describes the current
                // experience. A redesign can leave an assembly behind, and an
                // agent reusing a stale one is the failure this flag prevents.
                assembly.getExperienceVersion() == experience.version(),
                assembly.getIntent(),
                assembly.getEalDocument(),
                assembly.getContentHash(),
                assembly.hasIntactContent(),
                assembly.getPreconditions(),
                assembly.getSuccessRequires(),
                steps,
                steps.stream().filter(ExplainedStep::capabilityGap)
                        .map(ExplainedStep::step).toList(),
                principles,
                decisions,
                assembly.isValid(),
                assembly.getValidationReport(),
                chain,
                assembly.getAuthorityLevel(),
                assembly.getClassification().name());
    }

    private String experienceCodeOf(AssemblyVersion assembly) {
        // The assembly holds the experience id; the recall service takes a code
        // or a public id, and the document's first line is the code.
        return assemblyService.experienceCodeOf(assembly);
    }

    /**
     * @param currentForExperience whether this assembly was written against the
     *                             experience version that is confirmed today
     */
    public record AssemblyExplanation(
            String canonicalPublicId,
            long version,
            String state,
            String experienceCode,
            String experiencePublicId,
            long experienceVersion,
            boolean currentForExperience,
            String intent,
            String ealDocument,
            String contentHash,
            boolean contentIntact,
            List<String> preconditions,
            List<String> successRequires,
            List<ExplainedStep> steps,
            List<String> capabilityGaps,
            List<com.isc.edrak.recall.RecallResponse.RecalledPrinciple> constitution,
            List<ExplainedDecision> decisions,
            boolean valid,
            Map<String, Object> validationReport,
            List<ValidationStep> validationChain,
            int authorityLevel,
            String classification) {
    }

    /**
     * @param resolved whether the capability is in the registry today. Distinct
     *                 from {@code capabilityGap}: a gap was declared, an
     *                 unresolved capability was not — and an assembly confirmed
     *                 while resolved can stop being so when a capability is
     *                 retired underneath it.
     */
    public record ExplainedStep(
            String step,
            int ordinal,
            String capability,
            boolean capabilityGap,
            boolean resolved,
            List<String> requires,
            List<String> produces,
            List<Dependency> dependsOn,
            List<Dependency> enables) {
    }

    /** One dependency, with the outcome that causes it. */
    public record Dependency(String step, String outcome) {
    }

    public record ExplainedDecision(String canonicalPublicId, String title, String decision,
                                    String rationale, List<Map<String, Object>> alternatives,
                                    String decidedOn) {
    }

    public record ValidationStep(String decision, String decidedBy, String decidedByFunction,
                                 Integer authorityLevel, String decidedAt, String reason) {
    }
}
