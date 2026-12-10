package com.isc.edrak.aspectauthority.gate;

import com.isc.edrak.constitution.vision.VisionStatementReader.VisionStatement;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Everything the gate's rules decide on, read from the record by {@link ConstitutionalRecord}. Plain data, so the
 * rules are a function of it and the inputs hash is a hash of it.
 *
 * @param versionId          the experience version's row id
 * @param versionProblem     non-null when the version asked about is not the confirmed one the readiness reads
 * @param readinessState     BUILD_READY, HANDED_OVER or NOT_READY, as the journey computes it
 * @param approvalPass       ECD-001 business approval passed
 * @param feasibilityPass    EdrakQi's feasibility verification passed
 * @param blocked            the readiness checks that did not pass, in words
 * @param critique           the critic's report on exactly this version, or null when it could not run
 * @param namedPrinciples    the principle codes the experience names
 * @param confirmedPrinciples of those, the ones that are confirmed in the experience scope, code to title
 * @param vision             the confirmed vision statements that apply to the experience's areas
 * @param visionEvidence     for each applicable vision code, the confirmed evidence bound to the experience that
 *                           carries {@code vision:<code>} and every facet the statement expects (§5, condition 3)
 * @param principleEvidence  for each named principle, the confirmed evidence bound to the experience that carries
 *                           {@code principle:<code>}: how a principle the critic only defers is answered (C-2)
 * @param facets             each ECD-001 facet with the states of its evidence
 * @param pkg                what the model is shown, if it is asked
 * @param visionShortfall    for each applicable vision code that confirmed evidence carries the tag of but that no
 *                           such evidence addresses: the expected facets the closest of it lacks. Absent when the
 *                           statement is addressed, or when nothing carries its tag
 * @param readyOn            audit item 8: what the readiness rests on — CAPABILITIES, PROMISES or MIXED; null when
 *                           no step was checked. Recorded with the verdict only: no rule reads it and it is not
 *                           part of the inputs hash, so it changes no verdict and holds no PASS already reached
 * @param design             the design a person chose, as its newest comparison round has it (ADR-102 A); null when
 *                           none is chosen
 * @param binding            what the verdict will be bound to; null where the record was not read for it (the
 *                           older constructors, in tests)
 * @param designRequired     no chosen design fails the gate ({@code require-design}); otherwise it is NO_DESIGN, a
 *                           verdict in principle only
 */
record GateInputs(String experienceRef, long version, UUID versionId, String versionProblem,
                  String readinessState, boolean approvalPass, boolean feasibilityPass, List<String> blocked,
                  Critique critique, List<String> namedPrinciples, Map<String, String> confirmedPrinciples,
                  List<VisionStatement> vision, Map<String, List<String>> visionEvidence,
                  Map<String, List<String>> principleEvidence, List<Facet> facets,
                  ConstitutionalAdvisor.Package pkg, Map<String, List<String>> visionShortfall, String readyOn,
                  Design design, GateVerdict.Binding binding, boolean designRequired) {

    /** Inputs read before the gate read the chosen design (ADR-102 A). */
    GateInputs(String experienceRef, long version, UUID versionId, String versionProblem,
               String readinessState, boolean approvalPass, boolean feasibilityPass, List<String> blocked,
               Critique critique, List<String> namedPrinciples, Map<String, String> confirmedPrinciples,
               List<VisionStatement> vision, Map<String, List<String>> visionEvidence,
               Map<String, List<String>> principleEvidence, List<Facet> facets,
               ConstitutionalAdvisor.Package pkg, Map<String, List<String>> visionShortfall, String readyOn) {
        this(experienceRef, version, versionId, versionProblem, readinessState, approvalPass, feasibilityPass, blocked,
                critique, namedPrinciples, confirmedPrinciples, vision, visionEvidence, principleEvidence, facets, pkg,
                visionShortfall, readyOn, null, null, false);
    }

    /** These inputs with the chosen design and the binding read (ADR-102 A). */
    GateInputs withDesign(Design chosen, GateVerdict.Binding bound, boolean required) {
        return new GateInputs(experienceRef, version, versionId, versionProblem, readinessState, approvalPass,
                feasibilityPass, blocked, critique, namedPrinciples, confirmedPrinciples, vision, visionEvidence,
                principleEvidence, facets, pkg, visionShortfall, readyOn, chosen, bound, required);
    }

    /**
     * These inputs as they stood before the experience was handed over (WP-T, goal §6.4): {@code HANDED_OVER} read as
     * {@code BUILD_READY} when both ECD-001 gates still pass, which is all that BUILD_READY says beyond "nobody handed
     * it over yet". Null when the inputs are not those of a handed-over experience whose gates pass.
     */
    GateInputs beforeHandOver() {
        if (!"HANDED_OVER".equals(readinessState) || !approvalPass || !feasibilityPass) {
            return null;
        }
        return new GateInputs(experienceRef, version, versionId, versionProblem, "BUILD_READY", approvalPass,
                feasibilityPass, blocked, critique, namedPrinciples, confirmedPrinciples, vision, visionEvidence,
                principleEvidence, facets, pkg, visionShortfall, readyOn, design, binding, designRequired);
    }

    /**
     * The design a person chose, as the gate judges it: its newest comparison round (ADR-102 A).
     *
     * @param round               the round judged, the newest; null when it was never compared
     * @param decidedRound        the round the person chose on
     * @param painRef             the pain the round answers; null when it answers no confirmed pain
     * @param painVersion         the version of it the round answers
     * @param painConfirmedVersion the pain's confirmed version now; null when none is
     * @param facetsOpen          the facets the round leaves open
     * @param gaps                each capability the design needs that ISC's register does not hold, with its GAP-
     * @param requirements        each constitutional requirement the round touches, met or not
     * @param classification      the alternative's own classification: the most sensitive of the experience's and its
     *                            sources' (a CONFIDENTIAL solution behind an INTERNAL experience gives a CONFIDENTIAL
     *                            design). It is held to the advice ceiling as the experience is
     * @param gapsDecided         of {@code gaps}, the capabilities whose GAP- a person has ACCEPTED (how it is filled
     *                            is decided, and ISC owns it): a promise, as the readiness reads one, not an open gap
     * @param wordsWithheld       the design's own words (name, description, comparison summary) may not leave
     *                            EdrakQi for the advising model: its pain was heard from an expert (EOC-001 Article 11)
     */
    record Design(String ref, String name, String description, String basis, Integer round, Integer decidedRound,
                  String painRef, Long painVersion, Long painConfirmedVersion, Long comparedOnExperienceVersion,
                  List<String> facetsOpen, List<com.isc.edrak.alternative.DesignAlternatives.Gap> gaps,
                  List<com.isc.edrak.alternative.DesignAlternatives.Requirement> requirements, String summary,
                  com.isc.edrak.common.Classification classification, List<String> gapsDecided,
                  boolean wordsWithheld) {

        Design {
            facetsOpen = facetsOpen == null ? List.of() : List.copyOf(facetsOpen);
            gaps = gaps == null ? List.of() : List.copyOf(gaps);
            requirements = requirements == null ? List.of() : List.copyOf(requirements);
            // Missing is held as CONFIDENTIAL, as the package is (C-10, the owner, 10 December 2026).
            classification = classification == null ? com.isc.edrak.common.Classification.CONFIDENTIAL : classification;
            gapsDecided = gapsDecided == null ? List.of() : List.copyOf(gapsDecided);
        }

        /** A design of INTERNAL sources, no gap decided, its words free to be shown. */
        Design(String ref, String name, String description, String basis, Integer round, Integer decidedRound,
               String painRef, Long painVersion, Long painConfirmedVersion, Long comparedOnExperienceVersion,
               List<String> facetsOpen, List<com.isc.edrak.alternative.DesignAlternatives.Gap> gaps,
               List<com.isc.edrak.alternative.DesignAlternatives.Requirement> requirements, String summary) {
            this(ref, name, description, basis, round, decidedRound, painRef, painVersion, painConfirmedVersion,
                    comparedOnExperienceVersion, facetsOpen, gaps, requirements, summary,
                    com.isc.edrak.common.Classification.INTERNAL, null, false);
        }
    }

    /** Inputs read before the readiness said what it rests on. */
    GateInputs(String experienceRef, long version, UUID versionId, String versionProblem,
               String readinessState, boolean approvalPass, boolean feasibilityPass, List<String> blocked,
               Critique critique, List<String> namedPrinciples, Map<String, String> confirmedPrinciples,
               List<VisionStatement> vision, Map<String, List<String>> visionEvidence,
               Map<String, List<String>> principleEvidence, List<Facet> facets,
               ConstitutionalAdvisor.Package pkg, Map<String, List<String>> visionShortfall) {
        this(experienceRef, version, versionId, versionProblem, readinessState, approvalPass, feasibilityPass, blocked,
                critique, namedPrinciples, confirmedPrinciples, vision, visionEvidence, principleEvidence, facets, pkg,
                visionShortfall, null, null, null, false);
    }

    GateInputs {
        visionShortfall = visionShortfall == null ? Map.of() : Map.copyOf(visionShortfall);
    }

    /** Inputs in which no tagged evidence falls short of a statement's facets. */
    GateInputs(String experienceRef, long version, UUID versionId, String versionProblem,
               String readinessState, boolean approvalPass, boolean feasibilityPass, List<String> blocked,
               Critique critique, List<String> namedPrinciples, Map<String, String> confirmedPrinciples,
               List<VisionStatement> vision, Map<String, List<String>> visionEvidence,
               Map<String, List<String>> principleEvidence, List<Facet> facets,
               ConstitutionalAdvisor.Package pkg) {
        this(experienceRef, version, versionId, versionProblem, readinessState, approvalPass, feasibilityPass, blocked,
                critique, namedPrinciples, confirmedPrinciples, vision, visionEvidence, principleEvidence, facets, pkg,
                Map.of());
    }

    /**
     * The critic's report, as the gate reads it.
     *
     * @param principlesChecked the principles the critic decided by rule; every other confirmed one it deferred
     */
    record Critique(String id, long version, int violations, List<String> violationMessages,
                    List<String> principlesChecked) {
    }

    /** One facet: its code, title, status and the state of each item of its evidence. */
    record Facet(String code, String title, String status, List<String> evidenceStates) {
    }
}
