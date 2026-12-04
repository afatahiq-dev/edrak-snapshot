package com.isc.edrak.recall;

import com.isc.edrak.experience.ExperienceRecallService;

import java.util.List;
import java.util.Map;

/**
 * The recall response contract of specification section 11.2.
 *
 * <p>Every array of section 11.2 is now populated: knowledge from M4,
 * experiences, patterns, decisions and constraints from M7, and learnings from
 * M10. Returning the full shape from the start meant a consumer written against
 * it did not change as those milestones landed.
 *
 * <p>{@code grounding} is the part that makes the rest trustworthy. Section 25
 * requires 100% of governed recall objects to carry a canonical ID and version,
 * and every grounded object here names the exact source fragments behind it.
 *
 * @param queryId          identifies this recall, and appears in the audit trail
 * @param interpretedIntent what the engine understood, so the answer can be
 *                          judged against the question it actually answered
 * @param knowledge        grounded canonical objects, best first
 * @param conflicts        candidates that disagree with each other
 * @param warnings         anything that should temper confidence in the answer
 * @param grounding        canonical identity and evidence for each object
 * @param answerability    whether the enterprise actually holds an answer to
 *                         this question, as opposed to holding objects that
 *                         happen to share a word with it. A verdict on
 *                         {@code knowledge} alone: {@code ANSWERED} implies at
 *                         least one knowledge object, whatever else came back
 * @param answerabilityEvidence how that verdict was reached: which measure,
 *                         over what pool, with what support against what
 *                         floor. Present so that a perception failure and an
 *                         answerability failure can be told apart from outside
 *                         (Architecture ruling A4/A1, 2026-09-12)
 */
public record RecallResponse(
        String queryId,
        RecallIntent interpretedIntent,
        Answerability answerability,
        AnswerabilityMeasure.Evidence answerabilityEvidence,
        List<RecalledKnowledge> knowledge,
        List<ExperienceRecallService.SimilarExperience> experiences,
        List<RecalledPattern> patterns,
        List<RecalledDecision> decisions,
        List<RecalledLearning> learnings,
        List<RecalledPrinciple> constraints,
        List<RecallConflict> conflicts,
        List<String> warnings,
        List<Grounding> grounding) {

    /**
     * Whether this recall found an answer, kept apart from whether it found
     * objects.
     *
     * <p>Confirmed is not the same as relevant, and nearest is not the same as
     * an answer. A question about cold-chain temperatures that shares the word
     * "merchant" with the corpus will always have a nearest neighbour, and
     * returning it as though it answered the question is how an agent comes to
     * believe the enterprise has a policy it has never written. Recall reports
     * which of the two happened rather than leaving the caller to infer it from
     * a score.
     */
    public enum Answerability {
        /**
         * At least one returned <em>knowledge</em> object bears on the
         * question, so {@code knowledge} is never empty under this verdict.
         * Experiences, patterns, decisions, learnings and principles never make
         * a recall answered on their own: they are what was tried, not what the
         * enterprise holds to be so.
         */
        ANSWERED,
        /**
         * No knowledge the caller may read bears on the question. Not a
         * failure: the enterprise does not know this, and saying so is the
         * correct result. Related experience may still be returned beside this
         * verdict — the experience arm is a separate question — and a warning
         * then says it is not knowledge.
         */
        INSUFFICIENT_KNOWLEDGE,
        /**
         * The semantic leg could not run — the embedding provider or the index
         * was unavailable — and nothing else answered. This is <em>not</em> a
         * statement about what the enterprise knows: the question was never
         * fully asked. An agent that read this as institutional ignorance would
         * be mistaking an outage for an answer, which is the confusion the A1
         * runbook (§18) forbids. The warnings say which component failed.
         * As with {@link #INSUFFICIENT_KNOWLEDGE}, experiences may still come
         * back beside it.
         */
        SEMANTIC_PROVIDER_UNAVAILABLE
    }

    /**
     * One grounded knowledge object.
     *
     * @param score   the rank score; a discovery signal, never authority
     * @param factors what contributed to that score, for explainability
     * @param institutionalAuthority whether the enterprise stands behind this.
     *                               False for anything proposed: it is someone's
     *                               work, not the enterprise's answer. Stated as
     *                               its own field rather than left to be inferred
     *                               from a lifecycle string, because the whole
     *                               risk of returning proposals at all is an
     *                               agent reading one as truth
     */
    public record RecalledKnowledge(
            String canonicalObjectId,
            String canonicalPublicId,
            long version,
            String state,
            boolean institutionalAuthority,
            int authorityLevel,
            String ownerFunction,
            String knowledgeType,
            String title,
            String content,
            List<String> domainCodes,
            List<String> conceptCodes,
            String classification,
            String effectiveFrom,
            String effectiveTo,
            String contentHash,
            boolean contentIntact,
            double score,
            Map<String, Double> factors) {
    }

    /** A reusable pattern an experience in this answer instantiates (section 12). */
    public record RecalledPattern(String canonicalPublicId, String code, long version,
                                  String name, String summary, String applicability,
                                  List<String> capabilityRefs, List<String> domainCodes,
                                  String classification) {
    }

    /**
     * A decision behind one of the recalled experiences.
     *
     * <p>The rejected alternatives travel with it. Section 13 asks that
     * important decisions be understandable, and a decision presented without
     * what it turned down invites an agent to re-propose the option that was
     * already considered and refused.
     */
    public record RecalledDecision(String canonicalPublicId, String title, String context,
                                   String decision, String rationale,
                                   List<Map<String, Object>> alternatives,
                                   String consequences, String decidedOn,
                                   List<String> domainCodes, String classification,
                                   int authorityLevel, String state,
                                   boolean institutionalAuthority) {
    }

    /**
     * What was learned about a recalled experience, from observed runs
     * (section 6.1, section 24's "future requests retrieve the learned
     * experience instead of starting from zero").
     *
     * <p>The observation travels with the statement, and so does the count of
     * episodes behind it. An agent told "merchants abandon at business
     * verification" should be able to see whether that rests on five runs or
     * five hundred, and what was actually measured — the conclusion and its
     * grounds are different things, and only one of them was observed.
     *
     * @param origin how it came about: an agent's inference, a person's, or
     *               Edrak's aggregation of episodes
     */
    public record RecalledLearning(String canonicalPublicId, long version, String statement,
                                   String observation, String recommendation, String origin,
                                   long experienceVersion, int evidenceEpisodes,
                                   List<String> episodeRefs, List<String> domainCodes,
                                   int authorityLevel, String classification,
                                   String contentHash, boolean contentIntact,
                                   String state, boolean institutionalAuthority) {
    }

    /**
     * Section 11.2's {@code constraints}: the Constitution principles that
     * apply to what was recalled (section 13).
     *
     * <p>They are constraints in the literal sense — an agent assembling from
     * this answer is bound by them — so they carry the interpretation and the
     * normative test, not just the name of the principle.
     */
    public record RecalledPrinciple(String canonicalPublicId, String code, long version,
                                    String title, String interpretation, String normativeTest,
                                    List<String> antiPatterns, int authorityLevel) {
    }

    /**
     * Section 11.2: {@code grounding: [{objectId, version, sourceFragmentIds}]}.
     * A claim with an empty fragment list is reported, not hidden — an
     * ungrounded claim is exactly what a reviewer should be able to notice.
     */
    public record Grounding(String objectId, String publicId, long version,
                            List<String> sourceFragmentIds) {
    }
}
