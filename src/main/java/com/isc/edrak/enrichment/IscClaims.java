package com.isc.edrak.enrichment;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Where Helix speaks for ISC (ADR-103 amendment 2, P3; the owner's memo of 10 November 2026: Helix "must not assert
 * that ISC capabilities exist or are ready"). Helix is told never to; this finds where it did anyway, in any free text
 * of an answer, so the sentence is flagged where a person reads it ({@code speaksForIsc} on a suggestion's detail) and
 * on the record ({@code HELIX_SPOKE_FOR_ISC}). It flags; it never drops or rewrites what Helix said.
 *
 * <p>What counts: ISC (or EdrakQi) named as the subject of having, offering, running, providing, operating,
 * supporting or delivering something, or as the owner of a platform, capability, service or system — "ISC already
 * runs a wallet", "ISC's payment platform", "ISC can deliver same-day settlement". What does not: what ISC could do,
 * test, ask or build ("ISC could survey stall owners"), which is advice, not a claim of what exists.
 */
public final class IscClaims {

    /** Snippets kept per text, and around each match. */
    static final int MAX_SNIPPETS = 5;
    private static final int AROUND = 60;

    private static final String WHO = "(?:\\bISC\\b|\\bEdrakQi\\b|آي\\s?إس\\s?سي)";

    private static final String THINGS = "(?:platform|capabilit(?:y|ies)|service|services|system|wallet|app|"
            + "network|infrastructure|rails)\\b";

    private static final Pattern ENGLISH = Pattern.compile(WHO + "(?:"
            + "\\s+(?:already\\s+)?(?:offers?|provides?|runs?|operates?|supports?|delivers?|owns?)\\b"
            + "|\\s+(?:already\\s+)?(?:has|have)\\s+(?:a|an|its|the|existing|own|built|launched|deployed|access|"
            + "capabilit(?:y|ies))\\b"
            + "|\\s+(?:can|is\\s+able\\s+to|will)\\s+(?:deliver|provide|offer|supply|support)\\b"
            // "ISC's payment platform": a possessive, up to two words, the thing; "ISC wallet" without one.
            + "|(?:'s|’s)\\s+(?:[\\p{L}-]+\\s+){0,2}" + THINGS
            + "|\\s+(?:existing\\s+|own\\s+)?" + THINGS
            + ")", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private static final Pattern ARABIC = Pattern.compile(WHO + "\\s*(?:لديها|لديه|تملك|يملك|تمتلك|تقدم|يقدم|توفر|"
            + "يوفر|تدير|يدير|تشغل|تدعم|منصة|قدرات|قدرة|خدمات|نظام|محفظة)");

    private IscClaims() {
    }

    /** The places in {@code text} where it speaks for ISC, each with a little of what is around it; empty when none. */
    public static List<String> in(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        var out = new LinkedHashSet<String>();
        for (var pattern : List.of(ENGLISH, ARABIC)) {
            var m = pattern.matcher(text);
            while (m.find() && out.size() < MAX_SNIPPETS) {
                var from = Math.max(0, m.start() - AROUND / 2);
                var to = Math.min(text.length(), m.end() + AROUND);
                out.add((from > 0 ? "…" : "") + text.substring(from, to).strip().replaceAll("\\s+", " ")
                        + (to < text.length() ? "…" : ""));
            }
        }
        return List.copyOf(out);
    }

    /** The same, across a suggestion's words and every text its detail holds (nested lists and maps too). */
    public static List<String> in(String text, Map<String, ?> detail) {
        var texts = new ArrayList<String>();
        texts.add(text);
        collect(detail, texts);
        var out = new LinkedHashSet<String>();
        for (var t : texts) {
            for (var s : in(t)) {
                if (out.size() < MAX_SNIPPETS) {
                    out.add(s);
                }
            }
        }
        return List.copyOf(out);
    }

    private static void collect(Object value, List<String> into) {
        if (value instanceof String s) {
            into.add(s);
        } else if (value instanceof Map<?, ?> m) {
            m.values().forEach(v -> collect(v, into));
        } else if (value instanceof Collection<?> c) {
            c.forEach(v -> collect(v, into));
        }
    }
}
