package com.isc.edrak.session.unrecorded;

import java.util.ArrayList;
import java.util.regex.Pattern;

/**
 * One person's turn as the finder reads it: a statement turn of the session (a HUMAN turn in the speaker's own
 * words), its reference and its sequence.
 */
public record HeardTurn(String turnRef, int sequence, String text) {

    private static final Pattern SPACE = Pattern.compile("\\s+");

    /**
     * The span of {@code text} the quote names, exactly as the person's turn holds it, or null when the quote is not
     * in the turn. Only whitespace is forgiven (a run of spaces or a line break for one space); case, punctuation,
     * spelling and every letter must be the turn's own. A model's paraphrase is never a quote.
     */
    public String exactSpan(String quote) {
        if (quote == null || text == null) {
            return null;
        }
        var words = SPACE.split(quote.strip());
        if (words.length == 0 || words[0].isEmpty()) {
            return null;
        }
        var parts = new ArrayList<String>(words.length);
        for (var w : words) {
            parts.add(Pattern.quote(w));
        }
        var m = Pattern.compile(String.join("\\s+", parts)).matcher(text);
        return m.find() ? m.group() : null;
    }
}
