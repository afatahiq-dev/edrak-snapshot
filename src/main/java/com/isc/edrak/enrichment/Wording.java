package com.isc.edrak.enrichment;

import java.text.Normalizer;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Whether two pains are worded near-identically, cheaply: the share of words they have in common (token Jaccard),
 * after lowercasing and stripping punctuation, marks and the spellings Arabic writes one word in several ways.
 *
 * <p>Only to keep Helix from being asked the same thing twice (ADR-053 amendment 2): on 21–22 October 2026 Nawaar
 * filed hundreds of pains that differed by a word or a comma, and each was weighed on its own. It is not a judgement
 * of whether two pains are the same pain — that is a person's (merging, V070) — so it is deliberately strict.
 */
final class Wording {

    /** The share of words in common from which two statements are taken as worded alike. */
    static final double NEAR_IDENTICAL = 0.8;

    /** Diacritics and harakat, and the tatweel that only stretches a word: dropped, the word stays whole. */
    private static final Pattern MARKS = Pattern.compile("[\\p{M}\\u0640]+");
    /** Punctuation and symbols, Arabic's (، ؛ ؟ ٪) among them: they separate words. */
    private static final Pattern NOT_WORDS = Pattern.compile("[\\p{P}\\p{S}]+");
    private static final Pattern SPACE = Pattern.compile("\\s+");

    private Wording() {
    }

    /** Whether two statements share at least {@value #NEAR_IDENTICAL} of their words. Two empty ones do not. */
    static boolean nearIdentical(String a, String b) {
        return likeness(a, b) >= NEAR_IDENTICAL;
    }

    /** Words in common over words in either: 1 for the same words in any order, 0 when none is shared. */
    static double likeness(String a, String b) {
        var left = words(a);
        var right = words(b);
        if (left.isEmpty() || right.isEmpty()) {
            return 0;
        }
        var common = new HashSet<>(left);
        common.retainAll(right);
        var either = new HashSet<>(left);
        either.addAll(right);
        return (double) common.size() / either.size();
    }

    /**
     * The words of a statement, as compared: compatibility-normalised (so Arabic presentation forms read as the
     * letters they are), lowercased, without diacritics, harakat or punctuation; the alef written with a hamza, a
     * madda or a wasla read as a bare alef, the alef maqsura as ya and the ta marbuta as ha, which people write
     * interchangeably.
     */
    static Set<String> words(String statement) {
        if (statement == null || statement.isBlank()) {
            return Set.of();
        }
        var folded = Normalizer.normalize(statement, Normalizer.Form.NFKD);
        folded = MARKS.matcher(folded).replaceAll("").toLowerCase(Locale.ROOT)
                .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا').replace('ٱ', 'ا')
                .replace('ى', 'ي').replace('ة', 'ه');
        folded = NOT_WORDS.matcher(folded).replaceAll(" ").strip();
        var out = new HashSet<String>();
        for (var word : SPACE.split(folded)) {
            if (!word.isEmpty()) {
                out.add(word);
            }
        }
        return out;
    }
}
