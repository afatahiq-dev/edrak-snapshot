package com.isc.edrak.common;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Lexical overlap between two short texts.
 *
 * <p>Shared by ingestion screening and recall conflict detection, which ask the
 * same question at different moments: "does this claim cover the same ground as
 * that one?" Ingestion asks it about a proposal against confirmed memory
 * (section 8); recall asks it about two confirmed claims that both survived the
 * governance gates (section 11, step 12). One implementation means the two
 * cannot drift into disagreeing about what "the same ground" means.
 *
 * <p>Jaccard overlap of significant tokens: crude, explainable, and cheap. It is
 * a discovery signal that puts a pair in front of a person, never a decision
 * (section 2).
 *
 * <p>Text is folded by {@link ArabicFold} before it is split (ADR-062): Arabic
 * vowel marks are not letters, so unfolded "عَمّر" split into three one-letter
 * pieces and the word vanished below the minimum token length.
 */
public final class TextSimilarity {

    private static final Set<String> STOP_WORDS = Set.of(
            "a", "an", "the", "is", "are", "was", "were", "be", "been", "to", "of",
            "and", "or", "in", "on", "for", "with", "at", "by", "from", "that",
            "this", "it", "as", "must", "shall");

    private static final int MINIMUM_TOKEN_LENGTH = 3;

    private TextSimilarity() {
    }

    /** @return overlap in [0,1]; zero when either side has no significant tokens */
    public static double jaccard(String left, String right) {
        var leftTokens = significantTokens(left);
        var rightTokens = significantTokens(right);
        if (leftTokens.isEmpty() || rightTokens.isEmpty()) {
            return 0.0;
        }
        var intersection = new HashSet<>(leftTokens);
        intersection.retainAll(rightTokens);
        var union = new HashSet<>(leftTokens);
        union.addAll(rightTokens);
        return (double) intersection.size() / union.size();
    }

    public static Set<String> significantTokens(String text) {
        if (text == null || text.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(ArabicFold.fold(text).split("[^\\p{L}\\p{N}]+"))
                .filter(token -> token.length() >= MINIMUM_TOKEN_LENGTH)
                .filter(token -> !STOP_WORDS.contains(token))
                .collect(HashSet::new, HashSet::add, HashSet::addAll);
    }
}
