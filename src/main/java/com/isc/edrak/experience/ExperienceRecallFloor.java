package com.isc.edrak.experience;

import com.isc.edrak.semantic.BackgroundStatus;
import com.isc.edrak.semantic.NoiseCalibration;
import com.isc.edrak.semantic.SemanticFloor;
import com.isc.edrak.semantic.TextScript;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What a candidate has to clear to be returned by similar-experience recall,
 * and where that bar came from.
 *
 * <h2>History, briefly</h2>
 *
 * <ul>
 *   <li><b>Until 12 October:</b> a blended {@link ExperienceSimilarity#score}
 *       of at least {@link #BLEND_FLOOR}, calibrated under the hashing
 *       placeholder. Under a real model every question returned every
 *       experience.</li>
 *   <li><b>12 October (PR #67):</b> the cosine had to exceed the corpus
 *       median — the lower of the experience plane's and the stratified whole
 *       index's median pairwise cosine. On production (15 October, 3-large) that
 *       median was 0.2241, pulled down by the Arabic-to-English strata, while an
 *       Arabic question meets any Arabic experience at 0.19–0.38: a takaful
 *       question returned an advertising marketplace (0.239).</li>
 *   <li><b>15 October, first two attempts (ADR-063):</b> a bar read from the
 *       question's own cosines over the experience plane. On EdrakDev, where most
 *       experiences are merchant onboarding, the onboarding question's
 *       "background" was its own neighbourhood (bar 0.8601) and Merchant
 *       Onboarding was refused.</li>
 * </ul>
 *
 * <p>The lesson of all three: any background drawn from ISC's own corpus fails,
 * because a domain repository is concentrated by design and production is
 * bilingual by design.
 *
 * <h2>The rule (ADR-063)</h2>
 *
 * <p>The semantic factor must exceed the <strong>noise floor</strong> for the
 * pair of scripts (question, candidate): the 99th percentile of the cosines
 * between known-unrelated business intents under this embedding profile, in a
 * shipped calibration set independent of ISC's memory
 * ({@link NoiseCalibration}). Arabic question against Arabic experience is held
 * to the Arabic–Arabic floor, an English question against an Arabic
 * experience to the English–Arabic one, and a text of mixed script to the
 * strictest. Nothing about the floor moves when ISC's corpus grows or
 * concentrates.
 *
 * <p>The corpus median is still read and recorded, and no longer decides: in a
 * concentrated corpus it sits inside the cluster of right answers (0.3702 on
 * EdrakDev), and cross-lingually it is a same-language statistic applied to a
 * cross-language cosine. Distinctiveness, not relevance (R-A3): clearing the
 * noise floor says the meaning is not noise, never that it answers.
 *
 * <h2>What the floor applies to</h2>
 *
 * <ul>
 *   <li><b>A candidate whose cosine clears its floor</b> is scored as it always
 *       was: the full blend against {@link #BLEND_FLOOR}.</li>
 *   <li><b>A candidate whose cosine does not</b>, or that the semantic leg did
 *       not return while it returned others, has both question factors counted
 *       as zero, keeping their weight: word overlap cannot rescue noise, and
 *       only structure the caller supplied (capabilities, personas, principles,
 *       a reference experience) can carry it.</li>
 *   <li><b>No semantic evidence at all</b> (no question, a capability-only
 *       query, the index down) scores exactly as before
 *       ({@link Source#NO_SEMANTIC_EVIDENCE}).</li>
 *   <li><b>No calibration</b> (the vendor down while it was being taken):
 *       {@link Source#UNMEASURED}, the cosine is set aside and the lexical and
 *       structural factors alone must clear {@link #BLEND_FLOOR} (R-A4).</li>
 *   <li><b>The hashing placeholder</b> keeps the fixed blend floor it was
 *       calibrated on ({@link Source#FIXED}).</li>
 * </ul>
 *
 * <p>The returned score and factors are never altered; only admission changes.
 * Nothing about the floor is returned to a caller (section 17); it is
 * recorded in the EXPERIENCE_RECALLED audit detail by {@link #describe()}.
 *
 * @param source      which rule applied
 * @param calibration the noise floor's measurement; {@code null} unless a real model had a cosine to judge
 * @param queryScript the question's script
 * @param corpus      the corpus median, recorded and not decisive; {@code null} when not read
 */
public record ExperienceRecallFloor(Source source, NoiseCalibration.Calibration calibration,
                                    TextScript queryScript, SemanticFloor corpus) {

    /**
     * The floor on the blended score, kept from before. Returning everything
     * ordered by a near-zero score would make "nothing like this exists yet"
     * indistinguishable from "here is the closest thing".
     */
    public static final double BLEND_FLOOR = 0.10;

    static final String SEMANTIC = "semanticSimilarity";
    static final String INTENT = "intentSimilarity";

    /** Which rule a recall was held to. */
    public enum Source {
        /** The hashing placeholder: the blend floor alone, exactly as before. */
        FIXED,
        /** A real model, and no candidate carried a cosine: the blend floor alone, nothing to judge. */
        NO_SEMANTIC_EVIDENCE,
        /** The noise floor for each candidate's pair of scripts (ADR-063). */
        CALIBRATED,
        /** No calibration could be taken; the cosine is set aside and the other factors decide. */
        UNMEASURED
    }

    /** The hashing placeholder's rule: unchanged. */
    public static ExperienceRecallFloor fixed() {
        return new ExperienceRecallFloor(Source.FIXED, null, TextScript.NONE, null);
    }

    /** A real model with no semantic evidence in this recall: nothing to measure against. */
    public static ExperienceRecallFloor noSemanticEvidence() {
        return new ExperienceRecallFloor(Source.NO_SEMANTIC_EVIDENCE, null, TextScript.NONE, null);
    }

    /**
     * The rule under a real model with a cosine to judge.
     *
     * @param calibration the noise floor; {@code null} or unmeasured means {@link Source#UNMEASURED}
     * @param question    the question the cosines were taken for
     * @param corpus      the corpus median, for the record; may be {@code null}
     */
    public static ExperienceRecallFloor calibrated(NoiseCalibration.Calibration calibration, String question,
                                                   SemanticFloor corpus) {
        var source = calibration != null && calibration.measured() ? Source.CALIBRATED : Source.UNMEASURED;
        return new ExperienceRecallFloor(source, calibration, TextScript.of(question), corpus);
    }

    /** The cosine a candidate of this script must exceed; {@code NaN} unless {@link Source#CALIBRATED}. */
    public double semanticFloorFor(TextScript candidate) {
        return source == Source.CALIBRATED ? calibration.floor(queryScript, candidate) : Double.NaN;
    }

    /** Whether a candidate with this factor breakdown, written in this script, is returned. */
    public boolean admits(Map<String, Double> factors, TextScript candidate) {
        if (source == Source.FIXED || source == Source.NO_SEMANTIC_EVIDENCE) {
            return ExperienceSimilarity.score(factors) >= BLEND_FLOOR;
        }
        if (source == Source.UNMEASURED) {
            var kept = new LinkedHashMap<>(factors);
            kept.remove(SEMANTIC);
            return ExperienceSimilarity.score(kept) >= BLEND_FLOOR;
        }
        var semantic = factors.get(SEMANTIC);
        if (semantic != null && semantic > semanticFloorFor(candidate)) {
            return ExperienceSimilarity.score(factors) >= BLEND_FLOOR;
        }
        // Below the noise floor, or not returned by a leg that returned others.
        // Both question factors count as zero and keep their weight: the blend
        // can only fall, so only the caller's structure can carry the candidate.
        var zeroed = new LinkedHashMap<>(factors);
        zeroed.put(SEMANTIC, 0.0);
        if (zeroed.containsKey(INTENT)) {
            zeroed.put(INTENT, 0.0);
        }
        return ExperienceSimilarity.score(zeroed) >= BLEND_FLOOR;
    }

    /**
     * The record of this rule for the audit detail: enough to reconstruct why
     * each returned experience cleared it. Never returned to a caller.
     */
    public Map<String, Object> describe() {
        var detail = new LinkedHashMap<String, Object>();
        detail.put("source", source.name());
        detail.put("blendFloor", BLEND_FLOOR);
        if (source == Source.CALIBRATED || source == Source.UNMEASURED) {
            detail.put("queryScript", queryScript.name());
        }
        if (calibration != null) {
            detail.put("noiseFloor", calibration.describe());
        }
        if (corpus != null) {
            // The PR #67 corpus median, recorded beside the decision so the two
            // can be compared; it no longer decides (ADR-063).
            if (corpus.measured()) {
                detail.put("corpusFloor", corpus.value());
            }
            detail.put("corpusFloorSource", corpus.source().name());
            var plane = corpus.planeMeasurement();
            detail.put("experiencePlaneStatus",
                    plane == null ? BackgroundStatus.UNAVAILABLE.name() : plane.status().name());
            var basis = corpus.basis();
            if (basis != null) {
                detail.put("basisPoints", basis.points());
                detail.put("basisPairs", basis.pairs());
            }
        }
        return detail;
    }
}
