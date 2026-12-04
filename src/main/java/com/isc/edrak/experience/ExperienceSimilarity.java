package com.isc.edrak.experience;

import com.isc.edrak.common.TextSimilarity;

import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * How alike two experiences are (specification section 11.1, "experience
 * structural similarity").
 *
 * <p>Section 11.1 names this as a factor distinct from semantic relevance, and
 * the distinction is the point. Two experiences can read almost identically and
 * be composed of entirely different capabilities, or read quite differently and
 * be the same shape underneath. "Assemble Before Build" (section 13) needs the
 * second kind of match: an agent designing pension enrolment is looking for
 * something built the same way, not something described the same way.
 *
 * <p>So the score has two halves, kept separate in the breakdown rather than
 * collapsed:
 *
 * <ul>
 *   <li><b>Structural</b> — overlap of capability references, principles and
 *       personas. What the experience is made of and who it is for.</li>
 *   <li><b>Semantic</b> — lexical overlap of intent and outcomes. What it says
 *       it is for.</li>
 * </ul>
 *
 * <p>A pure function of two records, deliberately: this is the part of recall
 * most likely to be argued with, and it should be arguable without a database.
 * Like every other score here it is a discovery signal, never authority
 * (section 2) — it orders candidates that have already passed the gates.
 */
public final class ExperienceSimilarity {

    /**
     * Weights within the similarity score itself, not the section 11.1 ranking
     * weights. Capability overlap leads because it is the hardest of these to
     * coincide by accident: two experiences composed from the same capabilities
     * are the same shape whatever their prose says.
     */
    private static final double CAPABILITY_WEIGHT = 0.40;
    private static final double INTENT_WEIGHT = 0.30;
    /**
     * The question's semantic similarity to the experience's meaning, from the
     * index (A3 ruling, 2026-09-12). Weighted as the intent factor is: it is the
     * same question asked a second way — by meaning rather than by shared
     * tokens — and neither way outranks the other by construction. Present
     * only when the index returned this candidate for the question.
     */
    private static final double SEMANTIC_WEIGHT = 0.30;
    private static final double PERSONA_WEIGHT = 0.15;
    private static final double PRINCIPLE_WEIGHT = 0.15;

    private ExperienceSimilarity() {
    }

    /**
     * Compares a candidate against a question and an optional structural
     * profile drawn from a reference experience.
     *
     * @param question   free text, or null when the caller gave only a reference
     * @param capabilities capability registry ids the caller is composing from
     * @param personas   persona codes in scope
     * @param principles Constitution principle codes in scope
     * @return the factor breakdown; {@link #score(Map)} combines it
     */
    public static Map<String, Double> factors(ExperienceVersion candidate, String question,
                                              Collection<String> capabilities,
                                              Collection<String> personas,
                                              Collection<String> principles) {
        return factors(candidate, question, null, capabilities, personas, principles);
    }

    /**
     * @param semanticSimilarity the index's similarity between the question and
     *                           this candidate's semantic document, or null when
     *                           the index did not return it (or there is no
     *                           question). Null is absence, not zero: a
     *                           candidate the semantic leg never saw has not
     *                           scored badly on meaning, it was not compared on it
     */
    public static Map<String, Double> factors(ExperienceVersion candidate, String question,
                                              Double semanticSimilarity,
                                              Collection<String> capabilities,
                                              Collection<String> personas,
                                              Collection<String> principles) {
        // Only dimensions the caller gave something to compare on. A factor is
        // absent rather than zero when there was nothing to compare: an agent
        // that has not chosen its capabilities yet has not scored zero on
        // capability overlap, it has asked a question that does not involve it.
        var factors = new LinkedHashMap<String, Double>();
        if (!isEmpty(capabilities)) {
            factors.put("capabilityOverlap", overlap(capabilities, candidate.getCapabilityRefs()));
        }
        if (question != null && !question.isBlank()) {
            factors.put("intentSimilarity", TextSimilarity.jaccard(question, describe(candidate)));
            if (semanticSimilarity != null) {
                factors.put("semanticSimilarity", semanticSimilarity);
            }
        }
        if (!isEmpty(personas)) {
            factors.put("personaOverlap", overlap(personas, candidate.getPersonaCodes()));
        }
        if (!isEmpty(principles)) {
            factors.put("principleOverlap", overlap(principles, candidate.getPrincipleCodes()));
        }
        return factors;
    }

    /**
     * The weighted mean over the dimensions that were actually compared.
     *
     * <p>Normalised rather than summed, and the difference matters. A plain
     * summation caps a text-only query at the intent weight, so a perfect
     * verbal match scores 0.30 and falls under any threshold set for a
     * structural one — the caller is penalised for information they did not
     * have. Dividing by the weights in play makes the score mean the same
     * thing however much was supplied: how alike on what could be examined.
     */
    public static double score(Map<String, Double> factors) {
        var weighted = 0.0;
        var applicable = 0.0;
        for (var entry : factors.entrySet()) {
            var weight = weightOf(entry.getKey());
            weighted += weight * entry.getValue();
            applicable += weight;
        }
        return applicable == 0.0 ? 0.0 : weighted / applicable;
    }

    private static double weightOf(String factor) {
        return switch (factor) {
            case "capabilityOverlap" -> CAPABILITY_WEIGHT;
            case "intentSimilarity" -> INTENT_WEIGHT;
            case "semanticSimilarity" -> SEMANTIC_WEIGHT;
            case "personaOverlap" -> PERSONA_WEIGHT;
            case "principleOverlap" -> PRINCIPLE_WEIGHT;
            default -> 0.0;
        };
    }

    private static boolean isEmpty(Collection<String> codes) {
        return codes == null || codes.isEmpty();
    }

    /**
     * The text an experience is matched on: what it is for and what it is meant
     * to leave behind, never its capability list. The capability list is
     * compared as a set by {@code capabilityOverlap}, and letting it also feed
     * the text score would count the same evidence twice.
     */
    private static String describe(ExperienceVersion version) {
        return String.join(" ",
                version.getName(),
                version.getIntent(),
                version.getDesiredHumanOutcome(),
                version.getDesiredBusinessOutcome(),
                version.getTrigger() == null ? "" : version.getTrigger());
    }

    /**
     * Jaccard overlap of two code sets, case-insensitively.
     *
     * <p>Zero when either side is empty — the honest answer. An experience that
     * has not been composed yet is not similar to everything; it is a
     * comparison there is nothing to make.
     */
    private static double overlap(Collection<String> left, List<String> right) {
        if (left == null || left.isEmpty() || right == null || right.isEmpty()) {
            return 0.0;
        }
        var leftSet = normalize(left);
        var rightSet = normalize(right);
        var intersection = new HashSet<>(leftSet);
        intersection.retainAll(rightSet);
        var union = new HashSet<>(leftSet);
        union.addAll(rightSet);
        return union.isEmpty() ? 0.0 : (double) intersection.size() / union.size();
    }

    private static HashSet<String> normalize(Collection<String> codes) {
        var normalized = new HashSet<String>();
        for (var code : codes) {
            if (code != null && !code.isBlank()) {
                normalized.add(code.trim().toLowerCase(java.util.Locale.ROOT));
            }
        }
        return normalized;
    }
}
