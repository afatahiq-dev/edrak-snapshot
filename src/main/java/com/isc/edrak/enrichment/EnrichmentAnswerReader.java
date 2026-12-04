package com.isc.edrak.enrichment;

import com.isc.edrak.transaction.TransactionShape;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Reads what an external agent answered into suggestions, and nothing more.
 *
 * <p>The answer is untrusted text. It is searched for the first JSON object in
 * it — an agent asked for "only JSON" still wraps it in a sentence or a code
 * fence often enough — and only the fields asked for are taken from it, as
 * strings. Nothing in it is followed: a field that says "confirm this" is a
 * name that says "confirm this", stored and shown as data, and a key nobody
 * asked for is not read at all.
 *
 * <p>What is kept, and what is counted as skipped:
 * <ul>
 *   <li>An experience needs all four of name, intent, desired human outcome
 *       and desired business outcome, each a non-blank string. One lacking
 *       any is skipped and counted, never completed by guessing.</li>
 *   <li>A pain needs a non-blank statement. Its language is taken when it is
 *       a language tag, and is otherwise the language that was asked for. The
 *       challenges listed under an experience are pains too, in the language
 *       asked for; the same statement twice is kept once.</li>
 *   <li>At most {@link #MAX_EXPERIENCES} experiences and {@link #MAX_PAINS}
 *       pains are kept; the rest are counted as skipped, so a person is told
 *       that more was said than was proposed.</li>
 *   <li>Over-long words are cut and marked, at the lengths the record holds.</li>
 * </ul>
 */
public final class EnrichmentAnswerReader {

    public static final int MAX_EXPERIENCES = 5;
    public static final int MAX_PAINS = 10;
    /** Knowledge items kept from one answer (ADR-053 amendment 1). */
    public static final int MAX_KNOWLEDGE = 8;
    /** Transaction patterns kept from one answer (ADR-053 amendment 2). */
    public static final int MAX_TRANSACTION_PATTERNS = 5;
    /** Parties, exchanges, steps, rules or risks kept of one transaction pattern, each. */
    public static final int MAX_PARTS = 12;
    /** Similar pains named in one pain's weight. */
    public static final int MAX_SIMILAR_PAINS = 5;
    /** Places one suggestion may name, and the length of each word of one. */
    public static final int MAX_SEEN_IN = 5;
    static final int PLACE_CHARS = 120;
    static final int KNOWLEDGE_CHARS = 4000;
    static final int PRECONDITIONS = 10;
    static final int NAME_CHARS = 200;
    static final int TEXT_CHARS = 2000;
    static final int STATEMENT_CHARS = 1000;
    static final String CUT = "…";
    /** How many opening braces are tried before the answer is called unreadable. */
    private static final int ATTEMPTS = 50;
    private static final Pattern LANGUAGE = Pattern.compile("^[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})?$");

    private EnrichmentAnswerReader() {
    }

    /**
     * Where the advisor says a suggestion is found: an organisation, a country
     * or region, or both. Its words, kept as data and shown as plain text.
     */
    public record SeenIn(String organisation, String country) {

        public java.util.Map<String, String> asMap() {
            var out = new java.util.LinkedHashMap<String, String>();
            if (organisation != null) {
                out.put("organisation", organisation);
            }
            if (country != null) {
                out.put("country", country);
            }
            return out;
        }
    }

    /** @param grounds observed or inferred, why and on what (ADR-103 amendment 2, P3) */
    public record SuggestedExperience(String name, String intent, String desiredHumanOutcome,
                                      String desiredBusinessOutcome, List<SeenIn> seenIn, Grounds grounds) {

        public SuggestedExperience(String name, String intent, String desiredHumanOutcome,
                                   String desiredBusinessOutcome, List<SeenIn> seenIn) {
            this(name, intent, desiredHumanOutcome, desiredBusinessOutcome, seenIn, Grounds.UNSAID);
        }

        public SuggestedExperience(String name, String intent, String desiredHumanOutcome,
                                   String desiredBusinessOutcome) {
            this(name, intent, desiredHumanOutcome, desiredBusinessOutcome, List.of());
        }
    }

    public record SuggestedPain(String statement, String language, List<SeenIn> seenIn, Grounds grounds) {

        public SuggestedPain(String statement, String language, List<SeenIn> seenIn) {
            this(statement, language, seenIn, Grounds.UNSAID);
        }

        public SuggestedPain(String statement, String language) {
            this(statement, language, List.of());
        }
    }

    /** A knowledge item: a practice, rule of thumb, definition or regulation commonly met. */
    public record SuggestedKnowledge(String title, String content, boolean practice, List<SeenIn> seenIn,
                                     Grounds grounds) {

        public SuggestedKnowledge(String title, String content, boolean practice, List<SeenIn> seenIn) {
            this(title, content, practice, seenIn, Grounds.UNSAID);
        }
    }

    /** What the advisor drafted of a person's rough idea; {@code missing} names what it left out. */
    public record Draft(boolean readable, String intent, String desiredHumanOutcome, String desiredBusinessOutcome,
                        String trigger, List<String> preconditions, List<SuggestedPain> challenges,
                        List<SeenIn> seenIn, List<String> missing, int skipped) {
    }

    public record KnowledgeReading(boolean readable, List<SuggestedKnowledge> knowledge, int skipped) {
    }

    /**
     * @param readable whether a JSON object was found at all; an answer with
     *                 none is a failure to answer, not an answer of nothing
     */
    public record Reading(boolean readable, List<SuggestedExperience> experiences, List<SuggestedPain> pains,
                          int skipped) {

        static final Reading UNREADABLE = new Reading(false, List.of(), List.of(), 0);
    }

    public static Reading read(String text, String language, ObjectMapper json) {
        var root = firstObject(text, json);
        if (root == null) {
            return Reading.UNREADABLE;
        }
        var experiences = new ArrayList<SuggestedExperience>();
        var pains = new ArrayList<SuggestedPain>();
        var seen = new LinkedHashSet<String>();
        var skipped = 0;
        var challenges = new ArrayList<SuggestedPain>();

        for (var item : elements(root.path("experiences"))) {
            var name = string(item.path("name"), NAME_CHARS);
            var intent = string(item.path("intent"), TEXT_CHARS);
            var human = string(item.path("desiredHumanOutcome"), TEXT_CHARS);
            var business = string(item.path("desiredBusinessOutcome"), TEXT_CHARS);
            if (name == null || intent == null || human == null || business == null) {
                skipped++;
                continue;
            }
            var places = seenIn(item.path("seenIn"));
            if (experiences.size() >= MAX_EXPERIENCES) {
                skipped++;
            } else {
                experiences.add(new SuggestedExperience(name, intent, human, business, places,
                        Grounds.read(item, places)));
            }
            // The challenges of an experience over the cap are still challenges people meet.
            for (var challenge : elements(item.path("challenges"))) {
                var statement = challenge.isObject()
                        ? string(challenge.path("statement"), STATEMENT_CHARS)
                        : string(challenge, STATEMENT_CHARS);
                if (statement == null) {
                    skipped++;
                } else {
                    // P3 (H1): a challenge that says where it is seen is its own case; one that does not is met in
                    // the experience it belongs to, and stands on nothing it said of itself.
                    var own = challenge.isObject() ? seenIn(challenge.path("seenIn")) : List.<SeenIn>of();
                    var where = own.isEmpty() ? places : own;
                    challenges.add(new SuggestedPain(statement, language, where, Grounds.read(challenge, own)));
                }
            }
        }
        for (var item : elements(root.path("pains"))) {
            var statement = string(item.isObject() ? item.path("statement") : item, STATEMENT_CHARS);
            if (statement == null) {
                skipped++;
                continue;
            }
            var tag = item.isObject() ? string(item.path("language"), 16) : null;
            var places = item.isObject() ? seenIn(item.path("seenIn")) : List.<SeenIn>of();
            skipped += keep(pains, seen, new SuggestedPain(statement,
                    tag != null && LANGUAGE.matcher(tag).matches() ? tag : language, places,
                    Grounds.read(item, places)));
        }
        for (var challenge : challenges) {
            skipped += keep(pains, seen, challenge);
        }
        return new Reading(true, List.copyOf(experiences), List.copyOf(pains), skipped);
    }

    /**
     * Knowledge items: each needs a non-blank title and content; at most
     * {@link #MAX_KNOWLEDGE} are kept and the rest counted as skipped.
     */
    public static KnowledgeReading readKnowledge(String text, ObjectMapper json) {
        var root = firstObject(text, json);
        if (root == null) {
            return new KnowledgeReading(false, List.of(), 0);
        }
        var out = new ArrayList<SuggestedKnowledge>();
        var titles = new LinkedHashSet<String>();
        var skipped = 0;
        for (var item : elements(root.path("knowledge"))) {
            var title = string(item.path("title"), NAME_CHARS);
            var content = string(item.path("content"), KNOWLEDGE_CHARS);
            if (title == null || content == null) {
                skipped++;
                continue;
            }
            if (!titles.add(title)) {
                continue;
            }
            if (out.size() >= MAX_KNOWLEDGE) {
                skipped++;
                continue;
            }
            var kind = string(item.path("kind"), 32);
            var places = seenIn(item.path("seenIn"));
            out.add(new SuggestedKnowledge(title, content, kind != null && kind.equalsIgnoreCase("practice"),
                    places, Grounds.read(item, places)));
        }
        return new KnowledgeReading(true, List.copyOf(out), skipped);
    }

    /**
     * What experiences like it usually put in one facet (ADR-053 amendment 3), and the open question that asks a
     * person for it; the question is null when the advisor gave none.
     */
    public record SuggestedFacet(String code, String usually, String question, List<SeenIn> seenIn,
                                 Grounds grounds) {

        public SuggestedFacet(String code, String usually, String question, List<SeenIn> seenIn) {
            this(code, usually, question, seenIn, Grounds.UNSAID);
        }
    }

    public record FacetReading(boolean readable, List<SuggestedFacet> facets, int skipped) {
    }

    /**
     * Facets: each needs one of the codes asked about, once, and a non-blank {@code usually}; anything else is
     * skipped and counted. A code nobody asked about is not taken, whatever it says.
     */
    public static FacetReading readFacets(String text, java.util.Collection<String> asked, ObjectMapper json) {
        var root = firstObject(text, json);
        if (root == null) {
            return new FacetReading(false, List.of(), 0);
        }
        var out = new ArrayList<SuggestedFacet>();
        var taken = new LinkedHashSet<String>();
        var skipped = 0;
        for (var item : elements(root.path("facets"))) {
            var code = string(item.path("code"), 64);
            var usually = string(item.path("usually"), TEXT_CHARS);
            if (code == null || usually == null || !asked.contains(code) || !taken.add(code)) {
                skipped++;
                continue;
            }
            var places = seenIn(item.path("seenIn"));
            out.add(new SuggestedFacet(code, usually, string(item.path("question"), STATEMENT_CHARS), places,
                    Grounds.read(item, places)));
        }
        return new FacetReading(true, List.copyOf(out), skipped);
    }

    /** The metric Helix drafts for an experience's outcome (ADR-093); target null when it gave none. */
    public record SuggestedMetric(String name, String description, String unit, String direction, Double target,
                                  List<SeenIn> seenIn) {
    }

    /** One of ISC's principles Helix says the experience answers to, and why. */
    public record SuggestedPrinciple(String code, String why) {
    }

    public record FacetDraftReading(boolean readable, List<SuggestedFacet> facets, SuggestedMetric metric,
                                    List<SuggestedPrinciple> principles, int skipped) {
    }

    /**
     * FACET_DRAFT (ADR-093): the facets as {@link #readFacets} reads them; the metric only when asked, with a name and
     * a unit, its direction one ISC knows (else HIGHER_IS_BETTER is not assumed: the metric is skipped); the
     * principles only among the codes offered, each once. Anything else is skipped and counted.
     */
    public static FacetDraftReading readFacetDraft(String text, java.util.Collection<String> asked, boolean metricAsked,
                                                   java.util.Collection<String> principlesOffered, ObjectMapper json) {
        var root = firstObject(text, json);
        if (root == null) {
            return new FacetDraftReading(false, List.of(), null, List.of(), 0);
        }
        var facets = readFacets(text, asked, json);
        var skipped = facets.skipped();
        SuggestedMetric metric = null;
        var m = root.path("metric");
        if (m.isObject()) {
            var name = string(m.path("name"), STATEMENT_CHARS);
            var unit = string(m.path("unit"), 64);
            var direction = string(m.path("direction"), 32);
            direction = direction == null ? null : direction.strip().toUpperCase(java.util.Locale.ROOT);
            if (!metricAsked || name == null || unit == null
                    || !("HIGHER_IS_BETTER".equals(direction) || "LOWER_IS_BETTER".equals(direction))) {
                skipped++;
            } else {
                var target = m.path("target");
                metric = new SuggestedMetric(name, string(m.path("description"), TEXT_CHARS), unit, direction,
                        target != null && target.isNumber() ? target.asDouble() : null, seenIn(m.path("seenIn")));
            }
        }
        var principles = new ArrayList<SuggestedPrinciple>();
        var taken = new LinkedHashSet<String>();
        for (var item : elements(root.path("principles"))) {
            var code = string(item.path("code"), 64);
            if (code == null || !principlesOffered.contains(code) || !taken.add(code)) {
                skipped++;
                continue;
            }
            principles.add(new SuggestedPrinciple(code, string(item.path("why"), STATEMENT_CHARS)));
        }
        return new FacetDraftReading(true, facets.facets(), metric, List.copyOf(principles), skipped);
    }

    /**
     * A draft of a person's rough idea. The two outcomes are required, and the
     * intent too unless the person gave one ({@code intentGiven}); what is
     * missing is named rather than invented. The challenges are pains, in the
     * language asked for.
     */
    public static Draft readDraft(String text, String language, boolean intentGiven, ObjectMapper json) {
        var root = firstObject(text, json);
        if (root == null) {
            return new Draft(false, null, null, null, null, List.of(), List.of(), List.of(), List.of(), 0);
        }
        var node = root.path("experience").isObject() ? root.path("experience") : root;
        var intent = string(node.path("intent"), TEXT_CHARS);
        var human = string(node.path("desiredHumanOutcome"), TEXT_CHARS);
        var business = string(node.path("desiredBusinessOutcome"), TEXT_CHARS);
        var trigger = string(node.path("trigger"), TEXT_CHARS);
        var missing = new ArrayList<String>();
        if (intent == null && !intentGiven) {
            missing.add("intent");
        }
        if (human == null) {
            missing.add("desiredHumanOutcome");
        }
        if (business == null) {
            missing.add("desiredBusinessOutcome");
        }
        var skipped = 0;
        var preconditions = new ArrayList<String>();
        for (var item : elements(node.path("preconditions"))) {
            var words = string(item, STATEMENT_CHARS);
            if (words == null || preconditions.size() >= PRECONDITIONS) {
                skipped++;
            } else if (!preconditions.contains(words)) {
                preconditions.add(words);
            }
        }
        var places = seenIn(node.path("seenIn"));
        var challenges = new ArrayList<SuggestedPain>();
        var seen = new LinkedHashSet<String>();
        for (var item : elements(node.path("challenges"))) {
            var statement = string(item.isObject() ? item.path("statement") : item, STATEMENT_CHARS);
            if (statement == null) {
                skipped++;
            } else {
                var own = item.isObject() ? seenIn(item.path("seenIn")) : List.<SeenIn>of();
                skipped += keep(challenges, seen, new SuggestedPain(statement, language, own.isEmpty() ? places : own,
                        Grounds.read(item, own)));
            }
        }
        return new Draft(true, intent, human, business, trigger, List.copyOf(preconditions),
                List.copyOf(challenges), places, List.copyOf(missing), skipped);
    }

    // ---- transaction patterns (ADR-053 amendment 2) ----------------------------

    /**
     * A transaction pattern as the advisor described it: the parts a
     * {@code TransactionPattern} is made of, each already well-formed.
     */
    public record SuggestedTransactionPattern(String name, String summary, List<TransactionShape.Party> parties,
                                              List<TransactionShape.Exchange> exchanges,
                                              List<TransactionShape.Step> steps, String moneyFlow, String settlement,
                                              List<String> trustRules, List<String> disputeRules,
                                              List<TransactionShape.RiskCarrier> riskCarriers, List<SeenIn> seenIn,
                                              Grounds grounds) {

        public SuggestedTransactionPattern(String name, String summary, List<TransactionShape.Party> parties,
                                           List<TransactionShape.Exchange> exchanges,
                                           List<TransactionShape.Step> steps, String moneyFlow, String settlement,
                                           List<String> trustRules, List<String> disputeRules,
                                           List<TransactionShape.RiskCarrier> riskCarriers, List<SeenIn> seenIn) {
            this(name, summary, parties, exchanges, steps, moneyFlow, settlement, trustRules, disputeRules,
                    riskCarriers, seenIn, Grounds.UNSAID);
        }
    }

    public record TransactionReading(boolean readable, List<SuggestedTransactionPattern> patterns, int skipped) {
    }

    /**
     * Transaction patterns: each needs a non-blank name and summary; a part
     * (party, exchange, step, risk) lacking a required word is left out and
     * counted, never completed; a step's unknown kind is OTHER. At most
     * {@link #MAX_TRANSACTION_PATTERNS} patterns, {@link #MAX_PARTS} of each
     * part; the same name twice is kept once.
     */
    public static TransactionReading readTransactionPatterns(String text, ObjectMapper json) {
        var root = firstObject(text, json);
        if (root == null) {
            return new TransactionReading(false, List.of(), 0);
        }
        var out = new ArrayList<SuggestedTransactionPattern>();
        var names = new LinkedHashSet<String>();
        var skipped = 0;
        for (var item : elements(root.path("transactionPatterns"))) {
            var name = string(item.path("name"), NAME_CHARS);
            var summary = string(item.path("summary"), TEXT_CHARS);
            if (name == null || summary == null) {
                skipped++;
                continue;
            }
            if (!names.add(name)) {
                continue;
            }
            if (out.size() >= MAX_TRANSACTION_PATTERNS) {
                skipped++;
                continue;
            }
            var dropped = 0;
            var parties = new ArrayList<TransactionShape.Party>();
            for (var p : elements(item.path("parties"))) {
                var role = string(p.path("role"), NAME_CHARS);
                if (role == null || parties.size() >= MAX_PARTS) {
                    dropped++;
                } else {
                    parties.add(new TransactionShape.Party(role, string(p.path("description"), STATEMENT_CHARS)));
                }
            }
            var exchanges = new ArrayList<TransactionShape.Exchange>();
            for (var e : elements(item.path("exchanges"))) {
                var from = string(e.path("from"), NAME_CHARS);
                var to = string(e.path("to"), NAME_CHARS);
                var what = string(e.path("what"), STATEMENT_CHARS);
                if (from == null || to == null || what == null || exchanges.size() >= MAX_PARTS) {
                    dropped++;
                } else {
                    exchanges.add(new TransactionShape.Exchange(from, to, what, string(e.path("when"), STATEMENT_CHARS)));
                }
            }
            var steps = new ArrayList<TransactionShape.Step>();
            for (var s : elements(item.path("steps"))) {
                var actor = string(s.path("actor"), NAME_CHARS);
                var action = string(s.path("action"), STATEMENT_CHARS);
                if (actor == null || action == null || steps.size() >= MAX_PARTS) {
                    dropped++;
                } else {
                    steps.add(new TransactionShape.Step(steps.size() + 1, actor, action,
                            stepKind(string(s.path("kind"), 16))));
                }
            }
            var risks = new ArrayList<TransactionShape.RiskCarrier>();
            for (var r : elements(item.path("riskCarriers"))) {
                var risk = string(r.path("risk"), STATEMENT_CHARS);
                var carriedBy = string(r.path("carriedBy"), NAME_CHARS);
                if (risk == null || carriedBy == null || risks.size() >= MAX_PARTS) {
                    dropped++;
                } else {
                    risks.add(new TransactionShape.RiskCarrier(risk, carriedBy));
                }
            }
            skipped += dropped;
            out.add(new SuggestedTransactionPattern(name, summary, List.copyOf(parties), List.copyOf(exchanges),
                    List.copyOf(steps), string(item.path("moneyFlow"), TEXT_CHARS),
                    string(item.path("settlement"), TEXT_CHARS), strings(item.path("trustRules")),
                    strings(item.path("disputeRules")), List.copyOf(risks), seenIn(item.path("seenIn")),
                    Grounds.read(item, seenIn(item.path("seenIn")))));
        }
        return new TransactionReading(true, List.copyOf(out), skipped);
    }

    private static TransactionShape.StepKind stepKind(String words) {
        if (words == null) {
            return TransactionShape.StepKind.OTHER;
        }
        try {
            return TransactionShape.StepKind.valueOf(words.toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            return TransactionShape.StepKind.OTHER;
        }
    }

    /** Non-blank strings, each cut at {@link #STATEMENT_CHARS}, at most {@link #MAX_PARTS}, repeats kept once. */
    private static List<String> strings(JsonNode node) {
        var out = new LinkedHashSet<String>();
        for (var item : elements(node)) {
            var words = string(item, STATEMENT_CHARS);
            if (words != null && out.size() < MAX_PARTS) {
                out.add(words);
            }
        }
        return List.copyOf(out);
    }

    // ---- a pain's weight (ADR-053 amendment 2) ---------------------------------

    /**
     * What the advisor said of a pain not on the list. Each judgement is null
     * when it did not make one — never filled in. A suggestion on the pain,
     * held PROPOSED at 0.5; never its confirmation.
     *
     * @param importance HIGH, MEDIUM or LOW
     */
    public record PainWeight(Boolean reportedWorldwide, String importance, Boolean real, Boolean core,
                             List<String> similarPains, List<SeenIn> seenIn, String reasoning, String severity,
                             String frequency, World world, List<Built> builtExperiences,
                             List<Alternative> alternatives, List<Challenge> challenges,
                             List<Experiment> experiments, Grounds whyReal, Grounds whyCore) {

        public PainWeight {
            whyReal = whyReal == null ? Grounds.UNSAID : whyReal;
            whyCore = whyCore == null ? Grounds.UNSAID : whyCore;
            builtExperiences = builtExperiences == null ? List.of() : List.copyOf(builtExperiences);
            alternatives = alternatives == null ? List.of() : List.copyOf(alternatives);
            challenges = challenges == null ? List.of() : List.copyOf(challenges);
            experiments = experiments == null ? List.of() : List.copyOf(experiments);
        }

        public PainWeight(Boolean reportedWorldwide, String importance, Boolean real, Boolean core,
                          List<String> similarPains, List<SeenIn> seenIn, String reasoning, String severity,
                          String frequency, World world, List<Built> builtExperiences,
                          List<Alternative> alternatives, List<Challenge> challenges, List<Experiment> experiments) {
            this(reportedWorldwide, importance, real, core, similarPains, seenIn, reasoning, severity, frequency, world,
                    builtExperiences, alternatives, challenges, experiments, Grounds.UNSAID, Grounds.UNSAID);
        }

        public PainWeight(Boolean reportedWorldwide, String importance, Boolean real, Boolean core,
                          List<String> similarPains, List<SeenIn> seenIn, String reasoning, String severity,
                          String frequency, World world, List<Built> builtExperiences) {
            this(reportedWorldwide, importance, real, core, similarPains, seenIn, reasoning, severity, frequency, world,
                    builtExperiences, List.of(), List.of(), List.of());
        }

        public PainWeight(Boolean reportedWorldwide, String importance, Boolean real, Boolean core,
                          List<String> similarPains, List<SeenIn> seenIn, String reasoning) {
            this(reportedWorldwide, importance, real, core, similarPains, seenIn, reasoning, null, null, null,
                    List.of());
        }

        /**
         * As the suggestion row keeps it (V091, V133): the judgements, what the world says of the pain, and that it is
         * a proposal at 0.5. The experiences built to solve it are added by the worker, with the SUG- each was filed
         * as.
         */
        public java.util.Map<String, Object> asMap() {
            var out = new java.util.LinkedHashMap<String, Object>();
            out.put("reportedWorldwide", reportedWorldwide);
            out.put("importance", importance);
            out.put("severity", severity);
            out.put("frequency", frequency);
            out.put("real", real);
            out.put("core", core);
            out.put("similarPains", similarPains);
            out.put("reasoning", reasoning);
            // P3 (H2): why it is real and why it is core, each on its own grounds, when the answer said.
            if (whyReal.said()) {
                out.put("whyReal", whyReal.asMap());
            }
            if (whyCore.said()) {
                out.put("whyCore", whyCore.asMap());
            }
            if (world != null) {
                out.put("world", world.asMap());
            }
            out.put("state", "PROPOSED");
            out.put("confidence", com.isc.edrak.common.ExternalSuggestion.CONFIDENCE);
            return out;
        }
    }

    /**
     * What the world says of a pain (ADR-090): how widely it is met, where, and the evidence with its sources. The
     * advisor's words, kept as data.
     */
    public record World(String prevalence, String where, List<Evidence> evidence) {

        public World {
            evidence = evidence == null ? List.of() : List.copyOf(evidence);
        }

        public java.util.Map<String, Object> asMap() {
            var out = new java.util.LinkedHashMap<String, Object>();
            out.put("prevalence", prevalence);
            out.put("where", where);
            out.put("evidence", evidence.stream().map(Evidence::asMap).toList());
            return out;
        }
    }

    /** One piece of evidence and where it is from (a report, an organisation, a URL), as the advisor gave it. */
    public record Evidence(String text, String source) {

        public java.util.Map<String, Object> asMap() {
            var out = new java.util.LinkedHashMap<String, Object>();
            out.put("text", text);
            out.put("source", source);
            return out;
        }
    }

    /**
     * An experience built somewhere to solve the pain (ADR-090): its name, who runs it and where, how it works, and
     * how value changes hands in it when the advisor said.
     */
    public record Built(String name, String who, String where, String how, String transactionPattern,
                        Grounds grounds) {

        public Built(String name, String who, String where, String how, String transactionPattern) {
            this(name, who, where, how, transactionPattern, Grounds.UNSAID);
        }
    }

    /** Evidence items, and experiences built to solve a pain, kept from one weighing. */
    public static final int MAX_EVIDENCE = 5;
    public static final int MAX_BUILT = 5;
    /** Alternatives, challenges and experiments kept from one weighing, each (ADR-053 amendment 7). */
    public static final int MAX_ALTERNATIVES = 3;
    public static final int MAX_CHALLENGES = 3;
    public static final int MAX_EXPERIMENTS = 3;
    /** Sources kept with one alternative, challenge or experiment. */
    public static final int MAX_SOURCES = 3;
    /** A source's address, at most this long. */
    static final int URL_CHARS = 500;

    /**
     * Where something Helix said comes from, as it gave it: a title (a report, a publication, an organisation) and its
     * address when it knew one. At least one of the two. Kept as data, shown as text, never fetched.
     */
    public record Source(String title, String url) {

        public java.util.Map<String, Object> asMap() {
            var out = new java.util.LinkedHashMap<String, Object>();
            if (title != null) {
                out.put("title", title);
            }
            if (url != null) {
                out.put("url", url);
            }
            return out;
        }
    }

    /**
     * Another explanation of the pain (ADR-053 amendment 7): another core pain it may be a symptom of, why Helix
     * thinks so, and on what.
     */
    public record Alternative(String hypothesis, String why, List<Source> sources) {

        public Alternative {
            sources = sources == null ? List.of() : List.copyOf(sources);
        }
    }

    /** A challenge to the pain as it is stated, the evidence for it, and its sources (ADR-053 amendment 7). */
    public record Challenge(String challenge, String evidence, List<Source> sources) {

        public Challenge {
            sources = sources == null ? List.of() : List.copyOf(sources);
        }
    }

    /** A way to test which explanation holds, and what it would show (ADR-053 amendment 7). */
    public record Experiment(String experiment, String whatItWouldShow, List<Source> sources) {

        public Experiment {
            sources = sources == null ? List.of() : List.copyOf(sources);
        }
    }

    /**
     * @param weight  null when the answer weighed nothing: none of the judgements was made
     * @param offeredSkipped of {@code skipped}, the alternatives, challenges and experiments left out: malformed, or
     *                       past their limit (ADR-053 amendment 7)
     */
    public record PainWeightReading(boolean readable, PainWeight weight, int skipped, int offeredSkipped) {

        public PainWeightReading(boolean readable, PainWeight weight, int skipped) {
            this(readable, weight, skipped, 0);
        }
    }

    public static PainWeightReading readPainWeight(String text, ObjectMapper json) {
        var root = firstObject(text, json);
        if (root == null) {
            return new PainWeightReading(false, null, 0);
        }
        var node = root.path("weight").isObject() ? root.path("weight") : root;
        var reported = bool(node.path("reportedWorldwide"));
        var real = bool(node.path("real"));
        var core = bool(node.path("core"));
        var importance = level(node.path("importance"));
        var severity = level(node.path("severity"));
        var frequency = level(node.path("frequency"));
        if (reported == null && real == null && core == null && importance == null && severity == null
                && frequency == null) {
            return new PainWeightReading(true, null, 0);
        }
        var skipped = 0;
        var similar = new LinkedHashSet<String>();
        for (var item : elements(node.path("similarPains"))) {
            var words = string(item.isObject() ? item.path("statement") : item, STATEMENT_CHARS);
            if (words == null) {
                skipped++;
            } else if (similar.size() >= MAX_SIMILAR_PAINS) {
                if (!similar.contains(words)) {
                    skipped++;
                }
            } else {
                similar.add(words);
            }
        }
        World world = null;
        var w = node.path("world");
        if (w.isObject()) {
            var evidence = new ArrayList<Evidence>();
            for (var item : elements(w.path("evidence"))) {
                var words = string(item.isObject() ? item.path("text") : item, STATEMENT_CHARS);
                if (words == null) {
                    skipped++;
                } else if (evidence.size() >= MAX_EVIDENCE) {
                    skipped++;
                } else {
                    evidence.add(new Evidence(words,
                            item.isObject() ? string(item.path("source"), PLACE_CHARS * 4) : null));
                }
            }
            var prevalence = string(w.path("prevalence"), TEXT_CHARS);
            var where = string(w.path("where"), TEXT_CHARS);
            if (prevalence != null || where != null || !evidence.isEmpty()) {
                world = new World(prevalence, where, evidence);
            }
        }
        var built = new ArrayList<Built>();
        var names = new LinkedHashSet<String>();
        for (var item : elements(node.path("builtExperiences"))) {
            var name = item.isObject() ? string(item.path("name"), NAME_CHARS) : null;
            if (name == null || names.contains(name)) {
                skipped += name == null ? 1 : 0;
                continue;
            }
            if (built.size() >= MAX_BUILT) {
                skipped++;
                continue;
            }
            names.add(name);
            var who = string(item.path("who"), PLACE_CHARS);
            var where = string(item.path("where"), PLACE_CHARS);
            built.add(new Built(name, who, where, string(item.path("how"), TEXT_CHARS),
                    string(item.path("transactionPattern"), TEXT_CHARS),
                    Grounds.read(item, who == null ? List.of() : List.of(new SeenIn(who, where)))));
        }
        // ADR-053 amendment 7: each its own field, each item its own suggestion. Absent is none; an item without its
        // words is skipped and counted, and never fails the weighing.
        var offeredSkipped = new int[1];
        var alternatives = offered(node.path("alternatives"), "hypothesis", "why", MAX_ALTERNATIVES, offeredSkipped,
                (said, why, sources) -> new Alternative(said, why, sources));
        var challenges = offered(node.path("challenges"), "challenge", "evidence", MAX_CHALLENGES, offeredSkipped,
                (said, evidence, sources) -> new Challenge(said, evidence, sources));
        var experiments = offered(node.path("experiments"), "experiment", "whatItWouldShow", MAX_EXPERIMENTS,
                offeredSkipped, (said, shows, sources) -> new Experiment(said, shows, sources));
        return new PainWeightReading(true, new PainWeight(reported, importance, real, core, List.copyOf(similar),
                seenIn(node.path("seenIn")), string(node.path("reasoning"), TEXT_CHARS), severity, frequency, world,
                built, alternatives, challenges, experiments, because(node.path("whyReal")),
                because(node.path("whyCore"))), skipped + offeredSkipped[0], offeredSkipped[0]);
    }

    /**
     * Why a weighing judged as it did, one judgement at a time (P3, H2): {@code {"text", "basis", "sources"}} — or
     * plain words, which stand on nothing said.
     */
    static Grounds because(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return Grounds.UNSAID;
        }
        if (!node.isObject()) {
            var words = string(node, TEXT_CHARS);
            return words == null ? Grounds.UNSAID : Grounds.of(null, words, List.of(), List.of());
        }
        var words = string(node.path("text"), TEXT_CHARS);
        if (words == null) {
            words = string(node.path("why"), TEXT_CHARS);
        }
        return Grounds.of(string(node.path("basis"), 16), words, sources(node.path("sources")), List.of());
    }

    private interface Offered<T> {
        T of(String said, String because, List<Source> sources);
    }

    /**
     * The items of one of a weighing's offered fields: each an object whose {@code said} is its words (required) and
     * {@code because} its reason, evidence or what it would show (optional), with {@code sources}; repeats kept once,
     * at most {@code max}. What is left out is added to {@code skipped[0]}.
     */
    private static <T> List<T> offered(JsonNode node, String said, String because, int max, int[] skipped,
                                       Offered<T> make) {
        if (node != null && !node.isMissingNode() && !node.isNull() && !node.isArray()) {
            skipped[0]++;
            return List.of();
        }
        var out = new ArrayList<T>();
        var seen = new LinkedHashSet<String>();
        for (var item : elements(node)) {
            var words = item.isObject() ? string(item.path(said), STATEMENT_CHARS) : null;
            if (words == null || out.size() >= max) {
                skipped[0]++;
                continue;
            }
            if (!seen.add(words)) {
                continue;
            }
            out.add(make.of(words, string(item.path(because), TEXT_CHARS), sources(item.path("sources"))));
        }
        return List.copyOf(out);
    }

    /**
     * {@code [{"title": "...", "url": "..."}]}, or plain strings — a string that reads as an address is its url, any
     * other its title. At most {@link #MAX_SOURCES}; one with neither is left out.
     */
    static List<Source> sources(JsonNode node) {
        var out = new ArrayList<Source>();
        for (var item : elements(node)) {
            if (out.size() >= MAX_SOURCES) {
                break;
            }
            String title;
            String url;
            if (item.isObject()) {
                title = string(item.path("title"), PLACE_CHARS * 2);
                if (title == null) {
                    title = string(item.path("name"), PLACE_CHARS * 2);
                }
                url = address(string(item.path("url"), URL_CHARS));
            } else {
                var words = string(item, URL_CHARS);
                url = address(words);
                title = url == null ? string(item, PLACE_CHARS * 2) : null;
            }
            if (title != null || url != null) {
                out.add(new Source(title, url));
            }
        }
        return List.copyOf(out);
    }

    /** An http(s) address with no space in it; anything else is not one. Never fetched. */
    private static String address(String words) {
        if (words == null) {
            return null;
        }
        var lower = words.toLowerCase(java.util.Locale.ROOT);
        return (lower.startsWith("https://") || lower.startsWith("http://")) && !words.contains(" ")
                && !words.endsWith(CUT) ? words : null;
    }

    /** HIGH, MEDIUM or LOW, any case; anything else is no judgement. */
    private static String level(JsonNode node) {
        var level = string(node, 16);
        if (level == null) {
            return null;
        }
        level = level.toUpperCase(java.util.Locale.ROOT);
        return List.of("HIGH", "MEDIUM", "LOW").contains(level) ? level : null;
    }

    // ---- a ranking of competing pains (ADR-090) ---------------------------------

    /** One pain's place: the index it was sent under (0-based), its tier (A, B or C) and why, in the advisor's words. */
    public record Ranked(int index, String tier, String why) {
    }

    /** @param ranked the pains in the advisor's order, most pressing first; each sent pain at most once */
    public record RankReading(boolean readable, List<Ranked> ranked, int skipped) {
    }

    /**
     * {@code {"ranking":[{"id":"P2","tier":"A","why":"..."}, ...]}}: the ids sent ({@code P1}…{@code Pn}), in order.
     * An id not sent, or sent twice, is skipped; a tier other than A, B or C is none.
     */
    public static RankReading readPainRank(String text, int sent, ObjectMapper json) {
        var root = firstObject(text, json);
        if (root == null) {
            return new RankReading(false, List.of(), 0);
        }
        var out = new ArrayList<Ranked>();
        var seen = new java.util.HashSet<Integer>();
        var skipped = 0;
        for (var item : elements(root.path("ranking"))) {
            var id = item.isObject() ? string(item.path("id"), 16) : string(item, 16);
            var index = -1;
            if (id != null && id.toUpperCase(java.util.Locale.ROOT).matches("^P[0-9]{1,2}$")) {
                index = Integer.parseInt(id.substring(1)) - 1;
            }
            if (index < 0 || index >= sent || !seen.add(index)) {
                skipped++;
                continue;
            }
            var tier = item.isObject() ? string(item.path("tier"), 4) : null;
            tier = tier == null ? null : tier.toUpperCase(java.util.Locale.ROOT);
            if (tier != null && !List.of("A", "B", "C").contains(tier)) {
                tier = null;
            }
            out.add(new Ranked(index, tier, item.isObject() ? string(item.path("why"), STATEMENT_CHARS) : null));
        }
        return new RankReading(true, List.copyOf(out), skipped);
    }

    /** A JSON boolean, or the strings true/false; anything else (null, "unsure") is no judgement. */
    private static Boolean bool(JsonNode node) {
        if (node == null) {
            return null;
        }
        if (node.isBoolean()) {
            return node.asBoolean();
        }
        if (node.isString()) {
            var w = node.asString().strip().toLowerCase(java.util.Locale.ROOT);
            return w.equals("true") ? Boolean.TRUE : w.equals("false") ? Boolean.FALSE : null;
        }
        return null;
    }

    /**
     * {@code [{"organisation": "...", "country": "..."}]}: at most
     * {@link #MAX_SEEN_IN} places, each with at least one of the two (a
     * {@code region} stands for the country), every word cut at
     * {@link #PLACE_CHARS}. Anything else in it is not read.
     */
    static List<SeenIn> seenIn(JsonNode node) {
        var out = new ArrayList<SeenIn>();
        for (var item : elements(node)) {
            if (out.size() >= MAX_SEEN_IN) {
                break;
            }
            if (!item.isObject()) {
                continue;
            }
            var organisation = string(item.path("organisation"), PLACE_CHARS);
            if (organisation == null) {
                organisation = string(item.path("organization"), PLACE_CHARS);
            }
            var country = string(item.path("country"), PLACE_CHARS);
            if (country == null) {
                country = string(item.path("region"), PLACE_CHARS);
            }
            if (organisation != null || country != null) {
                var place = new SeenIn(organisation, country);
                if (!out.contains(place)) {
                    out.add(place);
                }
            }
        }
        return List.copyOf(out);
    }

    /** Adds the pain unless it is a repeat (not counted) or over the cap (counted): returns what to count. */
    private static int keep(List<SuggestedPain> pains, java.util.Set<String> seen, SuggestedPain pain) {
        if (!seen.add(pain.statement())) {
            return 0;
        }
        if (pains.size() >= MAX_PAINS) {
            return 1;
        }
        pains.add(pain);
        return 0;
    }

    private static List<JsonNode> elements(JsonNode node) {
        if (node == null || !node.isArray()) {
            return List.of();
        }
        var out = new ArrayList<JsonNode>();
        node.forEach(out::add);
        return out;
    }

    /** A non-blank string, stripped and cut at {@code max} code points; anything else is absent. */
    static String string(JsonNode node, int max) {
        if (node == null || !node.isString()) {
            return null;
        }
        var words = node.asString().strip();
        if (words.isEmpty()) {
            return null;
        }
        if (words.codePointCount(0, words.length()) <= max) {
            return words;
        }
        return words.substring(0, words.offsetByCodePoints(0, max)).strip() + CUT;
    }

    /**
     * The first balanced {@code {…}} in the text that parses as a JSON object.
     * Braces inside JSON strings are skipped, so a statement holding one does
     * not end the object early.
     */
    static JsonNode firstObject(String text, ObjectMapper json) {
        if (text == null || text.isBlank()) {
            return null;
        }
        var from = 0;
        for (var attempt = 0; attempt < ATTEMPTS; attempt++) {
            var start = text.indexOf('{', from);
            if (start < 0) {
                return null;
            }
            var end = balancedEnd(text, start);
            if (end > start) {
                try {
                    var node = json.readTree(text.substring(start, end + 1));
                    if (node != null && node.isObject()) {
                        return node;
                    }
                } catch (RuntimeException notJson) {
                    // Try the next opening brace.
                }
            }
            from = start + 1;
        }
        return null;
    }

    private static int balancedEnd(String text, int start) {
        var depth = 0;
        var inString = false;
        for (var i = start; i < text.length(); i++) {
            var c = text.charAt(i);
            if (inString) {
                if (c == '\\') {
                    i++;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    // ---- repaired experiences and adaptation (ADR-103 amendment 2, P3, H5) ----------------------------------

    /** Repaired cases kept of one REPAIRED_EXPERIENCES answer. */
    public static final int MAX_REPAIRS = 5;
    /** Items kept of each list of one ADAPTATION answer. */
    public static final int MAX_ADAPTATION_ITEMS = 6;

    /**
     * One experience elsewhere that failed its people as the pain says, and how it was repaired or replaced.
     *
     * @param repairKind REPAIRED or REPLACED; null when not said
     * @param removed    FULLY, PARTLY or NOT; null when not said
     */
    public record Repair(String name, String broken, String brokenFor, String repair, String repairKind,
                         String pattern, String removed, String outcome, List<SeenIn> seenIn, Grounds grounds,
                         String mechanism, String context) {

        /** A case said before revision 4: no mechanism, no context. */
        public Repair(String name, String broken, String brokenFor, String repair, String repairKind, String pattern,
                      String removed, String outcome, List<SeenIn> seenIn, Grounds grounds) {
            this(name, broken, brokenFor, repair, repairKind, pattern, removed, outcome, seenIn, grounds, null, null);
        }

        /** The suggestion's words: what was done, else the name. */
        public String text() {
            return repair != null ? repair : name;
        }
    }

    public record RepairsReading(boolean readable, List<Repair> repairs, int skipped) {
    }

    /**
     * What the advisor said of experiences repaired elsewhere. A case needs a name and what was done (or what was
     * broken); the rest is kept as given, never filled in. {@code repairs} may sit at the top or be the answer itself.
     */
    public static RepairsReading readRepairs(String text, ObjectMapper json) {
        var root = firstObject(text, json);
        if (root == null) {
            return new RepairsReading(false, List.of(), 0);
        }
        return repairs(root.path("repairs"));
    }

    private static RepairsReading repairs(JsonNode node) {
        var out = new ArrayList<Repair>();
        var skipped = 0;
        for (var item : elements(node)) {
            var name = string(item.path("name"), NAME_CHARS);
            var repair = string(item.path("repair"), TEXT_CHARS);
            var broken = string(item.path("broken"), TEXT_CHARS);
            if (!item.isObject() || name == null || (repair == null && broken == null) || out.size() >= MAX_REPAIRS) {
                skipped++;
                continue;
            }
            var seenIn = seenIn(item.path("seenIn"));
            out.add(new Repair(name, broken, string(item.path("brokenFor"), TEXT_CHARS), repair,
                    oneOf(string(item.path("repairKind"), 16), "REPAIRED", "REPLACED"),
                    string(item.path("pattern"), TEXT_CHARS),
                    oneOf(string(item.path("removed"), 16), "FULLY", "PARTLY", "NOT"),
                    string(item.path("outcome"), TEXT_CHARS), seenIn, Grounds.read(item, seenIn),
                    string(item.path("mechanism"), TEXT_CHARS), string(item.path("context"), TEXT_CHARS)));
        }
        return new RepairsReading(true, List.copyOf(out), skipped);
    }

    /** One change a case needs here, and the local fact that forces it. */
    public record AdaptationChange(String change, String because, Grounds grounds) {

        Map<String, Object> asMap() {
            var out = new LinkedHashMap<String, Object>();
            out.put("change", change);
            if (because != null) {
                out.put("because", because);
            }
            out.putAll(grounds.asMap());
            return out;
        }
    }

    /**
     * How a case would have to change to work here.
     *
     * @param fit WELL, PARTLY or POORLY; null when not said
     */
    public record Adaptation(List<String> keeps, List<AdaptationChange> changes, List<String> preconditions,
                             List<String> risks, String fit, String why, Boolean mechanismKept, String mechanismWhy) {

        /** An adaptation said before revision 4: whether the mechanism holds is not said. */
        public Adaptation(List<String> keeps, List<AdaptationChange> changes, List<String> preconditions,
                          List<String> risks, String fit, String why) {
            this(keeps, changes, preconditions, risks, fit, why, null, null);
        }

        /** The suggestion's words: why it fits as it does, else the first change. */
        public String text() {
            return why != null ? why : changes.isEmpty() ? null : changes.getFirst().change();
        }
    }

    /** @param adaptation null when the answer said nothing usable */
    public record AdaptationReading(boolean readable, Adaptation adaptation, int skipped) {
    }

    /** What the advisor said of adapting a case here: under {@code adaptation} or at the top. */
    public static AdaptationReading readAdaptation(String text, ObjectMapper json) {
        var root = firstObject(text, json);
        if (root == null) {
            return new AdaptationReading(false, null, 0);
        }
        var node = root.path("adaptation").isObject() ? root.path("adaptation") : root;
        var skipped = new int[1];
        var changes = new ArrayList<AdaptationChange>();
        for (var item : elements(node.path("changes"))) {
            var change = string(item.isObject() ? item.path("change") : item, STATEMENT_CHARS);
            if (change == null || changes.size() >= MAX_ADAPTATION_ITEMS) {
                skipped[0]++;
                continue;
            }
            changes.add(new AdaptationChange(change, item.isObject() ? string(item.path("because"), TEXT_CHARS) : null,
                    item.isObject() ? Grounds.read(item, List.of()) : Grounds.UNSAID));
        }
        var adaptation = new Adaptation(items(node.path("keeps"), MAX_ADAPTATION_ITEMS, skipped), changes,
                items(node.path("preconditions"), MAX_ADAPTATION_ITEMS, skipped),
                items(node.path("risks"), MAX_ADAPTATION_ITEMS, skipped),
                oneOf(string(node.path("fit"), 16), "WELL", "PARTLY", "POORLY"), string(node.path("why"), TEXT_CHARS),
                mechanismKept(node.path("mechanism")), string(node.path("mechanism").path("why"), TEXT_CHARS));
        // An adaptation says what carries over, what changes, what must hold or what may go wrong. A fragment with
        // none of these (a broken answer whose only parseable object was one change's grounds, ENR-00002619 on
        // 11 November 2026) is not an adaptation, whatever "why" it carries: the ask fails and is retried.
        var said = !adaptation.keeps().isEmpty() || !adaptation.changes().isEmpty()
                || !adaptation.preconditions().isEmpty() || !adaptation.risks().isEmpty();
        return new AdaptationReading(true, said && adaptation.text() != null ? adaptation : null, skipped[0]);
    }

    /** Whether the adaptation keeps the mechanism that removed the pain: {@code mechanism.kept}, else not said. */
    private static Boolean mechanismKept(JsonNode mechanism) {
        var kept = mechanism.path("kept");
        if (kept.isBoolean()) {
            return kept.asBoolean();
        }
        var said = kept.isString() ? kept.asString().strip().toLowerCase(java.util.Locale.ROOT) : "";
        return said.equals("true") || said.equals("yes") ? Boolean.TRUE
                : said.equals("false") || said.equals("no") ? Boolean.FALSE : null;
    }

    /** {@code words} as one of {@code allowed}, in any case; null for anything else. */
    private static String oneOf(String words, String... allowed) {
        if (words == null) {
            return null;
        }
        var w = words.strip().toUpperCase(java.util.Locale.ROOT);
        for (var a : allowed) {
            if (a.equals(w)) {
                return a;
            }
        }
        return null;
    }

    // ---- a pain link judged (PAIN_LINK, owner 3 December 2026) -----

    /** Helix's judgement of a pain link: {@code felt} true only when it said so in so many words. */
    public record LinkVerdict(boolean felt, String reason) {
    }

    /** @param verdict null when the answer gave no verdict ({@code felt} missing or not a yes/no) */
    public record LinkReading(boolean readable, LinkVerdict verdict) {
    }

    /** What the advisor judged of a pain link. The verdict may sit at the top or under {@code link}/{@code verdict}. */
    public static LinkReading readPainLink(String text, ObjectMapper json) {
        var root = firstObject(text, json);
        if (root == null) {
            return new LinkReading(false, null);
        }
        var node = root.has("felt") ? root : root.path("link").isObject() ? root.path("link")
                : root.path("verdict").isObject() ? root.path("verdict") : root;
        var felt = bool(node.path("felt"));
        if (felt == null) {
            return new LinkReading(true, null);
        }
        return new LinkReading(true, new LinkVerdict(felt, string(node.path("reason"), TEXT_CHARS)));
    }

    // ---- a proposed domain judged (DOMAIN_DEFINITION, owner 28 November 2026) -----

    /**
     * Helix's judgement of a proposed domain: {@code real} true only when it said so in so many words, and named at
     * least one place where the area is practised; a "real" with nowhere named is read as not judged real (the question
     * forbids it, and a domain is confirmed on this).
     */
    public record DomainVerdict(boolean real, String reason, String commonName, List<SeenIn> seenIn,
                                boolean saidReal) {
    }

    /** @param verdict null when the answer gave no verdict ({@code real} missing or not a yes/no) */
    public record DomainReading(boolean readable, DomainVerdict verdict) {
    }

    /** What the advisor judged of a proposed domain. The verdict may sit at the top or under {@code domain}/{@code verdict}. */
    public static DomainReading readDomainDefinition(String text, ObjectMapper json) {
        var root = firstObject(text, json);
        if (root == null) {
            return new DomainReading(false, null);
        }
        var node = root.has("real") ? root : root.path("domain").isObject() ? root.path("domain")
                : root.path("verdict").isObject() ? root.path("verdict") : root;
        var real = bool(node.path("real"));
        if (real == null) {
            return new DomainReading(true, null);
        }
        var seenIn = seenIn(node.path("seenIn").isArray() ? node.path("seenIn") : root.path("seenIn"));
        return new DomainReading(true, new DomainVerdict(real && !seenIn.isEmpty(),
                string(node.path("reason"), TEXT_CHARS), string(node.path("commonName"), NAME_CHARS), seenIn, real));
    }

    // ---- a persona's definition (PERSONA_DEFINITION, owner 9 November 2026) -----

    /** Goals, constraints or disagreements kept of one persona definition, each. */
    public static final int MAX_PERSONA_ITEMS = 8;
    /** Language tags kept of one persona definition. */
    static final int MAX_LANGUAGES = 5;

    /**
     * One definition of an audience as the advisor gave it: name, actor type (HUMAN, ORGANIZATION or AGENT) and
     * description required, the rest as given; never filled in.
     */
    public record PersonaDefinition(String name, String actorType, String description, List<String> goals,
                                    List<String> constraints, List<String> preferredLanguages,
                                    List<String> disagreements, List<SeenIn> seenIn,
                                    List<PersonaChanges.Correction> corrections,
                                    List<PersonaChanges.Added> additions) {

        public PersonaDefinition {
            corrections = corrections == null ? List.of() : List.copyOf(corrections);
            additions = additions == null ? List.of() : List.copyOf(additions);
        }

        /** An answer to an older question (revision 2 and before): no corrections or additions said apart. */
        public PersonaDefinition(String name, String actorType, String description, List<String> goals,
                                 List<String> constraints, List<String> preferredLanguages,
                                 List<String> disagreements, List<SeenIn> seenIn) {
            this(name, actorType, description, goals, constraints, preferredLanguages, disagreements, seenIn,
                    List.of(), List.of());
        }
    }

    /**
     * @param definition null when the answer gave no usable definition
     * @param missing    what a definition lacked of name, actorType and description
     */
    public record PersonaReading(boolean readable, PersonaDefinition definition, List<String> missing, int skipped) {
    }

    /**
     * What the advisor said a persona is. Tolerant as the other readings are: the definition may sit under
     * {@code persona}, {@code definition} or at the top; an actor type is read in any case, and "person" or
     * "individual" is HUMAN, "organisation", "company" or "business" ORGANIZATION; a language that is not a tag is
     * skipped and counted.
     */
    public static PersonaReading readPersonaDefinition(String text, ObjectMapper json) {
        var root = firstObject(text, json);
        if (root == null) {
            return new PersonaReading(false, null, List.of(), 0);
        }
        var node = root.path("persona").isObject() ? root.path("persona")
                : root.path("definition").isObject() ? root.path("definition") : root;
        var name = string(node.path("name"), NAME_CHARS);
        var actorType = actorType(string(node.path("actorType"), 32));
        var description = string(node.path("description"), TEXT_CHARS);
        var missing = new ArrayList<String>();
        if (name == null) {
            missing.add("name");
        }
        if (actorType == null) {
            missing.add("actorType");
        }
        if (description == null) {
            missing.add("description");
        }
        var skipped = new int[1];
        var goals = items(node.path("goals"), MAX_PERSONA_ITEMS, skipped);
        var constraints = items(node.path("constraints"), MAX_PERSONA_ITEMS, skipped);
        var languages = new LinkedHashSet<String>();
        for (var item : elements(node.path("preferredLanguages"))) {
            var tag = string(item, 16);
            if (tag == null || !LANGUAGE.matcher(tag).matches() || languages.size() >= MAX_LANGUAGES) {
                skipped[0]++;
            } else {
                languages.add(tag.toLowerCase(java.util.Locale.ROOT));
            }
        }
        var disagreements = items(root.path("disagreements").isArray() ? root.path("disagreements")
                : node.path("disagreements"), MAX_PERSONA_ITEMS, skipped);
        var seenIn = seenIn(root.path("seenIn").isArray() ? root.path("seenIn") : node.path("seenIn"));
        if (!missing.isEmpty()) {
            return new PersonaReading(true, null, List.copyOf(missing), skipped[0]);
        }
        // Revision 3 (ADR-103 amendment 2, P3): what Helix corrected, each with the item it replaced, and what it
        // added, each with on what it stands. Read at the top or inside the definition.
        var corrections = new ArrayList<PersonaChanges.Correction>();
        for (var item : elements(root.path("corrected").isArray() ? root.path("corrected") : node.path("corrected"))) {
            var was = string(item.path("was"), STATEMENT_CHARS);
            if (was == null || corrections.size() >= MAX_PERSONA_ITEMS * 2) {
                skipped[0]++;
                continue;
            }
            corrections.add(new PersonaChanges.Correction(was, string(item.path("now"), STATEMENT_CHARS),
                    string(item.path("why"), TEXT_CHARS)));
        }
        var additions = new ArrayList<PersonaChanges.Added>();
        for (var item : elements(root.path("added").isArray() ? root.path("added") : node.path("added"))) {
            var words = string(item.isObject() ? item.path("text") : item, STATEMENT_CHARS);
            if (words == null || additions.size() >= MAX_PERSONA_ITEMS * 2) {
                skipped[0]++;
                continue;
            }
            additions.add(new PersonaChanges.Added(words, item.isObject() ? Grounds.read(item, List.of())
                    : Grounds.UNSAID));
        }
        return new PersonaReading(true, new PersonaDefinition(name, actorType, description, goals, constraints,
                List.copyOf(languages), disagreements, seenIn, corrections, additions), List.of(), skipped[0]);
    }

    /** HUMAN, ORGANIZATION or AGENT from what the advisor wrote; null for anything else. */
    static String actorType(String words) {
        if (words == null) {
            return null;
        }
        return switch (words.strip().toUpperCase(java.util.Locale.ROOT)) {
            case "HUMAN", "PERSON", "INDIVIDUAL", "PEOPLE" -> "HUMAN";
            case "ORGANIZATION", "ORGANISATION", "COMPANY", "BUSINESS", "INSTITUTION" -> "ORGANIZATION";
            case "AGENT", "SOFTWARE AGENT", "SOFTWARE", "SYSTEM" -> "AGENT";
            default -> null;
        };
    }

    /** Non-blank strings (or an object's {@code text}), cut at {@link #STATEMENT_CHARS}, repeats once, at most {@code max}. */
    private static List<String> items(JsonNode node, int max, int[] skipped) {
        var out = new LinkedHashSet<String>();
        for (var item : elements(node)) {
            var words = string(item.isObject() ? item.path("text") : item, STATEMENT_CHARS);
            if (words == null || (out.size() >= max && !out.contains(words))) {
                skipped[0]++;
            } else {
                out.add(words);
            }
        }
        return List.copyOf(out);
    }
}
