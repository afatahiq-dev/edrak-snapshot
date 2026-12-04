package com.isc.edrak.api;

import com.isc.edrak.api.dto.ProposeAssemblyRequest;
import com.isc.edrak.api.dto.ValidationRequest;
import com.isc.edrak.assembly.AssemblyExplanationService;
import com.isc.edrak.assembly.AssemblyService;
import com.isc.edrak.assembly.AssemblyVersion;
import com.isc.edrak.assembly.EalFinding;
import com.isc.edrak.security.CallerIdentityResolver;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * EAL and assembly memory over HTTP (specification sections 14 and 14.1).
 *
 * <p>The document is submitted as text rather than as a JSON object, because
 * section 6.1 makes the EAL document canonical: what an authority confirms is
 * the text an author wrote, and re-serialising it through a DTO would mean the
 * confirmed record is Edrak's rendering rather than theirs.
 */
@RestController
@RequestMapping("/api/v1/assemblies")
public class AssemblyController {

    private final AssemblyService assemblyService;
    private final AssemblyExplanationService explanationService;
    private final CallerIdentityResolver callerResolver;

    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.critic.ExperienceCritic> experienceCritic;
    private final com.isc.edrak.experience.ExperienceRepository experiences;

    public AssemblyController(org.springframework.beans.factory.ObjectProvider<com.isc.edrak.critic.ExperienceCritic> experienceCritic,
                              com.isc.edrak.experience.ExperienceRepository experiences,
                              AssemblyService assemblyService,
                              AssemblyExplanationService explanationService,
                              CallerIdentityResolver callerResolver) {
        this.experienceCritic = experienceCritic;
        this.experiences = experiences;
        this.assemblyService = assemblyService;
        this.explanationService = explanationService;
        this.callerResolver = callerResolver;
    }

    /**
     * Validates a document without storing it — what an author calls while
     * still writing, and what an agent should call before proposing.
     */
    @PostMapping("/validate")
    public ValidationResponse validate(@Valid @RequestBody ProposeAssemblyRequest request) {
        var report = assemblyService.dryRun(request.ealDocument());
        return new ValidationResponse(report.isValid(), report.findings(),
                report.capabilityGaps());
    }

    /**
     * Propose a flow, and hear the Constitution about it.
     *
     * <p>The validator says whether the document holds together — steps in an
     * order, outcomes that meet, no cycles. The Constitution says whether the
     * thing described should be built that way at all, and until now it said
     * so only after somebody confirmed the design, or only to a person at the
     * console. An experience is assembled over this API and over MCP, so the
     * blueprint has to speak here.
     *
     * <p>Advice, not a gate: the proposal is recorded either way and a person
     * still decides. Nothing is written by the advice itself.
     */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AssemblyResponse propose(
            @Valid @RequestBody ProposeAssemblyRequest request) {
        var caller = callerResolver.current();
        var version = assemblyService.propose(request.ealDocument(), request.classification(),
                request.ownerFunction(), request.effectiveFrom(), caller);
        return AssemblyResponse.from(version,
                constitutionalAdvice(version.getAssembly().getExperienceId(), caller));
    }

    /**
     * What the Constitution says about the design just proposed.
     *
     * <p>Forgiving on purpose: advice that cannot be produced is no advice,
     * never a failed proposal. Losing a recorded assembly because a check
     * could not run would be a worse outcome than hearing nothing.
     */
    private List<ConstitutionalNote> constitutionalAdvice(java.util.UUID experienceId, com.isc.edrak.security.CallerIdentity caller) {
        var critic = experienceCritic.getIfAvailable();
        if (critic == null || experienceId == null) {
            return List.of();
        }
        try {
            var experience = experiences.findById(experienceId).orElse(null);
            if (experience == null) {
                return List.of();
            }
            return critic.advise(experience.getPublicId(), caller).stream()
                    .map(found -> new ConstitutionalNote(found.principleCode(), found.severity(),
                            found.step(), found.message()))
                    .toList();
        } catch (RuntimeException noAdvice) {
            return List.of();
        }
    }

    /** One thing the Constitution says about a design that is still a proposal. */
    public record ConstitutionalNote(String principle, String severity, String step, String says) {
    }

    /** Confirming re-validates: section 14.1 is about what holds at commitment. */
    @PostMapping("/{reference}/versions/{version}/confirm")
    public AssemblyResponse confirm(@PathVariable String reference,
                                    @PathVariable long version,
                                    @Valid @RequestBody ValidationRequest request) {
        return AssemblyResponse.from(assemblyService.confirm(
                reference, version, request.reason(), callerResolver.current()));
    }

    @PostMapping("/{reference}/versions/{version}/reject")
    public AssemblyResponse reject(@PathVariable String reference,
                                   @PathVariable long version,
                                   @Valid @RequestBody ValidationRequest request) {
        return AssemblyResponse.from(assemblyService.reject(
                reference, version, request.reason(), callerResolver.current()));
    }

    /**
     * The M8 definition of done: the exact assembly, explained.
     *
     * <p>{@code version} names an exact one; omit it for the current confirmed
     * assembly. A superseded version stays retrievable, because "exact previous
     * assembly" is otherwise an empty promise.
     */
    @GetMapping("/{reference}")
    public AssemblyExplanationService.AssemblyExplanation explain(
            @PathVariable String reference,
            @RequestParam(required = false) Long version) {
        return explanationService.explain(reference, version, callerResolver.current());
    }

    @GetMapping("/{reference}/history")
    public List<AssemblyResponse> history(@PathVariable String reference) {
        return assemblyService.history(reference).stream().map(AssemblyResponse::from).toList();
    }

    public record ValidationResponse(boolean valid, List<EalFinding> findings,
                                     List<String> capabilityGaps) {
    }

    /**
     * One assembly version. The experience it composes for is not repeated
     * here: it is in the EAL document, which is canonical, and the explanation
     * endpoint resolves it. A second copy that could disagree with the document
     * would be worse than a reader following the link.
     */
    public record AssemblyResponse(String canonicalObjectId, String canonicalPublicId,
                                   long version, long experienceVersion,
                                   String intent, String state, boolean valid,
                                   Map<String, Object> validationReport, int stepCount,
                                   int dependencyCount, List<String> principleCodes,
                                   List<String> successRequires, int authorityLevel,
                                   String classification, String contentHash,
                                   boolean contentIntact, Long supersedesVersion,
                                   String createdBy, String validatedBy,
                                   List<ConstitutionalNote> constitution) {

        static AssemblyResponse from(AssemblyVersion version) {
            return from(version, List.of());
        }

        static AssemblyResponse from(AssemblyVersion version, List<ConstitutionalNote> constitution) {
            return new AssemblyResponse(
                    version.getId().toString(),
                    version.getAssembly().getPublicId(),
                    version.getVersion(),
                    version.getExperienceVersion(),
                    version.getIntent(),
                    version.getState().name(),
                    version.isValid(),
                    version.getValidationReport(),
                    version.getNodes().size(),
                    version.getEdges().size(),
                    version.getPrincipleCodes(),
                    version.getSuccessRequires(),
                    version.getAuthorityLevel(),
                    version.getClassification().name(),
                    version.getContentHash(),
                    version.hasIntactContent(),
                    version.getSupersedesVersion(),
                    version.getCreatedBy(),
                    version.getValidatedBy(),
                    constitution);
        }
    }
}
