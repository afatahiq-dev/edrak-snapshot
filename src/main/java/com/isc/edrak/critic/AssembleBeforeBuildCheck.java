package com.isc.edrak.critic;

import com.isc.edrak.experience.ExperienceRecallService;
import com.isc.edrak.experience.SimilarExperienceQuery;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Assemble Before Build (section 13).
 *
 * <p>Its normative test: "The design cites the experiences and patterns it
 * considered, and says why any new capability was necessary." Two halves, both
 * decidable.
 *
 * <p>An experience composed almost identically to one that already exists, and
 * citing neither it nor a shared pattern, is the case the principle exists to
 * catch — and it is exactly the question M7's structural similarity answers.
 * The finding names the precedent, so the author can either cite it or say why
 * it does not apply.
 *
 * <p>The second half is the capability gap: an assembly declaring one is asking
 * the Factory to build something. Section 14.1 permits that, and this principle
 * asks for a reason. A declared gap with no recorded decision behind it is a
 * build with no argument for it.
 */
@Component
public class AssembleBeforeBuildCheck implements PrincipleCheck {

    static final String PRINCIPLE = "assemble-before-build";

    /**
     * Above this, two experiences are close enough that one should have been
     * cited. Deliberately high: the point is to catch a near-duplicate, not to
     * question every experience that shares a capability with another.
     */
    private static final double NEAR_DUPLICATE = 0.55;

    private final ExperienceRecallService recallService;

    public AssembleBeforeBuildCheck(ExperienceRecallService recallService) {
        this.recallService = recallService;
    }

    @Override
    public String principleCode() {
        return PRINCIPLE;
    }

    @Override
    public List<CritiqueFindingDraft> check(CritiqueSubject subject) {
        var findings = new ArrayList<CritiqueFindingDraft>();
        var experience = subject.experience();

        if (subject.hasAssembly()) {
            var gaps = subject.assembly().getNodes().stream()
                    .filter(node -> node.isCapabilityGap())
                    .map(node -> node.getCapabilityRef())
                    .toList();
            if (!gaps.isEmpty() && subject.decisionCount() == 0) {
                findings.add(CritiqueFindingDraft.violation(PRINCIPLE, "UNARGUED_BUILD", null,
                        ("The assembly asks for %d capability that does not exist (%s), and no "
                                + "confirmed decision says why building it was necessary.")
                                .formatted(gaps.size(), CritiqueFindingDraft.quoted(gaps)),
                        Map.of("capabilityGaps", gaps, "confirmedDecisions", 0)));
            }
        }

        // Matched on this design's own attributes rather than by naming it as
        // the reference experience: the subject may be a proposal with no
        // confirmed version, and a proposal is exactly when this question is
        // worth asking.
        //
        // Run as the critique's caller, so an experience the caller may not
        // read cannot be surfaced by being cited as a precedent.
        var precedents = recallService.findSimilar(new SimilarExperienceQuery(
                experience.getIntent(), null,
                experience.getCapabilityRefs(), experience.getPersonaCodes(),
                experience.getPrincipleCodes(), experience.getDomainCodes(), 5),
                subject.caller());

        for (var precedent : precedents) {
            if (precedent.score() < NEAR_DUPLICATE) {
                continue;
            }
            if (precedent.code().equals(experience.getExperience().getCode())) {
                // Its own confirmed version. An experience is not a precedent
                // for itself, and the reference exclusion cannot do this here
                // because the subject was matched by attributes.
                continue;
            }
            var cited = experience.getPatternCodes().stream()
                    .anyMatch(pattern -> precedent.patternCodes().contains(pattern));
            if (cited) {
                continue;
            }
            findings.add(CritiqueFindingDraft.advisory(PRINCIPLE, "UNCITED_PRECEDENT", null,
                    ("%s is composed much like this one (similarity %.2f) and shares no "
                            + "cited pattern with it. Either it is the precedent this should "
                            + "reuse, or the design should say why it does not apply.")
                            .formatted(CritiqueFindingDraft.quoted(precedent.code()), precedent.score()),
                    Map.of("precedent", precedent.canonicalPublicId(),
                            "code", precedent.code(),
                            "similarity", precedent.score(),
                            "sharedCapabilities", precedent.capabilityRefs())));
        }
        return findings;
    }

}
