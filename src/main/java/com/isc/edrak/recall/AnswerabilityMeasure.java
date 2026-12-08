package com.isc.edrak.recall;

import com.isc.edrak.semantic.EmbeddingProfile;
import com.isc.edrak.semantic.EmbeddingProvider;
import com.isc.edrak.semantic.SemanticFloor;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Step 14: does the best of what recall found actually bear on the question?
 *
 * <p>Two families of measure, chosen by the embedding profile and never mixed,
 * because they answer the question with different evidence.
 *
 * <p><strong>Term coverage</strong> (the placeholder-era measure, ADR ruling 2
 * of the activation sprint): of the question's significant terms, what share
 * appears in the candidate's text? Calibrated at 0.20 against the hashing
 * placeholder, and kept exactly as it was for that profile. It is a lexical
 * measure, and it is the right one for a lexical perception.
 *
 * <p><strong>Semantic contrast</strong> ({@value #SEMANTIC_VERSION}, Architecture
 * ruling A4/A1 of 2026-09-12): for a real semantic profile, does the best
 * candidate stand out from the rest of what the index found? An answer is
 * close to the question and the rest of the corpus is not; a question the
 * enterprise cannot answer is uniformly distant from everything, and its
 * nearest neighbour is merely the least distant. So the measure is the best
 * surviving candidate's similarity expressed in standard deviations above the
 * rest of the semantic pool, and the floor is the two-sigma outlier
 * convention. Nothing in it is a provider's: a cosine scale cancels out of a
 * z-score, so BGE-M3, Cohere, Voyage and OpenAI are measured by one rule with
 * one number that was not fitted to any of them. The ruling forbade deriving
 * the floor from observed scores, and none was: 2.0 is a statistical
 * convention, and the frozen answerable cases and hard-negative controls
 * <em>verify</em> it rather than set it.
 *
 * <h2>12 October 2026: the semantic floor decides, contrast is reported</h2>
 *
 * <p><strong>Owner direction, 2026-10-12, after the real-model install</strong>
 * (EdrakDev on openai/text-embedding-3-large via OpenRouter, 3072-d, cosine).
 * The history above stands as the record of what was ruled; this is what
 * changed and why. The TEMPORARY CALIBRATED BOOTSTRAP ruling on the coverage
 * floor ({@link RankingProperties#answerabilityFloor}) says not to tune during
 * an evaluation. Neither number is tuned here — 0.20 and 2.0 are unchanged —
 * what changed is which evidence decides, at the owner's direction and outside
 * any evaluation run.
 *
 * <p><em>The defect.</em> Contrast is purely relative, so it cannot tell a
 * peak from a ripple in a pool that is uniformly far away. Under 3-large
 * "what is the canteen menu on fridays" had a best knowledge cosine of 0.093
 * against a rest-of-pool mean of 0.054 and cleared two sigma: ANSWERED, with
 * merchant rules. All seven probe questions were ANSWERED, two of them
 * unanswerable.
 *
 * <p><em>The floor</em> ({@value #FLOOR_VERSION}). Under a real model the best
 * survivor's raw cosine must exceed the corpus's own background: the lower of
 * the knowledge plane's median pairwise cosine (once that plane is measured)
 * and the whole index's stratified median — the statistic and fallback order
 * of the experience floor, read through the shared {@link SemanticFloor} so the
 * two cannot drift. The justification is the experience floor's: an answer is
 * nearer the question than two stored objects of this corpus ordinarily sit to
 * each other, and a document-to-document median is a conservative bar for a
 * shorter, differently embedded question. Measured on EdrakDev (5 knowledge,
 * 2 experiences, 8 principles; best raw query-to-knowledge cosine):
 *
 * <pre>
 *   background  3-large: knowledge plane 0.503 (not yet measurable: 5 &lt; 30)
 *                        stratified whole index 0.379             → floor 0.379
 *               BGE-M3:  knowledge plane 0.607, stratified 0.517  → floor 0.517
 *
 *   3-large question                                          best   verdict
 *     when do we check who a merchant really is               0.625  answer
 *     how often must merchant ID documents be refreshed       0.675  answer
 *     which merchants need extra scrutiny for money laund.    0.60   answer
 *     (ar) when do we verify the merchant's identity          0.475  answer
 *     (ar) high-risk merchants and enhanced due diligence     0.45   answer
 *     merchant delivery SLA and cold chain temperature rules  0.27   refuse (rest mean 0.23)
 *     what is the canteen menu on fridays                     0.093  refuse (rest mean 0.054)
 *     how do I reset my laptop password                       0.093  refuse
 * </pre>
 *
 * <p>The weakest answer clears 0.379 by 0.07 and the nearest refusal is under
 * it by 0.11. Nothing was fitted to these questions: the floor is the
 * statistic the experience floor already used, measured live.
 *
 * <p><em>How it combines with contrast: the floor replaces it.</em> Three
 * options were weighed against the same measurements.
 *
 * <ul>
 *   <li><b>(a) floor AND contrast</b> fixes the canteen case and keeps
 *       contrast's false refusal in a small, topically uniform corpus. Under
 *       BGE-M3 the Arabic identity-check question reached KN-1 at 0.627 — the
 *       right answer, 0.11 over that model's floor of 0.517 — and was refused
 *       at 1.54 sigma (rest mean 0.507, sd 0.078 over 4), because five
 *       merchant rules all sit near any merchant question. A floor that cannot
 *       repair that only ever refuses more.</li>
 *   <li><b>(c) floor OR contrast</b> admits whatever either admits, and
 *       contrast admits the canteen question at 0.093: the defect, kept.</li>
 *   <li><b>(b) the floor decides when it is measured</b> answers all five
 *       answerable questions under 3-large and the BGE-M3 Arabic one, and
 *       refuses all three unanswerable ones. Chosen. Contrast is still
 *       computed and returned beside the decision ({@link Evidence#contrast},
 *       with the pool mean and spread), so the within-pool view stays readable
 *       and the shadow record keeps its column; it no longer votes.</li>
 * </ul>
 *
 * <p>What (b) gives up, said plainly: a question landing among many objects
 * that all sit above the background is answered with the nearest of them,
 * where contrast might have said none stood out. That is the "adjacent
 * matter" limit below in another form; the floor no more reads than contrast
 * did.
 *
 * <p><em>When no background can be measured</em> (the whole index under its
 * minimum of 12 points or unsampleable, and the knowledge plane not measured
 * either): no cosine constant is applied, because a cosine has no absolute
 * meaning, and contrast is not trusted alone, because that is the defect. The
 * cosine is set aside as evidence and <b>term coverage decides</b>, against the
 * same coverage floor the hashing profile uses — a lexical measure whose
 * meaning does not depend on the embedding model, exactly as the experience
 * floor falls back to its lexical and structural blend. That is the safe
 * side: the canteen question shares no words with the corpus and is refused.
 * Its cost is that a cross-lingual question is refused in a corpus too small
 * to have a background, until it has one. A question with no significant
 * terms is refused on this path: term coverage would call it answered (the
 * hashing contract, kept there), and with the cosine set aside nothing else
 * has judged it.
 *
 * <h2>What no semantic measure here can do</h2>
 *
 * <p>It judges nearness, not comprehension. An object that is about an
 * adjacent matter — a chargeback-evidence rule beside a question about
 * returns — may clear the background exactly as an answer would.
 * Distinguishing "the enterprise holds the answer" from "the enterprise holds
 * something nearby" needs reading, which is the faculty C1 introduces, not A1.
 *
 * <p>A pool too small to carry a standard deviation falls back to term
 * coverage and records that it did, exactly as before; the background is not
 * consulted.
 *
 * <p>Lifecycle, authority, classification and authorization are untouched:
 * this decides only whether what survived those gates is presented as an
 * answer or withheld as noise. Semantic relevance can identify evidence; it
 * cannot create authority.
 */
public final class AnswerabilityMeasure {

    /**
     * The identity of the semantic contrast statistic, recorded in every A1
     * report beside the corpus hash and pinned by a test. Since 2026-10-12 it
     * is reported beside every semantic decision and decides none.
     */
    public static final String SEMANTIC_VERSION = "semantic-contrast/1";

    /** The corpus-relative floor that decides under a real model since 2026-10-12. */
    public static final String FLOOR_VERSION = "semantic-floor/1";

    /** The placeholder-era measure, for the placeholder profile. */
    public static final String COVERAGE_VERSION = "term-coverage/placeholder";

    /** The two-sigma outlier convention the reported contrast is read against. */
    static final double SUPPORT_FLOOR = 2.0;

    /** Fewer pool members than this and a standard deviation is not a measurement. */
    static final int MINIMUM_POOL = 4;

    private final double coverageFloor;

    public AnswerabilityMeasure(double coverageFloor) {
        this.coverageFloor = coverageFloor;
    }

    /**
     * The decision and everything that went into it, as returned to the
     * caller. Nothing here describes the corpus beyond what this caller's own
     * question reached (section 17): the pool is what the index returned under
     * this caller's filter, and of the background only the floor's value is
     * given. Where the floor came from, the background's statuses and its point
     * and pair counts are measured over every point of every clearance and
     * lifecycle, so they go to the KNOWLEDGE_RECALLED audit detail
     * ({@link #describe}) and never here: a floor source flipping from the
     * whole index to the plane, or a plane reported too small, would tell a
     * low-clearance caller how much memory exists that it cannot read.
     *
     * @param measure        which measure decided, by version
     * @param answerable     the decision
     * @param poolSize       semantic candidates the index returned for this question
     * @param bestObjectId   the surviving candidate with the highest semantic similarity
     * @param bestSimilarity its similarity
     * @param poolMean       mean similarity of the rest of the pool
     * @param poolStdDev     population standard deviation of the rest of the pool
     * @param support        the statistic compared with the floor: the best cosine for
     *                       the semantic floor, best term coverage for the lexical one
     * @param floor          what support had to exceed (semantic) or reach (coverage)
     * @param contrast       sigma of the best above the rest of the pool
     *                       ({@value #SEMANTIC_VERSION}), reported and not decisive;
     *                       {@code null} when not computed
     * @param reason         one sentence for a reader, naming the rule that decided
     */
    public record Evidence(
            String measure,
            boolean answerable,
            int poolSize,
            String bestObjectId,
            Double bestSimilarity,
            Double poolMean,
            Double poolStdDev,
            double support,
            double floor,
            Double contrast,
            String reason) {
    }

    /**
     * @param floor the knowledge plane's semantic floor, asked for only when a
     *              real model has a pool large enough for a semantic decision:
     *              the hashing and small-pool paths never consult the background
     */
    public Evidence evaluate(EmbeddingProfile profile, Map<UUID, Double> semanticPool,
                             List<ScoredCandidate> survivors, RecallIntent intent,
                             Supplier<SemanticFloor> floor) {
        if (survivors.isEmpty()) {
            return new Evidence(versionFor(profile), false, semanticPool.size(), null, null,
                    null, null, 0.0, floorFor(profile), null, "Nothing survived the gates.");
        }
        if (profile.provider() == EmbeddingProvider.HASHING) {
            return termCoverage(survivors, intent, semanticPool.size(),
                    "The hashing placeholder is a lexical perception; term coverage is its measure.");
        }
        if (semanticPool.size() < MINIMUM_POOL) {
            return termCoverage(survivors, intent, semanticPool.size(),
                    ("The semantic pool holds %d candidate(s), fewer than the %d a standard "
                            + "deviation needs; term coverage decided instead.")
                            .formatted(semanticPool.size(), MINIMUM_POOL));
        }
        return semanticFloor(semanticPool, survivors, intent, floor.get());
    }

    /**
     * The record of a decision for the KNOWLEDGE_RECALLED audit detail: the
     * evidence's numbers plus the floor's source, statuses and corpus sizes,
     * which is why this goes to the audit log and never to a caller.
     *
     * @param floor the floor that was read, or {@code null} if none was
     */
    public static Map<String, Object> describe(Evidence evidence, SemanticFloor floor) {
        var detail = new LinkedHashMap<String, Object>();
        detail.put("measure", evidence.measure());
        detail.put("answerable", evidence.answerable());
        detail.put("support", finiteOrText(evidence.support()));
        detail.put("threshold", finiteOrText(evidence.floor()));
        if (evidence.bestSimilarity() != null) {
            detail.put("bestSimilarity", evidence.bestSimilarity());
        }
        if (evidence.contrast() != null) {
            detail.put("contrastSigma", finiteOrText(evidence.contrast()));
            detail.put("contrastVersion", SEMANTIC_VERSION);
        }
        if (floor != null) {
            detail.put("semanticFloor", floor.describe());
        }
        return detail;
    }

    private static Object finiteOrText(double value) {
        return Double.isFinite(value) ? (Object) value : String.valueOf(value);
    }

    // ---------------------------------------------------------- semantic

    private Evidence semanticFloor(Map<UUID, Double> pool, List<ScoredCandidate> survivors,
                                   RecallIntent intent, SemanticFloor floor) {
        if (floor == null || !floor.measured()) {
            // No background: the cosine is set aside, never compared with a
            // constant and never trusted to contrast alone. See the class doc.
            // Why it could not be measured (a small corpus, an unsampleable
            // index) is the audit's to record, not the caller's to learn.
            var why = "No semantic floor was available, so the cosine is set aside";
            if (intent.terms().isEmpty()) {
                // Term coverage calls a question with no significant terms
                // answered, which is the hashing placeholder's own contract and
                // wrong here: with the cosine set aside, "what is this?" would
                // be ANSWERED with the nearest knowledge at any cosine. Nothing
                // is left that judged it, so it is refused.
                return new Evidence(COVERAGE_VERSION, false, pool.size(), null, null, null, null,
                        0.0, coverageFloor, null,
                        why + " and the question carried no significant terms for term coverage to "
                                + "judge; nothing supports an answer.");
            }
            var lexical = termCoverage(survivors, intent, pool.size(), why + "; term coverage decided instead.");
            return new Evidence(lexical.measure(), lexical.answerable(), lexical.poolSize(),
                    lexical.bestObjectId(), null, null, null, lexical.support(), lexical.floor(),
                    null, lexical.reason());
        }

        UUID bestId = null;
        var best = Double.NEGATIVE_INFINITY;
        for (var candidate : survivors) {
            var id = candidate.version().getEntry().getId();
            var similarity = pool.get(id);
            if (similarity != null && similarity > best) {
                best = similarity;
                bestId = id;
            }
        }
        if (bestId == null) {
            // Every survivor arrived lexically or through the graph and the
            // index placed none of them among its nearest. Under a semantic
            // profile that is no semantic support at all.
            return new Evidence(FLOOR_VERSION, false, pool.size(), null, null, null, null,
                    0.0, floor.value(), null,
                    "No surviving candidate is in the semantic pool, so the semantic evidence "
                            + "does not support any of them.");
        }

        var sum = 0.0;
        var count = 0;
        for (var entry : pool.entrySet()) {
            if (!entry.getKey().equals(bestId)) {
                sum += entry.getValue();
                count++;
            }
        }
        var mean = sum / count;
        var variance = 0.0;
        for (var entry : pool.entrySet()) {
            if (!entry.getKey().equals(bestId)) {
                var d = entry.getValue() - mean;
                variance += d * d;
            }
        }
        var stdDev = Math.sqrt(variance / count);
        double contrast;
        if (stdDev == 0.0) {
            // A perfectly flat rest of the pool: either everything is equally
            // irrelevant (best equals it: no contrast) or the best stands alone
            // above a uniform floor (contrast beyond any finite sigma).
            contrast = best > mean ? Double.POSITIVE_INFINITY : 0.0;
        } else {
            contrast = (best - mean) / stdDev;
        }

        var answerable = floor.clears(best);
        var verdict = answerable
                ? String.format(Locale.ROOT,
                        "%s decided: the best candidate's similarity %.3f is above the corpus background "
                                + "of %.3f, nearer the question than two stored objects ordinarily "
                                + "sit to each other.",
                        FLOOR_VERSION, best, floor.value())
                : String.format(Locale.ROOT,
                        "%s decided: the best candidate's similarity %.3f is not above the corpus "
                                + "background of %.3f: nearest, not an answer.",
                        FLOOR_VERSION, best, floor.value());
        var within = String.format(Locale.ROOT,
                " Within the pool it stands %.2f sigma above the rest (mean %.3f, sd %.3f over %d); "
                        + "%s is reported, not decisive.",
                contrast, mean, stdDev, count, SEMANTIC_VERSION);
        return new Evidence(FLOOR_VERSION, answerable, pool.size(), bestId.toString(), best,
                mean, stdDev, best, floor.value(), contrast, verdict + within);
    }

    // ------------------------------------------------------------ lexical

    /**
     * The placeholder-era measure, exactly as the activation sprint calibrated
     * it. Coverage rather than score, deliberately: a rank is a comparison
     * among candidates and says nothing about whether the winner is any good.
     * Matching is prefix-based on both sides so that the stemming the lexical
     * index already does is not contradicted here.
     */
    private Evidence termCoverage(List<ScoredCandidate> survivors, RecallIntent intent,
                                  int poolSize, String why) {
        if (intent.terms().isEmpty()) {
            return new Evidence(COVERAGE_VERSION, true, poolSize, null, null, null, null,
                    1.0, coverageFloor, null, why + " The question carried no significant terms.");
        }
        var best = 0.0;
        String bestId = null;
        for (var candidate : survivors) {
            var coverage = coverageOf(candidate, intent);
            if (coverage > best) {
                best = coverage;
                bestId = candidate.version().getEntry().getId().toString();
            }
        }
        var answerable = best >= coverageFloor;
        return new Evidence(COVERAGE_VERSION, answerable, poolSize, bestId, null, null, null,
                best, coverageFloor, null,
                why + String.format(Locale.ROOT, " Best term coverage %.2f against a floor of %.2f.",
                        best, coverageFloor));
    }

    /** The share of the question's significant terms this candidate meets; 1.0 when the question carries none. */
    static double coverageOf(ScoredCandidate candidate, RecallIntent intent) {
        if (intent.terms().isEmpty()) {
            return 1.0;
        }
        var version = candidate.version();
        var haystack = new StringBuilder()
                .append(' ').append(nullSafe(version.getTitle()))
                .append(' ').append(nullSafe(version.getContent()))
                .append(' ').append(String.join(" ", version.getDomainCodes()))
                .append(' ').append(String.join(" ", version.getConceptCodes()))
                .toString().toLowerCase(Locale.ROOT);
        var met = intent.terms().stream()
                .filter(term -> covers(haystack, term.toLowerCase(Locale.ROOT)))
                .count();
        return (double) met / intent.terms().size();
    }

    // ------------------------------------------------------------ each result

    /**
     * Mining checklist C-12: whether this one candidate bears on the question, by the measure that decided the
     * answer. The decision above is about the best candidate; an answer is then built from the candidates that each
     * clear the same floor, never filled to the limit from those that do not.
     * <ul>
     *   <li>{@value #FLOOR_VERSION}: its own cosine is above the floor. A candidate the semantic index did not find
     *       (admitted by the lexical arm or the graph alone) has no cosine and does not bear: one shared word is how a
     *       question about cold-chain temperatures reaches every merchant rule.</li>
     *   <li>{@value #COVERAGE_VERSION}: its own term coverage reaches the coverage floor.</li>
     * </ul>
     * The candidate that decided always bears, so an answered recall is never emptied by this.
     */
    public boolean bears(Evidence evidence, ScoredCandidate candidate, Map<UUID, Double> pool, RecallIntent intent) {
        return supportOf(evidence, candidate, pool, intent) != null;
    }

    /** What this candidate scored on the measure that decided, if it clears that measure's floor; null if not. */
    public Double supportOf(Evidence evidence, ScoredCandidate candidate, Map<UUID, Double> pool, RecallIntent intent) {
        if (evidence == null || !evidence.answerable()) {
            return null;
        }
        if (FLOOR_VERSION.equals(evidence.measure())) {
            var cosine = pool.get(candidate.version().getEntry().getId());
            return cosine != null && cosine > evidence.floor() ? cosine : null;
        }
        var coverage = coverageOf(candidate, intent);
        return coverage >= evidence.floor() ? coverage : null;
    }

    /** A term is met by a word sharing its first six characters, either way round. */
    private static boolean covers(String haystack, String term) {
        if (term.length() < 4) {
            return haystack.contains(' ' + term + ' ');
        }
        var stem = term.substring(0, Math.min(6, term.length()));
        return haystack.contains(stem);
    }

    private static String nullSafe(String value) {
        return value == null ? "" : value;
    }

    private static String versionFor(EmbeddingProfile profile) {
        return profile.provider() == EmbeddingProvider.HASHING ? COVERAGE_VERSION : FLOOR_VERSION;
    }

    /**
     * With nothing surviving no background is read, so a real model reports
     * no threshold (0.0) rather than a floor it never consulted.
     */
    private double floorFor(EmbeddingProfile profile) {
        return profile.provider() == EmbeddingProvider.HASHING ? coverageFloor : 0.0;
    }
}
