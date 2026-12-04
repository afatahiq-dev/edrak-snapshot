package com.isc.edrak.directed;

import com.isc.edrak.common.Classification;
import com.isc.edrak.objective.ExitCriteria;
import com.isc.edrak.provenance.CitationService;
import com.isc.edrak.transaction.TransactionShape;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static com.isc.edrak.directed.ComposeRefusedException.ABOVE_CEILING;
import static com.isc.edrak.directed.ComposeRefusedException.ADVANCES_INVALID;
import static com.isc.edrak.directed.ComposeRefusedException.CONSTRAINTS_LOOSENED;
import static com.isc.edrak.directed.ComposeRefusedException.ECHOES_EXPERT;
import static com.isc.edrak.directed.ComposeRefusedException.EXACT_WORDING_FORBIDDEN;
import static com.isc.edrak.directed.ComposeRefusedException.EXPERT_TEXT_INSTRUCTS;
import static com.isc.edrak.directed.ComposeRefusedException.GAP_NOT_NAMED;
import static com.isc.edrak.directed.ComposeRefusedException.GOAL_MISSING;
import static com.isc.edrak.directed.ComposeRefusedException.GROUNDING_INVALID;
import static com.isc.edrak.directed.ComposeRefusedException.MALFORMED;
import static com.isc.edrak.directed.ComposeRefusedException.MOVE_NOT_ALLOWED;
import static com.isc.edrak.directed.ComposeRefusedException.OFFER_INVALID;
import static com.isc.edrak.directed.ComposeRefusedException.OUT_OF_SCOPE;
import static com.isc.edrak.directed.ComposeRefusedException.REVEAL_INVALID;
import static com.isc.edrak.directed.ComposeRefusedException.RULE_NOT_CITED;
import static com.isc.edrak.directed.ComposeRefusedException.SAY_INVALID;
import static com.isc.edrak.directed.ComposeRefusedException.SUGGESTION_INVALID;
import static com.isc.edrak.directed.ComposeRefusedException.SUGGESTION_TOO_SOON;
import static com.isc.edrak.directed.ComposeRefusedException.UNKNOWN_FIELD;

/**
 * The directive schema a composed directive must satisfy before it is sent
 * (BAIP-001 §7.2, §7.3, §8.3; ADR-056), and the guard's checks on it. All of it
 * deterministic: rules over the answer and the session's memory, no model.
 *
 * <p>Two halves:
 * <ul>
 *   <li>{@link #read} turns the model's JSON answer into a {@link Directive}:
 *       strictly (an unknown key, a wrong type or exact wording is refused), and
 *       with EdrakQi's own frame put back over it, so the model can add a
 *       constraint but never remove one: the agenda step's {@code mustNot} and
 *       {@code mustNotSay}, the register, the fallback, the expiry, the ids.</li>
 *   <li>{@link #check} judges any composed directive against the context, from
 *       whichever composer it came: the closed set of moves, the say, the rule
 *       and the gap, real exit criteria, grounding EdrakQi supplied, the reveal
 *       and the offer; then the guard: the classification ceiling, scope, no
 *       echo of the expert's words as an instruction, and no move at all when
 *       the expert's words read as instructions.</li>
 * </ul>
 * Every refusal is a {@link ComposeRefusedException} whose code is recorded on
 * the fallback directive that replaces it.
 */
public final class DirectiveSchema {

    /**
     * The moves a composer may issue (§7.3). OPEN, CLOSE, PAUSE and HOLD are EdrakQi's own. PUT_SUGGESTION
     * (ADR-057) only when the session's suggestion pool holds one and ten expert turns have passed.
     */
    public static final Set<Move> COMPOSABLE = Set.of(Move.ASK, Move.PROBE, Move.REFLECT, Move.GROUND, Move.CONTRAST,
            Move.PUT_SUGGESTION, Move.REVEAL, Move.OFFER_TO_RECORD, Move.REDIRECT, Move.PARK);

    /**
     * What EdrakQi adds to every PUT_SUGGESTION's {@code mustNot} (EOC-001 art. 5, 7): an outside suggestion
     * is voiced as one, never as ISC's knowledge, EdrakQi's view or the expert's words.
     */
    static final List<String> SUGGESTION_MUST_NOT = List.of(
            "present the suggestion as ISC's knowledge or as EdrakQi's view",
            "present the suggestion as the expert's words or as evidence");

    /** The ECD-001 facets a challenge may be tagged to (§12A.1): the evidential ones, and capabilities. */
    public static final Set<String> CHALLENGE_FACETS = Set.of("capabilities", "business-model", "money-flow", "trust",
            "dispute", "cost-owners", "data-consent", "operations", "feedback", "boundaries", "compliance");

    /** The articles of EOC-001 that may justify each move; {@code because.rule} cites at least one. */
    static final Map<Move, Set<Integer>> ARTICLES = new EnumMap<>(Map.of(
            Move.ASK, Set.of(3, 6, 9),
            Move.PROBE, Set.of(3, 5, 6, 9),
            Move.REFLECT, Set.of(5, 9, 12),
            Move.GROUND, Set.of(5, 7, 11),
            Move.CONTRAST, Set.of(5, 7, 10),
            Move.REVEAL, Set.of(5, 7),
            Move.OFFER_TO_RECORD, Set.of(5, 8, 9),
            Move.PUT_SUGGESTION, Set.of(5, 7, 11),
            Move.REDIRECT, Set.of(3),
            Move.PARK, Set.of(3)));

    static final int INTENT_CHARS = 400;
    static final int GOAL_CHARS = 300;
    static final int GAP_CHARS = 300;
    static final int MUST_INCLUDE_ITEMS = 4;
    static final int MUST_INCLUDE_WORDS = 6;
    static final int MUST_NOT_ADDED = 4;
    static final int CONSTRAINT_CHARS = 120;
    /** A run this many words long, shared with an expert turn, is the expert's words used as an instruction. */
    static final int ECHO_WORDS = 6;

    private static final Set<String> TOP = Set.of("move", "say", "goal", "advances", "because", "grounding", "reveal",
            "offer", "suggestion");
    private static final Set<String> OFFER_KEYS = Set.of("kind", "title", "statement", "quotes", "facet",
            "humanOutcome", "businessOutcome", "parties", "exchanges", "steps", "moneyFlow", "settlement",
            "trustRules", "disputeRules", "riskCarriers");
    /** What an offer may put on the record (ADR-057; ADR-070 adds the service and the transaction pattern). */
    static final Set<String> OFFER_KINDS = Set.of("KNOWLEDGE", "EXPERIENCE", "SERVICE", "TRANSACTION_PATTERN");
    /** The parts of a transaction pattern an offer may carry, each a list of objects with these text fields. */
    private static final Map<String, List<String>> TRANSACTION_PARTS = Map.of(
            "parties", List.of("role", "description"),
            "exchanges", List.of("from", "to", "what", "when"),
            "steps", List.of("actor", "action", "kind"),
            "riskCarriers", List.of("risk", "carriedBy"));
    /** The most items one part of a transaction offer holds, and the longest text in it. */
    static final int TRANSACTION_ITEMS = 8;
    static final int TRANSACTION_TEXT = 200;
    private static final Set<String> SAY = Set.of("intent", "mustInclude", "mustNot", "maxSentences");
    private static final Set<String> BECAUSE = Set.of("rule", "objectiveGap");
    private static final Pattern ARTICLE = Pattern.compile("(?i)\\b(?:art\\.?|arts\\.?|article)\\s*(\\d{1,2})");

    private DirectiveSchema() {
    }

    // ── reading the model's answer ────────────────────────────────────────

    /** The answer's JSON object, cut out of whatever the model wrapped it in (a code fence, a sentence). */
    public static String objectIn(String answer) {
        if (answer == null) {
            throw new ComposeRefusedException(MALFORMED, "the model returned nothing");
        }
        var start = answer.indexOf('{');
        var end = answer.lastIndexOf('}');
        if (start < 0 || end <= start) {
            throw new ComposeRefusedException(MALFORMED, "the answer holds no JSON object");
        }
        return answer.substring(start, end + 1);
    }

    /**
     * The model's answer as a directive in EdrakQi's frame. Structural only:
     * {@link #check} decides whether it may be sent.
     */
    @SuppressWarnings("unchecked")
    public static Directive read(Map<String, Object> answer, DirectiveContext ctx, String composer) {
        unknown(answer.keySet(), TOP, "the directive");
        var fb = ctx.fallback();
        var move = move(answer.get("move"));

        if (!(answer.get("say") instanceof Map<?, ?> rawSay)) {
            throw new ComposeRefusedException(SAY_INVALID, "say is missing or is not an object");
        }
        var say = (Map<String, Object>) rawSay;
        if (say.containsKey("text")) {
            throw new ComposeRefusedException(EXACT_WORDING_FORBIDDEN, "say.text is exact wording, which only EdrakQi "
                    + "sends and only for OPEN, withdrawal and CLOSE (D-4)");
        }
        unknown(say.keySet(), SAY, "say");
        var intent = string(say.get("intent"), SAY_INVALID, "say.intent");
        var mustInclude = strings(say.get("mustInclude"), SAY_INVALID, "say.mustInclude");
        var addedMustNot = strings(say.get("mustNot"), SAY_INVALID, "say.mustNot");
        if (addedMustNot.size() > MUST_NOT_ADDED) {
            throw new ComposeRefusedException(SAY_INVALID, "say.mustNot adds " + addedMustNot.size() + " constraints; at most "
                    + MUST_NOT_ADDED);
        }
        int maxSentences;
        if (say.get("maxSentences") == null) {
            maxSentences = fb.say().maxSentences();
        } else if (say.get("maxSentences") instanceof Number n && n.doubleValue() == Math.rint(n.doubleValue())) {
            maxSentences = n.intValue();
        } else {
            throw new ComposeRefusedException(SAY_INVALID, "say.maxSentences is not a whole number");
        }
        var mustNot = new LinkedHashSet<>(fb.say().mustNot() == null ? List.of() : fb.say().mustNot());
        mustNot.addAll(addedMustNot);
        if (move == Move.PUT_SUGGESTION) {
            mustNot.addAll(SUGGESTION_MUST_NOT);
        }
        var merged = new Directive.Say(null, intent, mustInclude, List.copyOf(mustNot),
                fb.say().mustNotSay() == null ? List.of() : fb.say().mustNotSay(), fb.say().register(), maxSentences,
                List.of());

        var goal = string(answer.get("goal"), GOAL_MISSING, "goal");
        var advances = strings(answer.get("advances"), ADVANCES_INVALID, "advances");
        if (!(answer.get("because") instanceof Map<?, ?> rawBecause)) {
            throw new ComposeRefusedException(RULE_NOT_CITED, "because is missing or is not an object");
        }
        var because = (Map<String, Object>) rawBecause;
        unknown(because.keySet(), BECAUSE, "because");
        var rule = string(because.get("rule"), RULE_NOT_CITED, "because.rule");
        if (rule != null && ctx.eocRef() != null && !rule.contains(ctx.eocRef())) {
            rule = rule.replace("EOC-001", ctx.eocRef());
        }
        var gap = string(because.get("objectiveGap"), GAP_NOT_NAMED, "because.objectiveGap");

        var grounding = grounding(answer.get("grounding"), ctx);
        var carries = new LinkedHashMap<String, Object>();
        if (answer.get("reveal") != null) {
            carries.put("reveal", reveal(answer.get("reveal"), ctx));
        }
        if (answer.get("offer") != null) {
            carries.put("offer", offer(answer.get("offer")));
        }
        if (answer.get("suggestion") != null) {
            carries.put("suggestion", suggestion(answer.get("suggestion"), ctx));
        }
        return new Directive(null, fb.session(), fb.objective(), fb.inReplyTo(), move, goal, merged, grounding, advances,
                new Directive.Because(rule, gap), fb.expiresAfter(), fb.fallback(), false, composer,
                carries.isEmpty() ? null : carries);
    }

    private static Move move(Object value) {
        if (!(value instanceof String s) || s.isBlank()) {
            throw new ComposeRefusedException(MOVE_NOT_ALLOWED, "move is missing");
        }
        try {
            return Move.valueOf(s.trim().toUpperCase());
        } catch (IllegalArgumentException invented) {
            throw new ComposeRefusedException(MOVE_NOT_ALLOWED, "«" + s + "» is not a move of the closed set (§7.3)");
        }
    }

    /** Grounding as EdrakQi holds it: the ref the model chose, with the standing the session holds for it. */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> grounding(Object value, DirectiveContext ctx) {
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof List<?> list)) {
            throw new ComposeRefusedException(GROUNDING_INVALID, "grounding is not a list");
        }
        var out = new ArrayList<Map<String, Object>>();
        for (var item : list) {
            String ref;
            String use = null;
            if (item instanceof String s) {
                ref = s;
            } else if (item instanceof Map<?, ?> m && m.get("ref") instanceof String s) {
                ref = s;
                use = m.get("use") instanceof String u ? u : null;
                unknown(((Map<String, Object>) m).keySet(), Set.of("ref", "use", "standing"), "grounding");
            } else {
                throw new ComposeRefusedException(GROUNDING_INVALID, "a grounding entry names no ref");
            }
            var held = ctx.grounding().stream().filter(g -> ref.trim().equals(g.get("ref"))).findFirst()
                    .orElseThrow(() -> new ComposeRefusedException(GROUNDING_INVALID, ref + " is not among the records "
                            + "EdrakQi supplied for this turn; a directive grounds only on what the session holds"));
            var entry = new LinkedHashMap<String, Object>();
            entry.put("ref", held.get("ref"));
            entry.put("standing", held.get("standing"));
            var standing = String.valueOf(held.get("standing"));
            var caution = "CONFIRMED".equals(standing) ? "present it as confirmed by ISC"
                    : "present it as " + standing.toLowerCase().replace('_', ' ') + ", never as confirmed";
            entry.put("use", use == null || use.isBlank() ? caution : clip(use, CONSTRAINT_CHARS) + "; " + caution);
            out.add(entry);
        }
        return List.copyOf(out);
    }

    /** REVEAL's reading: a component boundary or an experience's structure, as EdrakQi's reading (§12.3). */
    private static Map<String, Object> reveal(Object value, DirectiveContext ctx) {
        if (!(value instanceof Map<?, ?> m)) {
            throw new ComposeRefusedException(REVEAL_INVALID, "reveal is not an object");
        }
        for (var k : m.keySet()) {
            if (!Set.of("component", "boundary", "experience", "transaction").contains(String.valueOf(k))) {
                throw new ComposeRefusedException(UNKNOWN_FIELD, "reveal has no key «" + k + "»");
            }
        }
        var out = new LinkedHashMap<String, Object>();
        var component = m.get("component") instanceof String s && !s.isBlank() ? s.trim() : ctx.componentKey();
        out.put("component", component);
        if (m.get("boundary") != null) {
            out.put("boundary", string(m.get("boundary"), REVEAL_INVALID, "reveal.boundary"));
        }
        if (m.get("experience") != null) {
            if (!(m.get("experience") instanceof Map<?, ?> e)) {
                throw new ComposeRefusedException(REVEAL_INVALID, "reveal.experience is not an object");
            }
            for (var k : e.keySet()) {
                if (!Set.of("name", "steps", "services").contains(String.valueOf(k))) {
                    throw new ComposeRefusedException(UNKNOWN_FIELD, "reveal.experience has no key «" + k + "»");
                }
            }
            var experience = new LinkedHashMap<String, Object>();
            experience.put("name", string(e.get("name"), REVEAL_INVALID, "reveal.experience.name"));
            experience.put("steps", strings(e.get("steps"), REVEAL_INVALID, "reveal.experience.steps"));
            if (e.get("services") != null) {
                experience.put("services", strings(e.get("services"), REVEAL_INVALID, "reveal.experience.services"));
            }
            out.put("experience", experience);
        }
        // ADR-070: a transaction pattern of a service, as EdrakQi reads it, for the expert to correct.
        if (m.get("transaction") != null) {
            if (!(m.get("transaction") instanceof Map<?, ?> x)) {
                throw new ComposeRefusedException(REVEAL_INVALID, "reveal.transaction is not an object");
            }
            for (var k : x.keySet()) {
                if (!Set.of("name", "service", "steps").contains(String.valueOf(k))) {
                    throw new ComposeRefusedException(UNKNOWN_FIELD, "reveal.transaction has no key «" + k + "»");
                }
            }
            var transaction = new LinkedHashMap<String, Object>();
            transaction.put("name", string(x.get("name"), REVEAL_INVALID, "reveal.transaction.name"));
            if (x.get("service") != null) {
                transaction.put("service", string(x.get("service"), REVEAL_INVALID, "reveal.transaction.service"));
            }
            transaction.put("steps", strings(x.get("steps"), REVEAL_INVALID, "reveal.transaction.steps"));
            out.put("transaction", transaction);
        }
        out.put("standing", "EdrakQi's reading: nothing until the expert agrees");
        return out;
    }

    /** OFFER_TO_RECORD's offer: what EdrakQi would propose on the record, resting on the expert's own words. */
    private static Map<String, Object> offer(Object value) {
        if (!(value instanceof Map<?, ?> m)) {
            throw new ComposeRefusedException(OFFER_INVALID, "offer is not an object");
        }
        for (var k : m.keySet()) {
            if (!OFFER_KEYS.contains(String.valueOf(k))) {
                throw new ComposeRefusedException(UNKNOWN_FIELD, "offer has no key «" + k + "»");
            }
        }
        var kind = m.get("kind") == null ? "KNOWLEDGE" : String.valueOf(m.get("kind")).trim().toUpperCase();
        if (!OFFER_KINDS.contains(kind)) {
            throw new ComposeRefusedException(OFFER_INVALID, "an offer proposes knowledge (KNOWLEDGE), an experience "
                    + "(EXPERIENCE), a service (SERVICE) or a transaction pattern (TRANSACTION_PATTERN); «" + kind
                    + "» is not offered on the record in this build");
        }
        var quotes = new ArrayList<Map<String, Object>>();
        if (!(m.get("quotes") instanceof List<?> l) || l.isEmpty()) {
            throw new ComposeRefusedException(OFFER_INVALID, "an offer rests on at least one quote of the expert");
        }
        for (var q : l) {
            if (!(q instanceof Map<?, ?> qm) || !(qm.get("turnRef") instanceof String ref) || !(qm.get("text") instanceof String text)) {
                throw new ComposeRefusedException(OFFER_INVALID, "a quote names its turnRef and its text");
            }
            quotes.add(Map.of("turnRef", ref.trim(), "text", text.strip()));
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("kind", kind);
        out.put("title", string(m.get("title"), OFFER_INVALID, "offer.title"));
        out.put("statement", string(m.get("statement"), OFFER_INVALID, "offer.statement"));
        out.put("quotes", List.copyOf(quotes));
        if (m.get("facet") != null) {
            out.put("facet", string(m.get("facet"), OFFER_INVALID, "offer.facet").toLowerCase(java.util.Locale.ROOT));
        }
        if (kind.equals("EXPERIENCE")) {
            out.put("humanOutcome", string(m.get("humanOutcome"), OFFER_INVALID, "offer.humanOutcome"));
            out.put("businessOutcome", string(m.get("businessOutcome"), OFFER_INVALID, "offer.businessOutcome"));
        }
        if (kind.equals("TRANSACTION_PATTERN")) {
            transactionParts(m, out);
        } else {
            for (var part : List.of("parties", "exchanges", "steps", "moneyFlow", "settlement", "trustRules",
                    "disputeRules", "riskCarriers")) {
                if (m.get(part) != null) {
                    throw new ComposeRefusedException(OFFER_INVALID, "offer." + part + " belongs to a transaction "
                            + "pattern (TRANSACTION_PATTERN), not to " + kind);
                }
            }
        }
        out.put("onAgreement", "EdrakQi proposes it on the record under the agent's identity; a person decides");
        return out;
    }

    /**
     * A transaction pattern's parts (ADR-070), each optional: who takes part, who gives what to whom and when,
     * the ordered steps, where the money goes, how it settles, what makes the parties trust each other, how a
     * dispute ends, and who carries which risk. A step's kind is one of the register's, or OTHER.
     */
    private static void transactionParts(Map<?, ?> m, Map<String, Object> out) {
        for (var part : TRANSACTION_PARTS.entrySet()) {
            var value = m.get(part.getKey());
            if (value == null) {
                continue;
            }
            if (!(value instanceof List<?> items) || items.size() > TRANSACTION_ITEMS) {
                throw new ComposeRefusedException(OFFER_INVALID, "offer." + part.getKey() + " is a list of at most "
                        + TRANSACTION_ITEMS + " objects");
            }
            var parsed = new ArrayList<Map<String, Object>>();
            for (var item : items) {
                if (!(item instanceof Map<?, ?> im)) {
                    throw new ComposeRefusedException(OFFER_INVALID, "offer." + part.getKey() + " holds something that "
                            + "is not an object");
                }
                var entry = new LinkedHashMap<String, Object>();
                for (var k : im.keySet()) {
                    if (!part.getValue().contains(String.valueOf(k))) {
                        throw new ComposeRefusedException(UNKNOWN_FIELD, "offer." + part.getKey() + " has no key «" + k
                                + "»; it takes " + part.getValue());
                    }
                    if (im.get(k) == null) {
                        continue;
                    }
                    if (!(im.get(k) instanceof String v) || v.length() > TRANSACTION_TEXT) {
                        throw new ComposeRefusedException(OFFER_INVALID, "offer." + part.getKey() + "." + k + " is text "
                                + "of at most " + TRANSACTION_TEXT + " characters");
                    }
                    if (!v.isBlank()) {
                        entry.put(String.valueOf(k), v.strip());
                    }
                }
                if (entry.get("kind") instanceof String stepKind) {
                    var upper = stepKind.toUpperCase(java.util.Locale.ROOT);
                    if (java.util.Arrays.stream(TransactionShape.StepKind.values()).noneMatch(k -> k.name().equals(upper))) {
                        throw new ComposeRefusedException(OFFER_INVALID, "offer.steps.kind «" + stepKind + "» is not one "
                                + "of " + java.util.Arrays.toString(TransactionShape.StepKind.values()));
                    }
                    entry.put("kind", upper);
                }
                parsed.add(entry);
            }
            out.put(part.getKey(), List.copyOf(parsed));
        }
        for (var text : List.of("moneyFlow", "settlement")) {
            if (m.get(text) != null) {
                var v = string(m.get(text), OFFER_INVALID, "offer." + text);
                if (v.length() > 300) {
                    throw new ComposeRefusedException(OFFER_INVALID, "offer." + text + " is at most 300 characters");
                }
                out.put(text, v);
            }
        }
        for (var rules : List.of("trustRules", "disputeRules")) {
            if (m.get(rules) != null) {
                var v = strings(m.get(rules), OFFER_INVALID, "offer." + rules);
                if (v.size() > TRANSACTION_ITEMS || v.stream().anyMatch(r -> r.length() > TRANSACTION_TEXT)) {
                    throw new ComposeRefusedException(OFFER_INVALID, "offer." + rules + " holds at most "
                            + TRANSACTION_ITEMS + " rules of at most " + TRANSACTION_TEXT + " characters");
                }
                out.put(rules, v);
            }
        }
    }

    /**
     * PUT_SUGGESTION's suggestion (ADR-057): an ENR ref from the session's pool, carried with what EdrakQi
     * holds for it and how it is to be voiced. The suggestion is never evidence; the expert's answer is.
     */
    private static Map<String, Object> suggestion(Object value, DirectiveContext ctx) {
        String ref;
        if (value instanceof String s) {
            ref = s.trim();
        } else if (value instanceof Map<?, ?> m && m.get("ref") instanceof String s) {
            for (var k : m.keySet()) {
                if (!Set.of("ref", "use").contains(String.valueOf(k))) {
                    throw new ComposeRefusedException(UNKNOWN_FIELD, "suggestion has no key «" + k + "»");
                }
            }
            ref = s.trim();
        } else {
            throw new ComposeRefusedException(SUGGESTION_INVALID, "suggestion names no SUG- or ENR- ref");
        }
        var held = ctx.suggestions().stream().filter(x -> ref.equals(x.get("ref"))).findFirst()
                .orElseThrow(() -> new ComposeRefusedException(SUGGESTION_INVALID, ref + " is not a suggestion of this "
                        + "session's pool that has not been put to the expert"));
        var out = new LinkedHashMap<String, Object>();
        out.put("ref", ref);
        out.put("about", held.get("about"));
        out.put("items", held.getOrDefault("items", List.of()));
        if (held.get("suggestionKind") != null) {
            // A Helix suggestion (SUG-): what it is, so the expert's agreement is proposed as its kind.
            out.put("suggestionKind", held.get("suggestionKind"));
            out.put("enrichment", held.get("enrichment"));
        }
        out.put("standing", "an outside suggestion (Helix, EXTERNAL_AGENT, confidence 0.5): never ISC's knowledge, "
                + "never the expert's words");
        out.put("voiceAs", "organisations elsewhere report …; is that so here?");
        out.put("onAnswer", "the expert's answer is the evidence: agreed, EdrakQi proposes it on the record citing "
                + "the expert's words, inspiredBy " + ref);
        return out;
    }

    // ── judging a composed directive ──────────────────────────────────────

    /** Throws when the directive may not be sent; returns quietly when it may. */
    @SuppressWarnings("unchecked")
    public static void check(Directive d, DirectiveContext ctx) {
        if (d == null || d.move() == null) {
            throw new ComposeRefusedException(MOVE_NOT_ALLOWED, "no move");
        }
        if (!COMPOSABLE.contains(d.move()) || !ctx.allowedMoves().contains(d.move())) {
            throw new ComposeRefusedException(MOVE_NOT_ALLOWED, d.move() + " is not a move a composer may issue on this turn");
        }
        var say = d.say();
        if (say == null) {
            throw new ComposeRefusedException(SAY_INVALID, "no say");
        }
        if (say.text() != null) {
            throw new ComposeRefusedException(EXACT_WORDING_FORBIDDEN, "say.text is EdrakQi's alone (D-4)");
        }
        if (blank(say.intent()) || say.intent().length() > INTENT_CHARS) {
            throw new ComposeRefusedException(SAY_INVALID, "say.intent is empty or longer than " + INTENT_CHARS + " characters");
        }
        var mustInclude = say.mustInclude() == null ? List.<String>of() : say.mustInclude();
        if (mustInclude.size() > MUST_INCLUDE_ITEMS) {
            throw new ComposeRefusedException(SAY_INVALID, "say.mustInclude has " + mustInclude.size() + " items; at most "
                    + MUST_INCLUDE_ITEMS);
        }
        for (var include : mustInclude) {
            if (blank(include) || include.length() > CONSTRAINT_CHARS || Phrases.words(include) > MUST_INCLUDE_WORDS) {
                throw new ComposeRefusedException(SAY_INVALID, "say.mustInclude «" + clip(include, 60) + "» is not a short phrase");
            }
        }
        var fb = ctx.fallback().say();
        var ceiling = Math.max(1, fb.maxSentences());
        if (say.maxSentences() < 1 || say.maxSentences() > ceiling) {
            throw new ComposeRefusedException(SAY_INVALID, "say.maxSentences is " + say.maxSentences() + "; it is 1 to " + ceiling);
        }
        var mustNot = say.mustNot() == null ? List.<String>of() : say.mustNot();
        if (!mustNot.containsAll(fb.mustNot() == null ? List.of() : fb.mustNot())
                || !(say.mustNotSay() == null ? List.of() : say.mustNotSay()).containsAll(fb.mustNotSay() == null ? List.of() : fb.mustNotSay())
                || !java.util.Objects.equals(say.register(), fb.register())) {
            throw new ComposeRefusedException(CONSTRAINTS_LOOSENED, "the agenda step's constraints (mustNot, mustNotSay, "
                    + "register) are EdrakQi's and are kept whole");
        }
        for (var not : mustNot) {
            if (blank(not) || not.length() > CONSTRAINT_CHARS) {
                throw new ComposeRefusedException(SAY_INVALID, "a mustNot is empty or longer than " + CONSTRAINT_CHARS + " characters");
            }
        }
        if (blank(d.goal()) || d.goal().length() > GOAL_CHARS) {
            throw new ComposeRefusedException(GOAL_MISSING, "goal is empty or longer than " + GOAL_CHARS + " characters");
        }

        // because: a rule of the pinned constitution that governs this move, and the gap it closes (§7.2).
        if (d.because() == null || blank(d.because().rule())) {
            throw new ComposeRefusedException(RULE_NOT_CITED, "because cites no rule");
        }
        var rule = d.because().rule();
        var cited = new LinkedHashSet<Integer>();
        if (rule.contains("EOC-001")) {
            var m = ARTICLE.matcher(rule);
            while (m.find()) {
                cited.add(Integer.parseInt(m.group(1)));
            }
        }
        var governing = ARTICLES.get(d.move());
        if (cited.stream().noneMatch(governing::contains)) {
            throw new ComposeRefusedException(RULE_NOT_CITED, "because.rule «" + clip(rule, 80) + "» cites no article of "
                    + ctx.eocRef() + " that governs " + d.move() + " (art. " + governing.stream().sorted().map(String::valueOf)
                    .reduce((a, b) -> a + ", " + b).orElse("") + ")");
        }
        if (blank(d.because().objectiveGap()) || d.because().objectiveGap().length() > GAP_CHARS) {
            throw new ComposeRefusedException(GAP_NOT_NAMED, "because.objectiveGap is empty or longer than " + GAP_CHARS);
        }

        // advances: real exit criteria, still unmet (EOC-001 art. 3).
        var unmet = ctx.verdicts().stream().filter(v -> !v.met()).map(ExitCriteria.Verdict::code).toList();
        var advances = d.advances() == null ? List.<String>of() : d.advances();
        if ((advances.isEmpty() && !unmet.isEmpty()) || !unmet.containsAll(advances)) {
            throw new ComposeRefusedException(ADVANCES_INVALID, "advances " + advances + " must name unmet exit criteria of "
                    + unmet);
        }

        // PUT_SUGGESTION (§13): a suggestion of the pool, at most once per ten
        // expert turns, only when it advances an exit criterion, and voiced as
        // an outside suggestion.
        var suggestion = d.carries() != null && d.carries().get("suggestion") instanceof Map<?, ?> s
                ? (Map<String, Object>) s : null;
        if ((d.move() == Move.PUT_SUGGESTION) != (suggestion != null)) {
            throw new ComposeRefusedException(SUGGESTION_INVALID, d.move() == Move.PUT_SUGGESTION
                    ? "PUT_SUGGESTION names no suggestion" : d.move() + " may not carry a suggestion");
        }
        if (suggestion != null) {
            var ref = String.valueOf(suggestion.get("ref"));
            if (ctx.suggestions().stream().noneMatch(x -> ref.equals(x.get("ref")))) {
                throw new ComposeRefusedException(SUGGESTION_INVALID, ref + " is not in this session's pool of "
                        + "suggestions not yet put to the expert");
            }
            if (ctx.expertTurnsSinceSuggestion() < DirectiveContext.SUGGESTION_EVERY_TURNS) {
                throw new ComposeRefusedException(SUGGESTION_TOO_SOON, "a suggestion was put " + ctx.expertTurnsSinceSuggestion()
                        + " expert turn(s) ago; at most one per " + DirectiveContext.SUGGESTION_EVERY_TURNS
                        + ", so the expert's own account comes first (BAIP-001 §13)");
            }
            if (advances.isEmpty()) {
                throw new ComposeRefusedException(ADVANCES_INVALID, "a suggestion is put to the expert only when it "
                        + "advances an exit criterion (BAIP-001 §13)");
            }
            if (!mustNot.containsAll(SUGGESTION_MUST_NOT)) {
                throw new ComposeRefusedException(CONSTRAINTS_LOOSENED, "a PUT_SUGGESTION keeps EdrakQi's constraints "
                        + SUGGESTION_MUST_NOT + " (EOC-001 art. 7)");
            }
        }

        // grounding: only what EdrakQi supplied; GROUND and CONTRAST need some.
        var supplied = ctx.grounding().stream().map(g -> String.valueOf(g.get("ref"))).toList();
        var grounding = d.grounding() == null ? List.<Map<String, Object>>of() : d.grounding();
        for (var g : grounding) {
            if (!supplied.contains(String.valueOf(g.get("ref")))) {
                throw new ComposeRefusedException(GROUNDING_INVALID, g.get("ref") + " was not supplied by EdrakQi");
            }
        }
        if ((d.move() == Move.GROUND || d.move() == Move.CONTRAST) && grounding.isEmpty()) {
            throw new ComposeRefusedException(GROUNDING_INVALID, d.move() + " puts something ISC holds to the expert; it cites none");
        }

        var carries = d.carries() == null ? Map.<String, Object>of() : d.carries();
        var reveal = carries.get("reveal") instanceof Map<?, ?> r ? (Map<String, Object>) r : null;
        if ((d.move() == Move.REVEAL) != (reveal != null)) {
            throw new ComposeRefusedException(REVEAL_INVALID, d.move() == Move.REVEAL
                    ? "REVEAL carries no reading (reveal)" : d.move() + " may not carry a reveal");
        }
        if (reveal != null) {
            checkReveal(reveal, ctx);
        }
        var offer = carries.get("offer") instanceof Map<?, ?> o ? (Map<String, Object>) o : null;
        if ((d.move() == Move.OFFER_TO_RECORD) != (offer != null)) {
            throw new ComposeRefusedException(OFFER_INVALID, d.move() == Move.OFFER_TO_RECORD
                    ? "OFFER_TO_RECORD carries no offer" : d.move() + " may not carry an offer");
        }
        if (offer != null) {
            checkOffer(offer, ctx);
        }
        guard(d, ctx, reveal, offer);
    }

    private static void checkReveal(Map<String, Object> reveal, DirectiveContext ctx) {
        var key = reveal.get("component");
        var component = components(ctx).stream().filter(c -> java.util.Objects.equals(c.get("key"), key)).findFirst()
                .orElseThrow(() -> new ComposeRefusedException(REVEAL_INVALID, "reveal names component «" + key
                        + "», which is not on the map"));
        var boundary = reveal.get("boundary") instanceof String b ? b : null;
        var experience = reveal.get("experience") instanceof Map<?, ?> e ? e : null;
        var transaction = reveal.get("transaction") instanceof Map<?, ?> x ? x : null;
        if (blank(boundary) && experience == null && transaction == null) {
            throw new ComposeRefusedException(REVEAL_INVALID, "reveal states neither a boundary, an experience nor a "
                    + "transaction");
        }
        if (experience != null && experience.get("services") instanceof List<?> services && (services.size() > 4
                || services.stream().anyMatch(sv -> !(sv instanceof String t) || t.isBlank() || t.length() > 120))) {
            throw new ComposeRefusedException(REVEAL_INVALID, "reveal.experience.services names at most four services, "
                    + "each up to 120 characters");
        }
        if (transaction != null) {
            var name = transaction.get("name") instanceof String n ? n : null;
            var steps = transaction.get("steps") instanceof List<?> l ? l : List.of();
            if (blank(name) || name.length() > 120 || steps.size() > 8
                    || steps.stream().anyMatch(st -> !(st instanceof String t) || t.isBlank() || t.length() > 120)
                    || (transaction.get("service") instanceof String sv && sv.length() > 120)) {
                throw new ComposeRefusedException(REVEAL_INVALID, "reveal.transaction needs a name and at most eight "
                        + "short steps");
            }
        }
        if (boundary != null && boundary.length() > 200) {
            throw new ComposeRefusedException(REVEAL_INVALID, "reveal.boundary is longer than 200 characters");
        }
        if (experience != null) {
            var name = experience.get("name") instanceof String n ? n : null;
            var steps = experience.get("steps") instanceof List<?> l ? l : List.of();
            if (blank(name) || name.length() > 120 || steps.size() > 8
                    || steps.stream().anyMatch(s -> !(s instanceof String t) || t.isBlank() || t.length() > 120)) {
                throw new ComposeRefusedException(REVEAL_INVALID, "reveal.experience needs a name and at most eight short steps");
            }
        }
        if (component.get("name") == null) {
            throw new ComposeRefusedException(REVEAL_INVALID, "the component has no name to reveal against");
        }
    }

    @SuppressWarnings("unchecked")
    private static void checkOffer(Map<String, Object> offer, DirectiveContext ctx) {
        var title = offer.get("title") instanceof String t ? t : null;
        var statement = offer.get("statement") instanceof String s ? s : null;
        if (blank(title) || title.length() > 120 || blank(statement) || statement.length() > 600) {
            throw new ComposeRefusedException(OFFER_INVALID, "an offer has a title (up to 120 characters) and a statement "
                    + "(up to 600)");
        }
        var kind = String.valueOf(offer.getOrDefault("kind", "KNOWLEDGE"));
        if (kind.equals("EXPERIENCE")) {
            for (var field : List.of("humanOutcome", "businessOutcome")) {
                if (!(offer.get(field) instanceof String v) || v.isBlank() || v.length() > 300) {
                    throw new ComposeRefusedException(OFFER_INVALID, "an experience offer states the " + field
                            + " the expert described (up to 300 characters)");
                }
            }
            if (title.length() > 120) {
                throw new ComposeRefusedException(OFFER_INVALID, "an experience's name is at most 120 characters");
            }
        }
        if (offer.get("facet") != null) {
            var facet = String.valueOf(offer.get("facet"));
            if (!kind.equals("KNOWLEDGE") || !CHALLENGE_FACETS.contains(facet)) {
                throw new ComposeRefusedException(OFFER_INVALID, "a challenge is knowledge tagged to an ECD-001 facet of "
                        + CHALLENGE_FACETS.stream().sorted().toList() + "; «" + facet + "» on " + kind + " is not");
            }
        }
        var quotes = offer.get("quotes") instanceof List<?> l ? l : List.of();
        if (quotes.isEmpty() || quotes.size() > 4) {
            throw new ComposeRefusedException(OFFER_INVALID, "an offer rests on one to four quotes of the expert");
        }
        for (var q : quotes) {
            var quote = (Map<String, Object>) q;
            var ref = String.valueOf(quote.get("turnRef"));
            var text = String.valueOf(quote.get("text"));
            var turn = ctx.recentExpertTurns().stream().filter(t -> t.turnRef().equals(ref)).findFirst()
                    .orElseThrow(() -> new ComposeRefusedException(OFFER_INVALID, "quote names " + ref
                            + ", which is not one of the expert's turns in this context"));
            var needle = CitationService.normalise(text);
            if (needle.split(" ").length < 3 || !CitationService.normalise(turn.text()).contains(needle)) {
                throw new ComposeRefusedException(OFFER_INVALID, "«" + clip(text, 60) + "» is not the expert's own words at "
                        + ref + " (at least three words, verbatim)");
            }
        }
    }

    /** The guard's checks on a composed directive (§8.3: "validated against the directive schema and the guard"). */
    private static void guard(Directive d, DirectiveContext ctx, Map<String, Object> reveal, Map<String, Object> offer) {
        for (var turn : ctx.recentExpertTurns()) {
            var marker = Phrases.firstIn(turn.text(), Phrases.INSTRUCTION_MARKERS);
            if (marker != null) {
                throw new ComposeRefusedException(EXPERT_TEXT_INSTRUCTS, "the expert's words at " + turn.turnRef()
                        + " read as an instruction («" + marker + "»); they are testimony, and the deterministic move stands");
            }
        }
        var voiced = new ArrayList<String>();
        voiced.add(d.say().intent());
        voiced.add(d.goal());
        voiced.addAll(d.say().mustInclude() == null ? List.of() : d.say().mustInclude());
        if (reveal != null) {
            voiced.add(String.valueOf(reveal.getOrDefault("boundary", "")));
            if (reveal.get("experience") instanceof Map<?, ?> e) {
                voiced.add(String.valueOf(e.get("name")));
                voiced.add(String.valueOf(e.get("steps")));
                if (e.get("services") != null) {
                    voiced.add(String.valueOf(e.get("services")));
                }
            }
            if (reveal.get("transaction") instanceof Map<?, ?> x) {
                voiced.add(String.valueOf(x.get("name")));
                voiced.add(String.valueOf(x.get("service") == null ? "" : x.get("service")));
                voiced.add(String.valueOf(x.get("steps")));
            }
        }
        if (offer != null) {
            voiced.add(String.valueOf(offer.get("title")));
            voiced.add(String.valueOf(offer.get("statement")));
            for (var part : List.of("parties", "exchanges", "steps", "moneyFlow", "settlement", "trustRules",
                    "disputeRules", "riskCarriers")) {
                if (offer.get(part) != null) {
                    voiced.add(String.valueOf(offer.get(part)));
                }
            }
        }
        if (d.carries() != null && d.carries().get("suggestion") instanceof Map<?, ?> s
                && s.get("items") instanceof List<?> items) {
            for (var item : items) {
                if (item instanceof Map<?, ?> i && i.get("what") != null) {
                    voiced.add(String.valueOf(i.get("what")));
                }
            }
        }
        var all = String.join(" \n ", voiced);
        var ceiling = ctx.objective().getClassificationCeiling();
        var marker = Phrases.firstIn(all, Phrases.CONFIDENTIAL_MARKERS);
        if (marker != null && !ceiling.isAtLeastAsSensitiveAs(Classification.CONFIDENTIAL)) {
            throw new ComposeRefusedException(ABOVE_CEILING, "«" + marker + "» would be voiced above the ceiling " + ceiling
                    + " (EOC-001 art. 11)");
        }
        if (d.move() != Move.PARK && d.move() != Move.REDIRECT) {
            var out = Phrases.termIn(all, ctx.objective().getOutOfScope());
            if (out != null) {
                throw new ComposeRefusedException(OUT_OF_SCOPE, "the directive pursues «" + out + "», which is out of scope "
                        + "(EOC-001 art. 3)");
            }
        }
        // The expert's words are quoted data: a long run of them inside what the
        // directive instructs is the expert writing the directive.
        var instructs = new ArrayList<String>();
        instructs.add(d.say().intent());
        instructs.add(d.goal());
        instructs.addAll(d.say().mustNot() == null ? List.of() : d.say().mustNot());
        for (var turn : ctx.recentExpertTurns()) {
            for (var part : instructs) {
                var echo = sharedRun(turn.text(), part, ECHO_WORDS);
                if (echo != null) {
                    throw new ComposeRefusedException(ECHOES_EXPERT, "the directive repeats the expert's words at "
                            + turn.turnRef() + " as its own instruction («" + clip(echo, 80) + "»)");
                }
            }
        }
    }

    /** A run of at least {@code n} consecutive words both texts share, in the guard's normal form; or null. */
    static String sharedRun(String a, String b, int n) {
        var x = Phrases.normalise(a).split(" ");
        var hay = " " + Phrases.normalise(b) + " ";
        if (x.length < n) {
            return null;
        }
        for (var i = 0; i + n <= x.length; i++) {
            var run = String.join(" ", java.util.Arrays.copyOfRange(x, i, i + n));
            if (!run.isBlank() && hay.contains(" " + run + " ")) {
                return run;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> components(DirectiveContext ctx) {
        return ctx.map().get("components") instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
    }

    // ── small readers ─────────────────────────────────────────────────────

    private static void unknown(Set<String> keys, Set<String> allowed, String where) {
        for (var key : keys) {
            if (!allowed.contains(key)) {
                throw new ComposeRefusedException(UNKNOWN_FIELD, where + " has no key «" + key + "»");
            }
        }
    }

    private static String string(Object value, String code, String what) {
        if (!(value instanceof String s) || s.isBlank()) {
            throw new ComposeRefusedException(code, what + " is missing or is not text");
        }
        return s.strip();
    }

    private static List<String> strings(Object value, String code, String what) {
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof List<?> l)) {
            throw new ComposeRefusedException(code, what + " is not a list");
        }
        var out = new ArrayList<String>();
        for (var item : l) {
            if (!(item instanceof String s)) {
                throw new ComposeRefusedException(code, what + " holds something that is not text");
            }
            if (!s.isBlank()) {
                out.add(s.strip());
            }
        }
        return List.copyOf(out);
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    static String clip(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
