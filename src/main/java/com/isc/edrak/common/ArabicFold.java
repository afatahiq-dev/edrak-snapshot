package com.isc.edrak.common;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Text as a reader compares it: "عمر" is "عَمّر", "احمد" is "أحمد", "cafe" is
 * "Café", "exp-00000021" is "EXP-00000021" (ADR-062).
 *
 * <p>The same rules, in the same order, as the console's
 * {@code console/src/core/search.js} and the database's {@code edrak_fold(text)}
 * (V081), so a word the console finds in a list is the word the server finds
 * in a search:
 * <ol>
 *   <li>Arabic vowel marks, shadda, sukun, superscript alef, Quranic marks and
 *       tatweel removed (U+0610-061A, U+064B-065F, U+0670, U+06D6-06DC,
 *       U+06DF-06E8, U+06EA-06ED, U+0640);</li>
 *   <li>أ إ آ ٱ → ا, ى → ي, ة → ه, ؤ → و, ئ → ي;</li>
 *   <li>Arabic-Indic digits ٠-٩ and ۰-۹ → 0-9;</li>
 *   <li>Latin accents removed (NFD, drop U+0300-036F, NFC) — after the Arabic
 *       steps, because NFD would split آ into ا and a madda;</li>
 *   <li>lower case ({@link Locale#ROOT}), runs of white space made one space,
 *       ends trimmed.</li>
 * </ol>
 *
 * <p>Only the comparison is folded; what is stored and shown never changes.
 */
public final class ArabicFold {

    private static final Pattern ARABIC_MARKS = Pattern.compile(
            "[\\u0610-\\u061A\\u064B-\\u065F\\u0670\\u06D6-\\u06DC\\u06DF-\\u06E8\\u06EA-\\u06ED\\u0640]");
    private static final Pattern LATIN_ACCENTS = Pattern.compile("[\\u0300-\\u036F]");
    private static final Pattern WHITE_SPACE = Pattern.compile("(?U)\\s+");

    private ArabicFold() {
    }

    /** @return {@code text} folded for comparison; "" for null */
    public static String fold(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        var unmarked = ARABIC_MARKS.matcher(text).replaceAll("");
        var letters = new StringBuilder(unmarked.length());
        unmarked.codePoints().forEach(c -> letters.appendCodePoint(letter(c)));
        var decomposed = Normalizer.normalize(letters, Normalizer.Form.NFD);
        var unaccented = Normalizer.normalize(LATIN_ACCENTS.matcher(decomposed).replaceAll(""), Normalizer.Form.NFC);
        return WHITE_SPACE.matcher(unaccented.toLowerCase(Locale.ROOT)).replaceAll(" ").strip();
    }

    private static int letter(int c) {
        return switch (c) {
            case 'أ', 'إ', 'آ', 'ٱ' -> 'ا'; // أ إ آ ٱ → ا
            case 'ى', 'ئ' -> 'ي';                     // ى ئ → ي
            case 'ة' -> 'ه';                               // ة → ه
            case 'ؤ' -> 'و';                               // ؤ → و
            default -> {
                if (c >= '٠' && c <= '٩') {                // ٠-٩
                    yield '0' + (c - '٠');
                }
                if (c >= '۰' && c <= '۹') {                // ۰-۹
                    yield '0' + (c - '۰');
                }
                yield c;
            }
        };
    }
}
