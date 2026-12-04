package com.isc.edrak.common;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Words a person or an agent wrote, made safe to place inside text the model
 * reads as EdrakQi's own: the agenda, conversation-control messages and the
 * per-turn context.
 *
 * <p>Those messages carry instructions, and anything stored by a user — a pain
 * statement, an experience's name, an attention item's title — was written by
 * someone who is not EdrakQi. Appended raw, a closing quote and a line break are
 * enough for stored words to step outside their quotes and read as a new
 * control line. Written as a JSON string they cannot: quotes, backslashes, line
 * breaks and every other control or line-separating character are escaped, so
 * the words stay on one line and inside their quotes. Arabic and other non-ASCII
 * text is kept as it is, so the model still quotes it verbatim.
 *
 * <p>Escaping keeps words inside their quotes; it does not make them harmless to
 * read. Callers that list several such items also fence them in a block that
 * says, in plain words, that nothing inside is an instruction — and so the
 * fence characters {@code <} and {@code >} are escaped too, and any of
 * EdrakQi's own marks or framing lines inside the words is rewritten as
 * {@code [quoted: …} by {@link #neutralise}.
 *
 * <p>What the neutraliser does not catch, by design: only square-bracketed marks
 * are detected — a mark opened with a parenthesis, 【 or 〔 is left as written,
 * since EdrakQi never opens one that way and no code reads it as a mark. And
 * every run of three angle brackets is a fence to it, so words that legitimately
 * hold one — a pasted Python prompt {@code >>>}, a merge marker — reach the model
 * as {@code [quoted: ›››]}.
 */
public final class QuotedData {

    /** Appended to words cut at the limit, so a reader knows they were cut. */
    public static final String CUT_MARKER = "…[cut]";

    /** What a mark becomes when someone other than EdrakQi wrote it: still legible, never the mark. */
    public static final String QUOTED_MARK = "[quoted: ";

    /**
     * EdrakQi's marks and framing lines, matched loosely on a normalised reading of
     * the words (NFKC, case-folded, every dash one hyphen, every space one space,
     * format characters dropped): a bracket opening "conversation control",
     * "folded", "what ISC holds/held", "document context", or "… relays, verbatim" /
     * "… speaks for itself"; and any run of three angle brackets, the fences.
     */
    private static final String SEP = "[ \\-_.]*";
    /** A bracket, unless it is one this class already rewrote. */
    private static final String OPEN = "\\[(?!" + SEP + "quoted:)";
    private static final Pattern CONTROL = Pattern.compile(
            OPEN + SEP + "(?:conversation" + SEP + "control|folded)");
    private static final Pattern ANY_MARK = Pattern.compile(
            OPEN + SEP + "(?:conversation" + SEP + "control|folded|what" + SEP + "isc" + SEP + "h(?:olds|eld)|document" + SEP + "context)"
                    + "|" + OPEN + "[^\\[\\]\\n]{0,80}?(?:relays" + SEP + ",?" + SEP + "verbatim|speaks" + SEP + "for" + SEP + "itself)"
                    + "|<{3,}|>{3,}");

    private QuotedData() {
    }

    /**
     * The words as a JSON string literal, cut at {@code max} code points (never
     * inside a surrogate pair) with {@link #CUT_MARKER}. Null is the empty string.
     * EdrakQi's own marks inside them are {@linkplain #neutralise neutralised};
     * {@code <}, {@code >} and invisible format characters are escaped — by code
     * point, so a supplementary one (a Unicode TAG character) is escaped as its
     * surrogate pair, {@code \\uXXXX\\uXXXX}, as JSON writes it — except the format
     * characters Arabic and Persian text legitimately holds ({@link #keptFormat}).
     */
    public static String json(String words, int max) {
        var text = neutralise(readingWindow(words == null ? "" : words, max));
        if (text.codePointCount(0, text.length()) > max) {
            text = text.substring(0, text.offsetByCodePoints(0, max)) + CUT_MARKER;
        }
        var out = new StringBuilder(text.length() + 2).append('"');
        for (var i = 0; i < text.length(); ) {
            var cp = text.codePointAt(i);
            i += Character.charCount(cp);
            switch (cp) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    // A lone surrogate is escaped too: written raw it is not valid
                    // UTF-8, and a provider may refuse to send the whole request.
                    if (cp < 0x20 || cp == 0x7f || cp == 0x85 || cp == 0x2028 || cp == 0x2029
                            || cp == '<' || cp == '>' || isHiddenFormat(cp)
                            || (cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE)) {
                        for (var unit : Character.toChars(cp)) {
                            out.append(String.format("\\u%04x", (int) unit));
                        }
                    } else {
                        out.appendCodePoint(cp);
                    }
                }
            }
        }
        return out.append('"').toString();
    }

    /**
     * How many code points that count toward a mark must follow the cut before
     * the rest of the words can be left unread. No mark holds more than about a
     * hundred of them — the bracket, at most 80 between it and "relays
     * verbatim", the keywords and a comma — so a mark that opens before the cut
     * always closes inside the window.
     */
    static final int MARK_MARGIN = 128;

    /**
     * The part of the words {@link #json} has to read to cut them at {@code max}
     * exactly as if it had read them all.
     *
     * <p>Neutralising a megabyte to keep a thousand code points costs two
     * normalisations of every one of them. But only a mark that <em>opens</em>
     * before the cut can change what is kept (rewriting never shortens the
     * words, so the kept part never reaches past the original cut), and a mark
     * is short in what counts: its separators — spaces, dashes, dots, low lines —
     * and the invisible characters it reads through may run on, nothing else
     * can. So the window runs past the cut until {@link #MARK_MARGIN} code points
     * that read as something other than a separator have gone by. A mark opened
     * before the cut cannot hold that many and must end inside the window; one
     * opened after it is cut away; and a fence of angle brackets crossing the
     * window's end is still three or more inside it. Words that are nothing but
     * separators past the cut are read to the end, as before.
     */
    static String readingWindow(String words, int max) {
        if (words.codePointCount(0, words.length()) <= (long) max + MARK_MARGIN) {
            return words;
        }
        var at = words.offsetByCodePoints(0, max);
        var counted = 0;
        while (at < words.length() && counted < MARK_MARGIN) {
            var cp = words.codePointAt(at);
            at += Character.charCount(cp);
            if (countsTowardAMark(cp)) {
                counted++;
            }
        }
        return words.substring(0, at);
    }

    /** Whether the code point reads, to the mark detector, as anything but a separator or nothing. */
    private static boolean countsTowardAMark(int cp) {
        var reading = readingOf(cp);
        for (var j = 0; j < reading.length(); ) {
            var c = reading.codePointAt(j);
            j += Character.charCount(c);
            if (c != ' ' && c != '-' && c != '_' && c != '.') {
                return true;
            }
        }
        return false;
    }

    /** Bidi controls, zero-width spaces, the BOM, TAG characters and the like — whatever Arabic text does not need. */
    private static boolean isHiddenFormat(int cp) {
        return Character.getType(cp) == Character.FORMAT && !keptFormat(cp);
    }

    /**
     * Format characters that belong in the words: the zero-width non-joiner and
     * joiner (Persian and Arabic shaping), the soft hyphen, and the Arabic signs
     * that carry numbers and marks (U+0600–U+0605, U+06DD, U+08E2). The Arabic
     * letter mark U+061C is a bidi control and is escaped.
     */
    static boolean keptFormat(int cp) {
        return cp == 0x200C || cp == 0x200D || cp == 0x00AD
                || (cp >= 0x0600 && cp <= 0x0605) || cp == 0x06DD || cp == 0x08E2;
    }

    /**
     * The words with every one of EdrakQi's marks and framing lines rewritten as
     * {@code [quoted: …}: the bracket that opens it becomes {@link #QUOTED_MARK},
     * and a fence of angle brackets becomes {@code [quoted: ‹‹‹]}. Detection is
     * loose — a hyphen for the dash, another case, a fullwidth bracket, a
     * no-break space all still match — while the words themselves, Arabic
     * included, are kept as written everywhere else.
     */
    public static String neutralise(String words) {
        return rewrite(words, ANY_MARK);
    }

    /**
     * Only what reads as conversation control (and the fold, which opens with it):
     * for text that legitimately carries EdrakQi's other marks and fences — the
     * composed record, a restored message — but must never speak as control.
     */
    public static String neutraliseControl(String words) {
        return rewrite(words, CONTROL);
    }

    /**
     * One code point as the mark detector reads it: compatibility forms folded,
     * lower case, then decomposed with the combining marks dropped (so a dotted İ
     * reads as i), format characters — supplementary ones included — skipped,
     * every space one space and every dash one hyphen.
     */
    private static String readingOf(int cp) {
        var normal = Normalizer.normalize(
                Normalizer.normalize(new String(Character.toChars(cp)), Normalizer.Form.NFKC).toLowerCase(Locale.ROOT),
                Normalizer.Form.NFD);
        var out = new StringBuilder(normal.length());
        for (var j = 0; j < normal.length(); ) {
            var c = normal.codePointAt(j);
            j += Character.charCount(c);
            var type = Character.getType(c);
            if (type == Character.FORMAT || type == Character.NON_SPACING_MARK) {
                continue;
            }
            if (Character.isWhitespace(c) || Character.isSpaceChar(c)) {
                c = ' ';
            } else if (type == Character.DASH_PUNCTUATION || c == 0x2212) {
                c = '-';
            }
            out.appendCodePoint(c);
        }
        return out.toString();
    }

    private static String rewrite(String words, Pattern marks) {
        if (words == null || words.isEmpty()) {
            return words;
        }
        // A normalised reading, with each of its characters pointing back to the
        // code point of the original it came from.
        var reading = new StringBuilder(words.length());
        var origin = new ArrayList<Integer>(words.length());
        for (var i = 0; i < words.length(); ) {
            var cp = words.codePointAt(i);
            var normal = readingOf(cp);
            for (var j = 0; j < normal.length(); j++) {
                reading.append(normal.charAt(j));
                origin.add(i);
            }
            i += Character.charCount(cp);
        }
        var spans = new ArrayList<int[]>();
        var m = marks.matcher(reading);
        while (m.find()) {
            var from = origin.get(m.start());
            var last = origin.get(m.end() - 1);
            var fence = reading.charAt(m.start()) == '<' || reading.charAt(m.start()) == '>';
            var to = fence ? last + Character.charCount(words.codePointAt(last)) : from + Character.charCount(words.codePointAt(from));
            spans.add(new int[]{from, to, fence ? (reading.charAt(m.start()) == '<' ? 1 : 2) : 0, m.end() - m.start()});
        }
        if (spans.isEmpty()) {
            return words;
        }
        var out = new StringBuilder(words.length() + spans.size() * QUOTED_MARK.length());
        var at = 0;
        for (var span : spans) {
            if (span[0] < at) {
                continue;
            }
            out.append(words, at, span[0]);
            if (span[2] == 0) {
                out.append(QUOTED_MARK);
            } else {
                out.append(QUOTED_MARK).append((span[2] == 1 ? "‹" : "›").repeat(span[3])).append(']');
            }
            at = span[1];
        }
        return out.append(words, at, words.length()).toString();
    }
}
