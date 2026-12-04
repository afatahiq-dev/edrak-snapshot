package com.isc.edrak.semantic.bilingual;

/**
 * Whether a machine translation has stopped being a translation.
 *
 * <p>Found on staging, 6 October 2026, and measured there by hand. The
 * composed semantic text of {@code KN-00000016} is 1,423 characters, 945 of
 * them Latin letters against 74 Arabic, so the composition translates it
 * en&rarr;ar. The translator answered 200 with 974 characters whose tail is
 * {@code " - و - و - و - "} repeated to the end: 382 output tokens, of which
 * {@code و} is 177 and {@code -} is 92. The composition averaged that into the
 * stored vector at weight 0.5, so half of that entry's vector is noise and it
 * cannot be retrieved reliably in either language. The translator is
 * deterministic — re-running it today reproduces the same output exactly,
 * which is how these numbers were taken.
 *
 * <p>That failure is why the gate counts repeating <em>cycles</em> rather than
 * repeating tokens. The first version of this class counted tokens, and
 * <strong>it missed {@code KN-00000016} entirely</strong>: its longest run of
 * one token is <strong>1</strong>, because the loop alternates, and its
 * expansion is <strong>1.76</strong>, well inside the honest range, because
 * this translator truncates long inputs rather than running away with them.
 * Counting the two-token cycle {@code و 2،} instead measures
 * <strong>85</strong>.
 *
 * <p>The thresholds come from 82 real translations of the whole governed store
 * — every knowledge, experience, principle and persona version, composed
 * exactly as the projector composes them and translated in the direction the
 * composition would choose. Three of the 82 are degenerate: the one above, one
 * ending in 240 consecutive {@code .} tokens, and one repeating {@code c.}
 * seven times. The gate convicts all three and none of the other 79, whose
 * worst cycle is 2.
 *
 * <p>A third signal was tried and <strong>withdrawn</strong>, and it is worth
 * saying why, because it is the obvious one to reach for: how much of the
 * output a single token occupies. It cannot be made safe at any threshold,
 * because the populations are rank-inverted. {@code KN-00000016} sits at
 * <strong>0.463</strong>, while an honest list of sixteen dealers, and an
 * honest {@code Area: reserved. Area: available.} row repeated down a column,
 * both sit at <strong>0.500</strong>. Any threshold low enough to catch the
 * real failure convicts both of those, and they are ordinary shapes in this
 * record. Cycle period succeeds exactly where that fails: those two shapes
 * repeat with period four, or repeat nothing consecutively at all.
 *
 * <p>What this class is for: deciding whether a translation is fit to be
 * averaged into a vector. It does not repair anything and does not judge
 * translation quality — a clumsy translation still carries the meaning across
 * languages, which is all the composition needs. The only thing caught is
 * output that has stopped being language.
 *
 * <p>The false positive remains the expensive direction: rejecting a good
 * translation drops a text back to one language and degrades cross-language
 * recall exactly as ADR-043 described. So every threshold below sits outside
 * the measured range of honest text rather than at its edge, and
 * {@link #reasonFor} names the signal that fired so a rejection can be counted
 * by cause instead of disappearing into a total.
 */
public final class DegenerateTranslation {

    /** Which signal convicted a translation. Reported so a false positive is diagnosable. */
    public enum Reason {

        /** Nothing came back, or only whitespace. */
        ABSENT,

        /** A one- or two-token cycle repeated past {@link #LONGEST_RUN}. */
        REPETITION,

        /** The output is a multiple of its source — see {@link #RUNAWAY_EXPANSION}. */
        PADDING
    }

    /**
     * How many times a cycle may repeat back-to-back before the output has
     * stopped being language.
     *
     * <p>Four. Across the 79 honest translations the worst cycle observed was
     * <strong>two</strong>, and none reached three; the three degenerate ones
     * measured 240, 85 and 7. Counted in cycles rather than tokens so the
     * number means the same thing at either period. Scale-free, so it needs no
     * minimum length — which matters, because the shortest collapse that has to
     * be caught ({@code Push. Push. Push. Push. Push. Push.}) is six tokens
     * long and a floor would hide it.
     */
    static final int LONGEST_RUN = 4;

    /**
     * How much longer than its source a translation may get.
     *
     * <p>Three times. The honest maximum measured was 2.14 — a percent sign
     * legitimately becoming three Arabic words — with the 95th percentile at
     * 1.5. This is the only signal that catches a runaway loop which pads the
     * output with varied text, where no single token dominates and nothing
     * repeats consecutively: the worst such output measured sat at 6.94 while
     * scoring 0.169 on crowding and 1 on repetition.
     */
    static final double RUNAWAY_EXPANSION = 3.0;

    /**
     * How long the output must be before a ratio means anything.
     *
     * <p>Thirty tokens. Expansion is a ratio, and on a short output it is not
     * a measurement: a four-token Arabic status row becoming twelve English
     * tokens is exactly 3.0, and {@code السجل} becoming a twelve-word sentence
     * is 12.0. Both are honest, and both were convicted by an earlier version
     * of this class that had no floor.
     *
     * <p>A real collapse, by contrast, is long in absolute terms — the two
     * found in the store are 382 and 243 tokens. So the ratios are consulted
     * only once the output is long enough for them to be about the model
     * failing rather than about two languages differing.
     *
     * <p>The cycle gate is exempt from this floor by design: it is a count,
     * not a ratio, and it is the only signal that works on a short output.
     */
    static final int TOO_SHORT_TO_WEIGH = 30;

    private DegenerateTranslation() {
    }

    /**
     * Whether this translation should be kept out of the vector.
     *
     * <p>Needs the source as well, because expansion is a ratio and the length
     * of the answer alone says nothing. Null or blank answers true: a
     * translation that is not there is not one to average, and the caller's
     * existing fallback for a missing translation is the same path this wants.
     */
    public static boolean looksCollapsed(String source, String translation) {
        return reasonFor(source, translation) != null;
    }

    /**
     * Why this translation is unfit, or {@code null} if it is fit to average.
     *
     * <p>Separate from {@link #looksCollapsed} so a caller can count rejections
     * by cause. A guard that only reports a total cannot be told apart from a
     * guard that is wrong.
     */
    public static Reason reasonFor(String source, String translation) {
        if (translation == null || translation.isBlank()) {
            return Reason.ABSENT;
        }
        var out = translation.trim().split("\\s+");
        if (longestCycle(out) >= LONGEST_RUN) {
            return Reason.REPETITION;
        }
        if (out.length < TOO_SHORT_TO_WEIGH) {
            return null;
        }
        if (source == null || source.isBlank()) {
            return null;
        }
        var in = source.trim().split("\\s+");
        return (double) out.length / in.length >= RUNAWAY_EXPANSION ? Reason.PADDING : null;
    }

    /**
     * The longest stretch of one token repeated consecutively.
     *
     * <p>Case-folded, because a loop that alternates case is the same loop.
     * Punctuation is kept: one of the two real failures repeats a
     * punctuation-class token, and stripping it would hide that case.
     */
    static int longestRun(String[] tokens) {
        return longestCycleOfPeriod(tokens, 1);
    }

    /**
     * The longest consecutive repetition of a one- or two-token cycle.
     *
     * <p>This is the gate. A one-token cycle is a plain run; a two-token cycle
     * is what {@code KN-00000016} is — {@code و 2، و 2، و 2،} eighty-five times,
     * where no two <em>consecutive</em> tokens are ever equal and a plain run
     * therefore measures 1. Generalising the period is a strict superset of the
     * run it replaces: it can only convict more, and on the 82 measured
     * translations it convicts nothing more that is honest.
     *
     * <p>Period stops at two, and that bound is the whole reason this is safe.
     * An honest enumerated row — {@code Area: reserved. Area: available.} over
     * and over — repeats with period four, and a list of sixteen dealers
     * repeats nothing consecutively at all. Both stay clear. Going to period
     * four would convict the first of them, which is ordinary content here.
     */
    static int longestCycle(String[] tokens) {
        return Math.max(longestCycleOfPeriod(tokens, 1), longestCycleOfPeriod(tokens, 2));
    }

    /**
     * How many times a cycle of {@code period} tokens repeats back-to-back, at
     * the most. Counted in cycles, not tokens, so the threshold means the same
     * thing at either period.
     */
    private static int longestCycleOfPeriod(String[] tokens, int period) {
        var longest = 1;
        for (var start = 0; start + period < tokens.length; start++) {
            var repeats = 1;
            var at = start;
            while (at + period < tokens.length && sameCycle(tokens, at, at + period, period)) {
                repeats++;
                at += period;
            }
            longest = Math.max(longest, repeats);
        }
        return longest;
    }

    private static boolean sameCycle(String[] tokens, int left, int right, int period) {
        for (var i = 0; i < period; i++) {
            if (right + i >= tokens.length || !tokens[left + i].equalsIgnoreCase(tokens[right + i])) {
                return false;
            }
        }
        return true;
    }

    /** Output tokens per source token. Above {@link #RUNAWAY_EXPANSION} the model is padding. */
    static double expansionOf(String source, String translation) {
        if (source == null || source.isBlank() || translation == null || translation.isBlank()) {
            return 0;
        }
        return (double) translation.trim().split("\\s+").length / source.trim().split("\\s+").length;
    }
}
