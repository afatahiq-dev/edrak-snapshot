package com.isc.edrak.enrichment;

import com.isc.edrak.common.ArabicFold;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What Helix did to a persona ISC's agents wrote down (ADR-103 amendment 2, P3, H4; the owner's memo of 10 November
 * 2026: Helix must "keep local facts"). Worked out by EdrakQi, not taken from Helix's word: every goal and constraint
 * quoted to Helix is looked for in its definition.
 * <ul>
 *   <li><b>kept</b>: quoted, and still there word for word (case, spacing, Arabic letter forms and end punctuation
 *       aside);</li>
 *   <li><b>corrected</b>: quoted, and Helix said what it put instead and why ({@code corrected[].was} names it);</li>
 *   <li><b>added</b>: in Helix's definition and not quoted, nor the replacement of a correction; with on what it
 *       stands where Helix said;</li>
 *   <li><b>dropped</b>: quoted, not there, and no correction says why. Helix was told to keep every one; the person
 *       confirming is shown each one it did not.</li>
 * </ul>
 * A rename or another actor type is said apart. Helix's own notes ({@code disagreements}) are kept as it wrote them.
 * Shown to whoever confirms the suggestion (the console, and Labeeb's or Nawaar's CONFIRM_PERSONA move).
 */
public record PersonaChanges(List<String> kept, List<Correction> corrected, List<Added> added, List<String> dropped,
                             Change renamed, Change actorType, List<String> notes) {

    /** One quoted item Helix replaced ({@code now} null when it took it out), and why. */
    public record Correction(String was, String now, String why) {
        Map<String, Object> asMap() {
            var out = new LinkedHashMap<String, Object>();
            out.put("was", was);
            if (now != null) {
                out.put("now", now);
            }
            if (why != null) {
                out.put("why", why);
            }
            return out;
        }
    }

    /** One item Helix added, with on what it stands where it said. */
    public record Added(String text, Grounds grounds) {
        Map<String, Object> asMap() {
            var out = new LinkedHashMap<String, Object>();
            out.put("text", text);
            if (grounds != null) {
                out.putAll(grounds.asMap());
            }
            return out;
        }
    }

    public record Change(String was, String now) {
    }

    public PersonaChanges {
        kept = List.copyOf(kept);
        corrected = List.copyOf(corrected);
        added = List.copyOf(added);
        dropped = List.copyOf(dropped);
        notes = notes == null ? List.of() : List.copyOf(notes);
    }

    /**
     * Compares what was quoted to Helix with what it answered.
     *
     * @param quoted      the goals and constraints of the definition Helix was asked about
     * @param answered    the goals and constraints of Helix's definition
     * @param corrections what Helix said it corrected, as it said it
     * @param additions   what Helix said it added, with its grounds, as it said it
     */
    static PersonaChanges of(List<String> quoted, List<String> answered, List<Correction> corrections,
                             List<Added> additions, Change renamed, Change actorType, List<String> notes) {
        var answeredKeys = new LinkedHashMap<String, String>();
        for (var a : answered) {
            answeredKeys.putIfAbsent(key(a), a);
        }
        var byWas = new LinkedHashMap<String, Correction>();
        for (var c : corrections) {
            if (c.was() != null) {
                byWas.putIfAbsent(key(c.was()), c);
            }
        }
        var kept = new ArrayList<String>();
        var corrected = new ArrayList<Correction>();
        var dropped = new ArrayList<String>();
        var replacements = new java.util.HashSet<String>();
        for (var q : quoted) {
            var k = key(q);
            if (answeredKeys.containsKey(k)) {
                kept.add(q);
            } else if (byWas.containsKey(k)) {
                var c = byWas.get(k);
                corrected.add(new Correction(q, c.now(), c.why()));
                if (c.now() != null) {
                    replacements.add(key(c.now()));
                }
            } else {
                dropped.add(q);
            }
        }
        var quotedKeys = quoted.stream().map(PersonaChanges::key).collect(java.util.stream.Collectors.toSet());
        var groundsOf = new LinkedHashMap<String, Grounds>();
        for (var a : additions) {
            if (a.text() != null) {
                groundsOf.putIfAbsent(key(a.text()), a.grounds());
            }
        }
        var added = new ArrayList<Added>();
        for (var e : answeredKeys.entrySet()) {
            if (!quotedKeys.contains(e.getKey()) && !replacements.contains(e.getKey())) {
                added.add(new Added(e.getValue(), groundsOf.getOrDefault(e.getKey(), Grounds.UNSAID)));
            }
        }
        return new PersonaChanges(kept, corrected, added, dropped,
                renamed != null && !key(renamed.was()).equals(key(renamed.now())) ? renamed : null,
                actorType != null && actorType.was() != null && !actorType.was().equals(actorType.now()) ? actorType
                        : null, notes);
    }

    /** The same item whatever its case, spacing, Arabic letter forms or end punctuation. */
    static String key(String s) {
        if (s == null) {
            return "";
        }
        var folded = ArabicFold.fold(s.strip()).toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        return folded.replaceAll("^[\\p{Punct}\\s،؛]+|[\\p{Punct}\\s،؛]+$", "");
    }

    /** As the persona version keeps it ({@code suggested_changes}) and the views show it. */
    public Map<String, Object> asMap() {
        var out = new LinkedHashMap<String, Object>();
        out.put("kept", kept);
        out.put("corrected", corrected.stream().map(Correction::asMap).toList());
        out.put("added", added.stream().map(Added::asMap).toList());
        out.put("dropped", dropped);
        if (renamed != null) {
            out.put("renamed", Map.of("was", String.valueOf(renamed.was()), "now", String.valueOf(renamed.now())));
        }
        if (actorType != null) {
            out.put("actorType", Map.of("was", String.valueOf(actorType.was()), "now",
                    String.valueOf(actorType.now())));
        }
        if (!notes.isEmpty()) {
            out.put("notes", notes);
        }
        out.put("askedUnder", EnrichmentPrompt.PERSONA_PROMPT_REVISION);
        return out;
    }
}
