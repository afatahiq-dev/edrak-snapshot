package com.isc.edrak.semantic;

/**
 * Which script a text is written in, by counting letters (ADR-063). Not
 * language identification: a cosine's level between two texts depends first
 * on whether they share a script — an Arabic question sits at 0.19–0.38
 * against any Arabic text under text-embedding-3-large and near 0.10 against
 * English — and that is all the noise floor needs to know. Iraqi and Modern
 * Standard Arabic are both {@link #ARABIC}.
 */
public enum TextScript {
    /** Arabic letters outnumber Latin ones at least two to one. */
    ARABIC,
    /** Latin letters outnumber Arabic ones at least two to one. */
    LATIN,
    /** Both scripts in comparable measure: no single noise floor applies, so the strictest does. */
    MIXED,
    /** No letters of either script. */
    NONE;

    public static TextScript of(String text) {
        if (text == null) {
            return NONE;
        }
        var arabic = 0;
        var latin = 0;
        for (var i = 0; i < text.length(); ) {
            var cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (!Character.isLetter(cp)) {
                continue;
            }
            var block = Character.UnicodeScript.of(cp);
            if (block == Character.UnicodeScript.ARABIC) {
                arabic++;
            } else if (block == Character.UnicodeScript.LATIN) {
                latin++;
            }
        }
        if (arabic == 0 && latin == 0) {
            return NONE;
        }
        if (arabic >= 2 * latin) {
            return ARABIC;
        }
        if (latin >= 2 * arabic) {
            return LATIN;
        }
        return MIXED;
    }

    /** Whether a single-script noise floor describes this text. */
    public boolean single() {
        return this == ARABIC || this == LATIN;
    }
}
