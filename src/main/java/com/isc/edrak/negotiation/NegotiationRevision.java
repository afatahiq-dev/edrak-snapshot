package com.isc.edrak.negotiation;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.isc.edrak.review.ExperienceFacets;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

/**
 * How EdrakQi revises a draft when a party counters it (fix 4, ADR-074).
 * Deterministic, and no model is asked: the same draft and the same counter
 * always give the same revision.
 *
 * <p>A counter is a list of changes. EdrakQi applies a change only when what
 * it stands on is on the record — a reference that exists, or, for a facet's
 * words, the person's own words the counter carries — and records every
 * change it did not apply with the reason, so the party can see why and try
 * again. What a party asserts without anything behind it does not become part
 * of what is offered: that is the same line the propose tools hold.
 *
 * <table>
 *   <tr><td>{@code solutions}, {@code services}, {@code transactionPatterns}</td>
 *       <td>ADD a SOL-, SVC- or TXP- that exists; REMOVE one the draft names</td></tr>
 *   <tr><td>{@code capabilities}</td><td>ADD a registry id; REMOVE one the draft names</td></tr>
 *   <tr><td>{@code evidence}</td><td>ADD any public id that exists; REMOVE one the draft names</td></tr>
 *   <tr><td>{@code title}, {@code summary}</td><td>REPLACE with the words given</td></tr>
 *   <tr><td>an ECD-001 facet code</td><td>FILL (or REPLACE) with words, citing a reference that exists or
 *       carried by the person's quotes; CLEAR to mark it missing again</td></tr>
 * </table>
 */
public final class NegotiationRevision {

    public static final String MISSING = "MISSING";
    public static final String COVERED = "COVERED";
    public static final String PARTIAL = "PARTIAL";

    /**
     * One change a party asks for.
     *
     * @param target a list ({@code solutions}, {@code services}, {@code transactionPatterns},
     *               {@code capabilities}, {@code evidence}), {@code title}, {@code summary}, or a facet code
     * @param action ADD, REMOVE, REPLACE, FILL or CLEAR
     * @param ref    the public id added, removed or cited
     * @param text   the words, for title, summary and a facet
     */
    public record Change(String target, String action,
                         @JsonProperty(required = false) String ref,
                         @JsonProperty(required = false) String text) {
    }

    /** A change and what EdrakQi made of it. */
    public record Outcome(Change change, String why) {
    }

    /** The next round's draft, and the changes applied and not applied. */
    public record Revised(CandidateDraft draft, List<Outcome> applied, List<Outcome> notApplied) {
    }

    private NegotiationRevision() {
    }

    /**
     * Every ECD-001 facet, in order, once; a facet the draft left out is
     * MISSING; {@code missingFacets} follows the facets. So every round shows
     * the whole definition, and what is still missing is always said.
     */
    public static CandidateDraft normalised(CandidateDraft d) {
        var given = new LinkedHashMap<String, CandidateDraft.FacetPart>();
        for (var f : d.facets()) {
            if (f != null && f.code() != null && ExperienceFacets.byCode(f.code()) != null) {
                given.putIfAbsent(f.code(), f);
            }
        }
        var facets = new ArrayList<CandidateDraft.FacetPart>();
        var missing = new ArrayList<String>();
        for (var f : ExperienceFacets.ALL) {
            var part = given.get(f.code());
            if (part == null || part.status() == null || part.status().isBlank()) {
                part = new CandidateDraft.FacetPart(f.code(), MISSING, part == null ? List.of() : part.refs(),
                        part == null ? null : part.text());
            }
            if (MISSING.equals(part.status())) {
                missing.add(f.code());
            }
            facets.add(part);
        }
        return new CandidateDraft(d.painRef(), d.experienceRef(), d.title(), d.summary(), d.solutionRefs(),
                d.serviceRefs(), d.transactionPatternRefs(), d.capabilityRefs(), facets, missing, d.externalRefs(),
                d.evidenceRefs(), d.corePain());
    }

    /**
     * @param quoted whether the counter carries the person's verbatim words (already checked at the door)
     * @param exists whether a public id stands on the record
     */
    public static Revised revise(CandidateDraft draft, List<Change> changes, boolean quoted, Predicate<String> exists) {
        var d = new Mutable(normalised(draft));
        var applied = new ArrayList<Outcome>();
        var notApplied = new ArrayList<Outcome>();
        for (var c : changes == null ? List.<Change>of() : changes) {
            var why = c == null ? "an empty change" : apply(d, c, quoted, exists);
            if (why.startsWith("applied")) {
                applied.add(new Outcome(c, why));
            } else {
                notApplied.add(new Outcome(c, why));
            }
        }
        return new Revised(normalised(d.toDraft()), applied, notApplied);
    }

    /** @return "applied: …" or the reason it was not */
    private static String apply(Mutable d, Change c, boolean quoted, Predicate<String> exists) {
        var target = c.target() == null ? "" : c.target().strip();
        var action = c.action() == null ? "" : c.action().strip().toUpperCase(Locale.ROOT);
        var ref = c.ref() == null || c.ref().isBlank() ? null : c.ref().strip();
        var text = c.text() == null || c.text().isBlank() ? null : c.text().strip();
        switch (target) {
            case "solutions":
                return list(d.solutions, "SOL-", action, ref, exists);
            case "services":
                return list(d.services, "SVC-", action, ref, exists);
            case "transactionPatterns":
                return list(d.patterns, "TXP-", action, ref, exists);
            case "evidence":
                return list(d.evidence, null, action, ref, exists);
            case "capabilities":
                // Registry ids, held as the solution holds them (ADR-071): not checked here.
                return list(d.capabilities, null, action, ref, r -> true);
            case "title", "summary":
                if (!"REPLACE".equals(action)) {
                    return target + " is replaced, not " + (action.isEmpty() ? "changed without an action" : action);
                }
                if (text == null) {
                    return "no words were given for the " + target;
                }
                if ("title".equals(target)) {
                    d.title = text;
                } else {
                    d.summary = text;
                }
                return "applied: the " + target + " now reads as the party proposed";
            default:
                return facet(d, target, action, ref, text, quoted, exists);
        }
    }

    private static String list(List<String> into, String prefix, String action, String ref, Predicate<String> exists) {
        if (ref == null) {
            return "no reference was named";
        }
        switch (action) {
            case "ADD":
                if (prefix != null && !ref.toUpperCase(Locale.ROOT).startsWith(prefix)) {
                    return ref + " is not a " + prefix + " reference";
                }
                if (!exists.test(ref)) {
                    return ref + " is not on the record";
                }
                if (into.contains(ref)) {
                    return ref + " is already in the draft";
                }
                into.add(ref);
                return "applied: " + ref + " added";
            case "REMOVE":
                if (!into.remove(ref)) {
                    return ref + " is not in the draft";
                }
                return "applied: " + ref + " removed";
            default:
                return "a list takes ADD or REMOVE, not " + (action.isEmpty() ? "no action" : action);
        }
    }

    private static String facet(Mutable d, String code, String action, String ref, String text, boolean quoted,
                                Predicate<String> exists) {
        if (ExperienceFacets.byCode(code) == null) {
            return "\"" + code + "\" is not an ECD-001 facet, a list, the title or the summary";
        }
        var i = d.indexOf(code);
        var current = d.facets.get(i);
        switch (action) {
            case "CLEAR":
                d.facets.set(i, new CandidateDraft.FacetPart(code, MISSING, List.of(), null));
                return "applied: " + code + " is missing again";
            case "FILL", "REPLACE":
                if (text == null) {
                    return "no words were given for " + code;
                }
                var cited = ref != null && exists.test(ref);
                if (ref != null && !cited) {
                    return ref + ", cited for " + code + ", is not on the record";
                }
                if (!cited && !quoted) {
                    return code + " is filled from the record or from the person's words; the change cites "
                            + "neither a reference on the record nor carries a quote";
                }
                var refs = new ArrayList<>(current.refs());
                if (cited && !refs.contains(ref)) {
                    refs.add(ref);
                }
                // A reference on the record covers it; the person's words alone cover it in part until the record does.
                d.facets.set(i, new CandidateDraft.FacetPart(code, cited ? COVERED : PARTIAL, refs, text));
                return "applied: " + code + (cited ? " filled from " + ref : " filled from the person's words, PARTIAL");
            default:
                return "a facet takes FILL, REPLACE or CLEAR, not " + (action.isEmpty() ? "no action" : action);
        }
    }

    /** The draft while a counter is applied to it. */
    private static final class Mutable {
        final String painRef;
        final String experienceRef;
        String title;
        String summary;
        final List<String> solutions;
        final List<String> services;
        final List<String> patterns;
        final List<String> capabilities;
        final List<CandidateDraft.FacetPart> facets;
        final List<String> external;
        final List<String> evidence;
        /** Why the pain is the core pain (ADR-088): a counter does not change the pain, so it travels as it was. */
        final com.isc.edrak.pain.CorePain.Choice corePain;

        Mutable(CandidateDraft d) {
            corePain = d.corePain();
            painRef = d.painRef();
            experienceRef = d.experienceRef();
            title = d.title();
            summary = d.summary();
            solutions = new ArrayList<>(d.solutionRefs());
            services = new ArrayList<>(d.serviceRefs());
            patterns = new ArrayList<>(d.transactionPatternRefs());
            capabilities = new ArrayList<>(d.capabilityRefs());
            facets = new ArrayList<>(d.facets());
            external = new ArrayList<>(d.externalRefs());
            evidence = new ArrayList<>(d.evidenceRefs());
        }

        int indexOf(String code) {
            for (var i = 0; i < facets.size(); i++) {
                if (facets.get(i).code().equals(code)) {
                    return i;
                }
            }
            throw new IllegalStateException("a normalised draft holds every facet; " + code + " is not in it");
        }

        CandidateDraft toDraft() {
            return new CandidateDraft(painRef, experienceRef, title, summary, solutions, services, patterns,
                    capabilities, facets, List.of(), external, evidence, corePain);
        }
    }
}
