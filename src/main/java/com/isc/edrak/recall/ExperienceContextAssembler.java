package com.isc.edrak.recall;

import com.isc.edrak.constitution.ConstitutionService;
import com.isc.edrak.decision.DecisionService;
import com.isc.edrak.experience.ExperienceRecallService;
import com.isc.edrak.experience.ExperienceRepository;
import com.isc.edrak.pattern.ExperiencePatternService;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;

/**
 * Fills the rest of the section 11.2 response around the recalled experiences.
 *
 * <p>Section 24's acceptance scenario expects one call to return "prior
 * Merchant Onboarding experience, reusable pattern, known capabilities,
 * decisions, failures and learning". An agent that has to make four more calls
 * to assemble that picture will make three of them and skip the fourth, and the
 * one it skips will be the decisions — which is precisely the context that
 * stops it re-proposing an option the enterprise already refused.
 *
 * <p>Everything gathered here is resolved from canonical state and gated for
 * the caller. Nothing is included because an experience mentioned it: a pattern
 * code naming a pattern that was never confirmed contributes nothing, because
 * citing something is not the same as it existing.
 */
@Service
public class ExperienceContextAssembler {

    private final ExperiencePatternService patternService;
    private final DecisionService decisionService;
    private final ConstitutionService constitutionService;
    private final ExperienceRepository experienceRepository;
    private final com.isc.edrak.learning.LearningService learningService;

    public ExperienceContextAssembler(ExperiencePatternService patternService,
                                      DecisionService decisionService,
                                      ConstitutionService constitutionService,
                                      ExperienceRepository experienceRepository,
                                      com.isc.edrak.learning.LearningService learningService) {
        this.patternService = patternService;
        this.decisionService = decisionService;
        this.constitutionService = constitutionService;
        this.experienceRepository = experienceRepository;
        this.learningService = learningService;
    }

    /** The confirmed patterns the recalled experiences say they instantiate. */
    @Transactional(readOnly = true)
    public List<RecallResponse.RecalledPattern> patternsFor(
            List<ExperienceRecallService.SimilarExperience> experiences) {
        var codes = distinct(experiences,
                ExperienceRecallService.SimilarExperience::patternCodes);
        if (codes.isEmpty()) {
            return List.of();
        }
        return patternService.confirmedByCodes(codes).stream()
                .map(version -> new RecallResponse.RecalledPattern(
                        version.getPattern().getPublicId(),
                        version.getPattern().getCode(),
                        version.getVersion(),
                        version.getName(),
                        version.getSummary(),
                        version.getApplicability(),
                        version.getCapabilityRefs(),
                        version.getDomainCodes(),
                        version.getClassification().name()))
                .toList();
    }

    /** The confirmed decisions taken about the recalled experiences. */
    @Transactional(readOnly = true)
    public List<RecallResponse.RecalledDecision> decisionsFor(
            List<ExperienceRecallService.SimilarExperience> experiences, CallerIdentity caller) {
        return decisionsFor(experiences, false, caller);
    }

    /**
     * The decisions taken about the recalled experiences: confirmed ones
     * always, and — for a caller continuing work in progress who may read
     * proposals — the proposed ones too, each saying so (ADR-033: semanticize
     * the entry point, traverse the governed relationships afterwards).
     */
    @Transactional(readOnly = true)
    public List<RecallResponse.RecalledDecision> decisionsFor(
            List<ExperienceRecallService.SimilarExperience> experiences, boolean workingMemory,
            CallerIdentity caller) {
        var decisions = new ArrayList<RecallResponse.RecalledDecision>();
        for (var experience : experiences) {
            var id = UUID.fromString(experience.canonicalObjectId());
            var records = new ArrayList<>(decisionService.confirmedForExperience(id));
            if (workingMemory && caller.mayReadProposals()) {
                records.addAll(decisionService.proposedForExperience(id));
            }
            for (var decision : records) {
                // A decision can be classified above the experience it belongs
                // to — the reasoning is often more sensitive than the outcome.
                if (!caller.mayRead(decision.getClassification())) {
                    continue;
                }
                decisions.add(new RecallResponse.RecalledDecision(
                        decision.getPublicId(),
                        decision.getTitle(),
                        decision.getContext(),
                        decision.getDecision(),
                        decision.getRationale(),
                        decision.getAlternatives(),
                        decision.getConsequences(),
                        decision.getDecidedOn() == null ? null : decision.getDecidedOn().toString(),
                        decision.getDomainCodes(),
                        decision.getClassification().name(),
                        decision.getAuthorityLevel(),
                        decision.getState().name(),
                        decision.getState() == com.isc.edrak.governance.LifecycleState.CONFIRMED));
            }
        }
        return decisions;
    }

    /**
     * Confirmed learnings about the recalled experiences (section 11.2's
     * {@code learnings}).
     *
     * <p>Section 24's last line is what this is for: "future requests retrieve
     * the learned experience instead of starting from zero". An agent that
     * finds the prior experience but not what was learned from running it will
     * cheerfully rebuild the version that did not work.
     */
    @Transactional(readOnly = true)
    public List<RecallResponse.RecalledLearning> learningsFor(
            List<ExperienceRecallService.SimilarExperience> experiences, CallerIdentity caller) {
        return learningsFor(experiences, false, caller);
    }

    /** The same, reaching proposed learnings too for a caller continuing work in progress (ADR-033). */
    @Transactional(readOnly = true)
    public List<RecallResponse.RecalledLearning> learningsFor(
            List<ExperienceRecallService.SimilarExperience> experiences, boolean workingMemory,
            CallerIdentity caller) {
        var learnings = new ArrayList<RecallResponse.RecalledLearning>();
        for (var experience : experiences) {
            var id = UUID.fromString(experience.canonicalObjectId());
            var versions = new ArrayList<>(learningService.confirmedForExperience(id, caller));
            if (workingMemory && caller.mayReadProposals()) {
                versions.addAll(learningService.proposedForExperience(id, caller));
            }
            for (var version : versions) {
                learnings.add(new RecallResponse.RecalledLearning(
                        version.getLearning().getPublicId(),
                        version.getVersion(),
                        version.getStatement(),
                        version.getObservation(),
                        version.getRecommendation(),
                        version.getOrigin().name(),
                        version.getExperienceVersion(),
                        version.getEvidence().size(),
                        version.getEvidence().stream()
                                .map(com.isc.edrak.episode.Episode::getPublicId).toList(),
                        version.getDomainCodes(),
                        version.getAuthorityLevel(),
                        version.getClassification().name(),
                        version.getContentHash(),
                        version.hasIntactContent(),
                        version.getState().name(),
                        version.getState() == com.isc.edrak.governance.LifecycleState.CONFIRMED));
            }
        }
        return learnings;
    }

    /**
     * Section 11.2's {@code constraints}: the Constitution principles binding
     * on the recalled experiences (section 13).
     */
    @Transactional(readOnly = true)
    public List<RecallResponse.RecalledPrinciple> principlesFor(
            List<ExperienceRecallService.SimilarExperience> experiences) {
        var codes = distinct(experiences,
                ExperienceRecallService.SimilarExperience::principleCodes);
        if (codes.isEmpty()) {
            return List.of();
        }
        return constitutionService.confirmedPrinciples(codes).stream()
                .map(version -> new RecallResponse.RecalledPrinciple(
                        version.getPrinciple().getPublicId(),
                        version.getPrinciple().getCode(),
                        version.getVersion(),
                        version.getTitle(),
                        version.getInterpretation(),
                        version.getNormativeTest(),
                        version.getAntiPatterns(),
                        version.getAuthorityLevel()))
                .toList();
    }

    private static List<String> distinct(
            List<ExperienceRecallService.SimilarExperience> experiences,
            java.util.function.Function<ExperienceRecallService.SimilarExperience,
                    List<String>> codes) {
        var distinct = new LinkedHashSet<String>();
        for (var experience : experiences) {
            distinct.addAll(codes.apply(experience));
        }
        return List.copyOf(distinct);
    }
}
