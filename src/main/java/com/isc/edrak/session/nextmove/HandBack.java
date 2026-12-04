package com.isc.edrak.session.nextmove;

import com.isc.edrak.session.nextmove.EdrakQiTurn.NextMove;
import com.isc.edrak.session.nextmove.EdrakQiTurn.ToFill;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What a move hands back with its tool: every required argument of the tool, either filled from the record in
 * {@code args} or named in {@code toFill} with what to fill it from (owner, 24 October 2026).
 *
 * <p>SES-00001000 and SES-00001001 (Nawaar, 21–22 October, 500 turns and more): the hand-backs left out what only the
 * person can say — a title, the content, the classification, a solution's kind and how it removes the pain — and the
 * agent's own request id, and never said so. Nawaar called the tool with what it was handed, the call was refused for
 * a missing field, and the same hand-back came back on the next sync. Now nothing required is left out unnamed: what
 * EdrakQi knows is filled, and the rest is listed, field by field, with where it comes from — almost always the
 * person's own words.
 *
 * <p>{@link #REQUIRED} is the published schema's {@code required} list of each tool a move names
 * ({@code docs/api/mcp-tools.json}); a test holds the two together.
 */
public final class HandBack {

    /** The person's words, verbatim: the words a proposal quotes. */
    static final String PERSONS_WORDS = "the person's own words, verbatim from their turns";
    /** The agent's own id for the attempt, the same on a retry. */
    static final String OWN_REQUEST_ID = "your own stable id for this attempt; the same id again on a retry";
    static final String CLASSIFICATION = "INTERNAL, or CONFIDENTIAL when the person said it is confidential or off the "
            + "record";
    static final String AREA = "the governed area (domain code) the person's words are about";

    /** Each tool's required arguments, in the schema's order, and what to fill each from when EdrakQi cannot. */
    static final Map<String, Map<String, String>> REQUIRED = table(
            "edrak.propose_knowledge", ordered(
                    "requestId", OWN_REQUEST_ID,
                    "title", "a short statement of what the person said, in their words",
                    "content", PERSONS_WORDS,
                    "domains", AREA,
                    "classification", CLASSIFICATION),
            // sessionId is optional in the schema since ADR-106 (a revealed pain answers a request instead); every
            // move that names this tool fills it with the conversation's own id.
            "edrak.propose_pain", ordered(
                    "statement", "the pain in the person's own words, verbatim from one of their turns",
                    "language", "the language of the statement: ar, ar-IQ or en",
                    "domain", AREA),
            "edrak.propose_solution", ordered(
                    "sessionId", "this conversation's session id",
                    "painRef", "the pain it answers: propose the person's pain first with edrak.propose_pain, or "
                            + "recall it with edrak.recall_pains",
                    "kind", "REMEDY, NEW_EXPERIENCE or EXTENSION, as the person describes it",
                    "title", "what the person calls it",
                    "summary", "the solution in one or two sentences, from the person's words",
                    "howItRemovesThePain", "how the person says it removes the pain",
                    "quotes", PERSONS_WORDS),
            "edrak.propose_transaction_pattern", ordered(
                    "name", "what the person calls the pattern",
                    "summary", "what is transacted, in one sentence, from the person's words",
                    "domainCodes", AREA),
            "edrak.propose_service", ordered(
                    "name", "what the person calls the service",
                    "domainCode", AREA),
            "edrak.propose_experience", ordered(
                    "requestId", OWN_REQUEST_ID,
                    "code", "the experience's business code",
                    "name", "the experience's name",
                    "intent", "what the experience is for",
                    "desiredHumanOutcome", "what is true for the person when the pain is gone, in their words",
                    "desiredBusinessOutcome", "what business success looks like, in the person's words",
                    "personaCodes", "who the experience serves: persona codes the enterprise has defined",
                    "domainCodes", AREA),
            // Nothing is required by the schema: the journey comes as steps or as an EAL document (ADR-083). The
            // journey move names steps and success itself.
            "edrak.propose_assembly", ordered(),
            "edrak.intervention_acknowledge", ordered(
                    "sessionId", "this conversation's session id",
                    "sequence", "the intervention's sequence on the session's log"),
            "edrak.relationship_close", ordered(
                    "sessionId", "this conversation's session id"),
            // ADR-088: a negotiation that waits on the agent is read first; agree or counter are named in the why.
            "edrak.get_negotiation", ordered(
                    "negotiationRef", "the NEG- id of the offer"),
            // ADR-103 amendment 1a: the persona and version are EdrakQi's to name; the person's agreement is asked first.
            "edrak.confirm_persona", ordered(
                    "personaRef", "the persona Helix suggested (PSN-)",
                    "version", "the PROPOSED version Helix suggested"),
            "edrak.record_decision", ordered(
                    "requestId", OWN_REQUEST_ID,
                    "title", "a short title for what the people decided",
                    "context", "the situation that forced a choice, from the people's words",
                    "decision", "what the people decided, in their words",
                    "rationale", "why, as the people gave it",
                    "domainCodes", AREA));

    private HandBack() {
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, String>> table(Object... pairs) {
        var out = new LinkedHashMap<String, Map<String, String>>();
        for (var i = 0; i < pairs.length; i += 2) {
            out.put((String) pairs[i], (Map<String, String>) pairs[i + 1]);
        }
        return java.util.Collections.unmodifiableMap(out);
    }

    private static Map<String, String> ordered(String... pairs) {
        var out = new LinkedHashMap<String, String>();
        for (var i = 0; i < pairs.length; i += 2) {
            out.put(pairs[i], pairs[i + 1]);
        }
        return java.util.Collections.unmodifiableMap(out);
    }

    /**
     * The required arguments of {@code tool} that {@code args} leaves out or leaves empty, each with what to fill it
     * from: {@code from} when the move says better, else the tool's own line here. A field {@code from} names that
     * the schema does not require is one this move needs all the same, and is listed after them.
     */
    static List<ToFill> toFill(String tool, Map<String, Object> args, Map<String, String> from) {
        var required = tool == null ? null : REQUIRED.get(tool);
        if (required == null) {
            return List.of();
        }
        var out = new ArrayList<ToFill>();
        required.forEach((field, line) -> {
            if (!filled(args == null ? null : args.get(field))) {
                out.add(new ToFill(field, from != null && from.containsKey(field) ? from.get(field) : line));
            }
        });
        if (from != null) {
            // What the move needs beyond the schema's required list: the person's words behind an inspiredBy.
            new java.util.TreeMap<>(from).forEach((field, line) -> {
                if (!required.containsKey(field) && !filled(args == null ? null : args.get(field))) {
                    out.add(new ToFill(field, line));
                }
            });
        }
        return List.copyOf(out);
    }

    /**
     * The move as handed back: its {@code toFill} worked out from its tool and args, and its {@code why} saying what is
     * left to fill. Empty values are taken out of {@code args}: an empty field is one to fill, not one filled.
     */
    static NextMove of(String kind, String why, List<String> refs, List<String> quotes, String tool,
                       Map<String, Object> args, Map<String, String> from) {
        return of(kind, why, refs, quotes, tool, args, from, null, false);
    }

    /** The same, its {@code why} in Arabic when it is said in the conversation's language (a LANDSCAPE move's). */
    static NextMove of(String kind, String why, List<String> refs, List<String> quotes, String tool,
                       Map<String, Object> args, Map<String, String> from, String mark, boolean arabic) {
        var given = new LinkedHashMap<String, Object>();
        if (args != null) {
            args.forEach((k, v) -> {
                if (filled(v)) {
                    given.put(k, v);
                }
            });
        }
        var fill = toFill(tool, given, from);
        return new NextMove(kind, fill.isEmpty() ? why : why + " " + left(fill, arabic), refs, quotes, tool,
                args == null ? null : given, fill, mark);
    }

    /** What the {@code why} says is left: the fields, by name. */
    static String left(List<ToFill> fill, boolean arabic) {
        if (arabic) {
            return "ما زال عليك ملء (toFill): " + String.join("، ", fill.stream().map(ToFill::field).toList())
                    + " — تركها إدراك لأن الشخص وحده يقولها، أو لأنها لك تختارها؛ لا تملأها بكلماتك بدل كلماته.";
        }
        return "Still to fill (toFill): " + String.join(", ", fill.stream().map(ToFill::field).toList())
                + " — EdrakQi left them out because only the person can say them, or they are yours to choose; "
                + "never fill them with your own words for the person's.";
    }

    private static boolean filled(Object v) {
        return v != null && !(v instanceof String s && s.isBlank()) && !(v instanceof java.util.Collection<?> c
                && c.isEmpty());
    }
}
