package com.isc.edrak.resonance;

import java.util.List;

/**
 * The geometry of a conversation and a candidate experience, measured without
 * being collapsed into a score (WNN-inspired, Architect Team, 2026-10-01).
 *
 * <h2>Why this exists</h2>
 *
 * <p>Production retrieval asks one question of one pair of vectors: is the
 * current turn pointing roughly the same way as this stored experience. The
 * Gainz incident showed what that throws away. The experiences in the index sit
 * inside a dense common cone — 95% of mutually unrelated pairs already exceeded
 * the floor that was supposed to separate them — so direction alone cannot say
 * whether a candidate is a precedent or a neighbour by accident.
 *
 * <p>The WNN work found that direction and radius carry <em>different</em>
 * information: Sprint 19's double dissociation had direction dominating
 * membership and radius dominating compositional load. Collapsing them to one
 * cosine is exactly the folding that experiment warned against. So nothing here
 * returns a relevance number. It returns the measurements, separately, and
 * something else decides what they mean — for now, nobody: this runs in
 * shadow.
 *
 * <h2>Radius, and why it is not where the second dimension lives</h2>
 *
 * <p>The obvious reading of the WNN result is "use angle and radius". Measured
 * against the live plane on 1 October, <strong>that does not work here, and the
 * reason is instructive.</strong> BGE-M3 returns unit vectors — the stored
 * norms are 1.0 to within 1.3e-8 — so the magnitude was discarded at the
 * encoder. For unit vectors {@code ‖E − P‖² = 2 − 2·cos(P,E)} identically, and
 * that identity held against every stored point to 3.6e-9. The radius of a
 * displacement in this space <em>is</em> its angle, written differently. It is
 * not a second dimension and no amount of weighting will make it one.
 *
 * <p>This is the sensory encoding problem the WNN work ran into from the other
 * side: a perception layer that normalises has already thrown away the
 * magnitude a later stage wanted. Radius has to come from a structure that
 * still has one. Two do, and both were measured:
 *
 * <ul>
 *   <li><strong>Local density</strong> — how crowded the candidate's own region
 *       is. Correlation with the query angle: r = −0.027. Genuinely
 *       independent, and it explains the Gainz false positive, which sat in the
 *       second-densest region of the plane.</li>
 *   <li><strong>Internal dispersion</strong> — how far an experience's own
 *       facets sit from each other, which the current projection destroys by
 *       concatenating six fields into one string before embedding. r = +0.654
 *       with the query angle, so partly redundant and partly new, and it
 *       explains the other false positive: the most internally incoherent
 *       experience in the store was top-ranked on a meta-question, because an
 *       object about nothing in particular is near everything.</li>
 * </ul>
 *
 * <h2>Displacement, not position</h2>
 *
 * <p>The second idea, and the more interesting one. Instead of comparing the
 * turn to the experience, compare how each of them <em>moves away from the
 * session's purpose</em>:
 *
 * <pre>
 *   Δ_session    = S − P     where the conversation has travelled from its purpose
 *   Δ_experience = E − P     where this experience sits relative to that purpose
 * </pre>
 *
 * <p>The question becomes: is this experience moving through semantic space the
 * way this conversation is moving? A meta-question like "give me the shape of
 * the experience" barely moves the conversation's displacement at all, however
 * much its isolated words resonate with stored prose — which is precisely the
 * case production got wrong.
 *
 * <h2>What is deliberately not done</h2>
 *
 * <p>The accumulated session state is <strong>not</strong> averaged into one
 * vector before use. The WNN composition result was that collapsing at the
 * sensory layer destroyed structure that later stages needed, and a single
 * summary embedding of purpose + conversation + turn would be the same
 * bottleneck wearing different clothes. The turns are kept as a set and the
 * resonance is reported over the distribution. The collapsed variant is
 * computed too — labelled as such — so that the experiment can say whether
 * collapsing costs anything here rather than assuming it does.
 *
 * <p>A pure function of vectors, like {@code ExperienceSimilarity} beside it,
 * and for the same reason: this is the part most likely to be argued with, and
 * it should be arguable without a database.
 */
public final class GeometricField {

    private GeometricField() {
    }

    /**
     * Every measurement, none of them combined.
     *
     * @param semanticDirection      cos(Q, E) — what production already scores: the current
     *                               turn against the experience. Here for comparison only
     * @param purposeDirection       cos(P, E) — does the experience point where the
     *                               conversation said it was going, before any turn was taken
     * @param trajectoryDirection    cos(S − P, E − P) over the preserved turn set, best match:
     *                               does this experience move away from the purpose the way the
     *                               conversation has
     * @param trajectoryMedian       the same over the whole set, at the middle — a single turn
     *                               that happens to resonate cannot carry this one
     * @param trajectoryCollapsed    cos(mean(S) − P, E − P): the same measure after averaging
     *                               the turns first. Recorded to test the bottleneck, not to use
     * @param stimulusDisplacement   cos(Q − P, E − P) — how the latest thing said moves relative
     *                               to the purpose, against how the experience does
     * @param neighbourhoodDensity   how crowded the candidate's own region of the plane is:
     *                               its mean similarity to its nearest neighbours, computed
     *                               without reference to the query. <strong>The one measure here
     *                               so far that is genuinely independent of the angle</strong> —
     *                               measured correlation with {@code cos(Q,E)} on the Gainz turn
     *                               was r = −0.027. A candidate in a crowded region is near
     *                               everything, so being near it carries little information, and
     *                               the Gainz false positive sat in the second-densest region of
     *                               the whole plane
     * @param experienceRadius       ‖E − P‖ — how far the experience sits from the purpose.
     *                               <strong>Measured redundant.</strong> See the note on radius
     *                               in the class comment: in a normalised space this is a
     *                               restatement of {@code purposeDirection}, not a second
     *                               dimension. Recorded so the redundancy stays visible
     * @param sessionRadius          ‖mean(S) − P‖ — how far the conversation has travelled
     * @param radiusRatio            experienceRadius / sessionRadius, or NaN when the
     *                               conversation has not moved. Scale structure, kept apart
     *                               from direction on purpose
     * @param turnsConsidered        how many human turns the session state was built from
     */
    public record Field(
            double semanticDirection,
            double purposeDirection,
            double neighbourhoodDensity,
            double trajectoryDirection,
            double trajectoryMedian,
            double trajectoryCollapsed,
            double stimulusDisplacement,
            double experienceRadius,
            double sessionRadius,
            double radiusRatio,
            int turnsConsidered) {
    }

    /**
     * Measures one candidate against one conversation.
     *
     * @param purpose    P, the session's stated purpose, embedded
     * @param turns      S, the conversation's human turns, each embedded and
     *                   <strong>kept separate</strong>; may be empty
     * @param turn       Q, the turn that triggered this retrieval
     * @param experience E, the candidate experience's stored vector
     */
    public static Field measure(float[] purpose, List<float[]> turns, float[] turn, float[] experience) {
        return measure(purpose, turns, turn, experience, Double.NaN);
    }

    /**
     * @param neighbourhoodDensity the candidate's local crowding, computed by the caller from the
     *                             plane. NaN when the plane was not available to measure it
     */
    public static Field measure(float[] purpose, List<float[]> turns, float[] turn, float[] experience,
                                double neighbourhoodDensity) {
        var deltaExperience = minus(experience, purpose);
        var deltaStimulus = minus(turn, purpose);
        var experienceRadius = norm(deltaExperience);

        // The preserved form: one displacement per turn, kept as a distribution.
        var resonances = new double[turns == null ? 0 : turns.size()];
        for (var i = 0; i < resonances.length; i++) {
            resonances[i] = cosine(minus(turns.get(i), purpose), deltaExperience);
        }
        var best = resonances.length == 0 ? Double.NaN : max(resonances);
        var median = resonances.length == 0 ? Double.NaN : median(resonances.clone());

        // The collapsed form, for comparison only: average first, then measure.
        var collapsed = turns == null || turns.isEmpty() ? null : mean(turns);
        var deltaSession = collapsed == null ? null : minus(collapsed, purpose);
        var collapsedResonance = deltaSession == null ? Double.NaN : cosine(deltaSession, deltaExperience);
        var sessionRadius = deltaSession == null ? Double.NaN : norm(deltaSession);

        return new Field(
                cosine(turn, experience),
                cosine(purpose, experience),
                neighbourhoodDensity,
                best,
                median,
                collapsedResonance,
                cosine(deltaStimulus, deltaExperience),
                experienceRadius,
                sessionRadius,
                sessionRadius == 0.0 || Double.isNaN(sessionRadius) ? Double.NaN : experienceRadius / sessionRadius,
                resonances.length);
    }

    static double cosine(float[] left, float[] right) {
        if (left == null || right == null) {
            return Double.NaN;
        }
        var n = Math.min(left.length, right.length);
        double dot = 0, leftNorm = 0, rightNorm = 0;
        for (var i = 0; i < n; i++) {
            dot += (double) left[i] * right[i];
            leftNorm += (double) left[i] * left[i];
            rightNorm += (double) right[i] * right[i];
        }
        if (leftNorm == 0 || rightNorm == 0) {
            // A zero displacement has no direction. NaN rather than 0: "it did
            // not move" is not "it moved the opposite way", and an experiment
            // that cannot tell those apart will draw the wrong conclusion.
            return Double.NaN;
        }
        return dot / (Math.sqrt(leftNorm) * Math.sqrt(rightNorm));
    }

    static float[] minus(float[] left, float[] right) {
        if (left == null || right == null) {
            return null;
        }
        var n = Math.min(left.length, right.length);
        var out = new float[n];
        for (var i = 0; i < n; i++) {
            out[i] = left[i] - right[i];
        }
        return out;
    }

    static float[] mean(List<float[]> vectors) {
        if (vectors == null || vectors.isEmpty()) {
            return null;
        }
        var n = vectors.getFirst().length;
        var out = new float[n];
        for (var vector : vectors) {
            for (var i = 0; i < Math.min(n, vector.length); i++) {
                out[i] += vector[i];
            }
        }
        for (var i = 0; i < n; i++) {
            out[i] /= vectors.size();
        }
        return out;
    }

    static double norm(float[] vector) {
        if (vector == null) {
            return Double.NaN;
        }
        double sum = 0;
        for (var value : vector) {
            sum += (double) value * value;
        }
        return Math.sqrt(sum);
    }

    private static double max(double[] values) {
        var best = Double.NEGATIVE_INFINITY;
        for (var value : values) {
            if (!Double.isNaN(value) && value > best) {
                best = value;
            }
        }
        return best == Double.NEGATIVE_INFINITY ? Double.NaN : best;
    }

    private static double median(double[] values) {
        java.util.Arrays.sort(values);
        var usable = 0;
        for (var value : values) {
            if (!Double.isNaN(value)) {
                usable++;
            }
        }
        if (usable == 0) {
            return Double.NaN;
        }
        return usable % 2 == 1 ? values[usable / 2] : (values[usable / 2 - 1] + values[usable / 2]) / 2.0;
    }
}
