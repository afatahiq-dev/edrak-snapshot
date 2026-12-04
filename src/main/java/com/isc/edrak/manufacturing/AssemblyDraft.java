package com.isc.edrak.manufacturing;

import com.isc.edrak.assembly.Journey;
import com.isc.edrak.assembly.PatternJourney;
import com.isc.edrak.transaction.TransactionShape;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * The journey EdrakQi drafts for a confirmed experience from its confirmed transaction pattern (ADR-093), so nobody has
 * to start the blueprint from an empty page.
 *
 * <p>Drawn from the pattern's own steps (amendment of 31 October 2026). The first draft on production, ASM-00000003 for
 * EXP-00000059, named its steps {@code flow_1_other}…, invented {@code gap.flow_3_other} for the steps no reference
 * matched, chained every leftover reference after the pattern in list order (merchant identity after the delivery) and
 * made success wait on the refund, as if every pickup ended in one. Now:
 * <ul>
 *   <li><b>The main path</b> is the pattern's steps in order: the step's actor acts, its action is the sentence, its id
 *       is the action's verb and object ({@code announce_surplus}, {@code collect_and_deliver}) and it brings about
 *       the same in the past ({@code surplus_announced}). It carries its step ({@code TXP-…#n}) and every exchange that
 *       happens there ({@code TXP-…#e<n>}: the giver's step, else the receiver's), so every flow is carried. A pattern
 *       with no steps has its exchanges as the path.</li>
 *   <li><b>The capability references</b> go by meaning, not list order: each on the step whose action it names (an
 *       announcement on the step that announces, an assignment on the claim, a dispatch on the collection,
 *       notifications on the telling). What only supports a step is placed where it serves: identity before the
 *       first step, a safety or handover check before the collection, evidence at the receipt. A step no reference
 *       names is a declared gap of its own id ({@code gap.tell_holder}); a {@code gap.flow_*} is never invented.</li>
 *   <li><b>What goes wrong is a branch.</b> A refund or a dispute hangs off the receipt, with the evidence that
 *       decides it, labelled with the pattern's dispute rule ("only when: …"). EAL has no condition, so the branch is
 *       the steps success does not require: success is the main path's outcomes (delivered, the holder told).</li>
 * </ul>
 *
 * <p>Deterministic, and only a draft: EdrakQi proposes it as itself, the EAL validator checks it, and a person with
 * authority over the area confirms it or corrects it.
 */
final class AssemblyDraft {

    /**
     * @param branch the ids of the steps that run only when a dispute rule says so; success does not require them
     */
    record Draft(String patternRef, String intent, List<Journey.Step> steps, List<String> success,
                 List<String> branch) {
    }

    /** Where a capability reference that names no step of the pattern serves. */
    enum Role { BEFORE, GATE, EVIDENCE, BRANCH, ALONGSIDE }

    /** Words that mean the same thing to a journey, by the stems that say them. */
    private static final Map<String, List<String>> MEANING = new LinkedHashMap<>();

    static {
        MEANING.put("announce", List.of("announc", "list", "post", "publish", "advertis", "offer"));
        MEANING.put("claim", List.of("claim", "assign", "match", "reserv", "book", "accept", "request"));
        MEANING.put("collect", List.of("collect", "pickup", "pick", "dispatch", "deliver", "courier", "transport",
                "logistic", "fetch", "carr", "drop"));
        MEANING.put("tell", List.of("tell", "told", "notif", "inform", "alert", "messag", "remind"));
        MEANING.put("pay", List.of("pay", "paid", "fee", "charge", "bill", "price", "wallet", "money", "deposit"));
        MEANING.put("refund", List.of("refund", "reimburs", "compensat", "chargeback"));
        MEANING.put("dispute", List.of("disput", "complain", "spoil"));
        MEANING.put("verify", List.of("verif", "identit", "kyc", "onboard", "regist", "licen"));
        MEANING.put("handover", List.of("handover", "hand"));
        MEANING.put("safety", List.of("safety", "hygien", "inspect", "quality", "traceab", "trace", "cold"));
        MEANING.put("evidence", List.of("photo", "evidence", "proof", "picture", "receipt"));
    }

    private static final Set<String> ARTICLES = Set.of("the", "a", "an", "its", "their", "his", "her", "our", "your",
            "some", "any", "all", "each", "every");
    private static final Set<String> PRONOUNS = Set.of("it", "them", "they", "he", "she", "this", "that", "these",
            "those", "everything", "something", "someone", "whoever", "what", "which", "who");
    private static final Set<String> PREPOSITIONS = Set.of("at", "to", "in", "on", "by", "for", "from", "with", "into",
            "onto", "per", "before", "after", "until", "about", "of", "over", "under");
    private static final Set<String> STOP = Set.of("and", "or", "but", "was", "is", "are", "be", "been", "not", "only",
            "gap", "cap", "isc");
    private static final Map<String, String> PAST = Map.ofEntries(Map.entry("tell", "told"), Map.entry("give", "given"),
            Map.entry("pay", "paid"), Map.entry("send", "sent"), Map.entry("take", "taken"), Map.entry("leave", "left"),
            Map.entry("hold", "held"), Map.entry("get", "got"), Map.entry("bring", "brought"), Map.entry("make", "made"),
            Map.entry("buy", "bought"), Map.entry("sell", "sold"), Map.entry("find", "found"), Map.entry("keep", "kept"),
            Map.entry("put", "put"), Map.entry("set", "set"), Map.entry("go", "gone"), Map.entry("see", "seen"),
            Map.entry("know", "known"), Map.entry("drop", "dropped"), Map.entry("ship", "shipped"),
            Map.entry("stop", "stopped"), Map.entry("plan", "planned"), Map.entry("lead", "led"),
            Map.entry("meet", "met"), Map.entry("hand", "handed"), Map.entry("read", "read"), Map.entry("win", "won"));

    private AssemblyDraft() {
    }

    /** One step while it is drafted: what it is, and the meanings it is matched by. */
    private static final class Node {
        final String id;
        final String actor;
        final String phase;
        final String label;
        final List<String> requires = new ArrayList<>();
        final String produces;
        final List<String> covers = new ArrayList<>();
        final Set<String> verbs;
        final Set<String> words;
        final Set<String> actorWords;
        final boolean main;
        boolean branch;
        String capability;

        Node(String id, String actor, String phase, String label, String produces, Set<String> verbs,
             Set<String> words, boolean main) {
            this.id = id;
            this.actor = actor;
            this.phase = phase;
            this.label = label;
            this.produces = produces;
            this.verbs = verbs;
            this.words = words;
            this.actorWords = meanings(actor);
            this.main = main;
        }
    }

    /**
     * @param disputeRules the pattern's dispute rules, the words a branch is labelled with
     * @param registered   whether a capability reference identified itself in ISC's register
     */
    static Draft compose(String patternRef, String patternName, List<TransactionShape.Step> patternSteps,
                         List<TransactionShape.Exchange> exchanges, List<String> disputeRules,
                         List<String> capabilityRefs, Predicate<String> registered) {
        var ids = new HashSet<String>();
        var states = new HashSet<String>();
        var main = mainPath(patternRef, patternSteps, exchanges, ids, states);
        var path = new ArrayList<>(main);

        // The references, by meaning: first each on the step whose action it names.
        var refs = new ArrayList<String>(new LinkedHashSet<>((capabilityRefs == null ? List.<String>of()
                : capabilityRefs).stream().filter(r -> r != null && !r.isBlank()).map(String::strip).toList()));
        var roles = new LinkedHashMap<String, Role>();
        refs.forEach(r -> roles.put(r, roleOf(meanings(bare(r)))));
        record Fit(int ref, int step, int score) {
        }
        var fits = new ArrayList<Fit>();
        for (var i = 0; i < refs.size(); i++) {
            for (var j = 0; j < main.size(); j++) {
                var score = score(meanings(bare(refs.get(i))), main.get(j));
                // What only supports a step takes one when it is that step's very action.
                if (score >= (roles.get(refs.get(i)) == Role.ALONGSIDE ? 2 : 3)) {
                    fits.add(new Fit(i, j, score));
                }
            }
        }
        fits.sort(Comparator.comparingInt(Fit::score).reversed().thenComparingInt(Fit::ref)
                .thenComparingInt(Fit::step));
        var placed = new HashSet<String>();
        for (var f : fits) {
            var ref = refs.get(f.ref());
            var step = main.get(f.step());
            if (!placed.contains(ref) && step.capability == null) {
                step.capability = ref;
                placed.add(ref);
            }
        }
        // A reference with a word in common with a step nobody took, takes it.
        for (var ref : refs) {
            if (placed.contains(ref) || roles.get(ref) != Role.ALONGSIDE) {
                continue;
            }
            main.stream().filter(s -> s.capability == null && score(meanings(bare(ref)), s) >= 1).findFirst()
                    .ifPresent(s -> {
                        s.capability = ref;
                        placed.add(ref);
                    });
        }

        // Then what supports a step, where it serves it.
        var rest = refs.stream().filter(r -> !placed.contains(r)).toList();
        var branchToCome = rest.stream().anyMatch(r -> roles.get(r) == Role.BRANCH);
        var receipt = receipt(main);
        Node anchor = receipt;
        for (var role : Role.values()) {
            for (var ref : rest) {
                if (roles.get(ref) != role) {
                    continue;
                }
                var words = words(ref);
                var id = unique(snake(bare(ref)), "capability", ids);
                switch (role) {
                    case BEFORE -> {
                        var target = main.getFirst();
                        var n = new Node(id, target.actor, "Getting ready", target.actor + " is verified: " + words,
                                unique(id + "_verified", id, states), Set.of(), Set.of(), false);
                        gate(n, target, path);
                        n.capability = ref;
                    }
                    case GATE -> {
                        var target = handover(main);
                        var n = new Node(id, target.actor, "Handing over", target.actor + " takes it over under "
                                + words, unique(id + "_checked", id, states), Set.of(), Set.of(), false);
                        gate(n, target, path);
                        n.capability = ref;
                    }
                    case EVIDENCE -> {
                        var actor = receiverAt(receipt, exchanges);
                        var n = new Node(id, actor, branchToCome ? "When it goes wrong" : "Handing over",
                                actor + (branchToCome ? " shows " + words + " of what arrived, as the rule says: "
                                        + rule(ref, disputeRules) : " records what arrived: " + words),
                                unique(id + "_recorded", id, states), Set.of(), Set.of(), false);
                        n.requires.add(anchor.produces);
                        n.branch = branchToCome;
                        n.capability = ref;
                        if (branchToCome) {
                            // The branch goes last, after the main path, where a reader expects what goes wrong.
                            path.add(n);
                            anchor = n;
                        } else {
                            path.add(path.indexOf(anchor) + 1, n);
                        }
                    }
                    case BRANCH -> {
                        var actor = payee(exchanges);
                        var n = new Node(id, actor, "When it goes wrong", actor + " gives the " + words
                                + ", only when: " + rule(ref, disputeRules), unique(id + "_settled", id, states),
                                Set.of(), Set.of(), false);
                        n.requires.add(anchor.produces);
                        n.branch = true;
                        n.capability = ref;
                        path.add(n);
                    }
                    case ALONGSIDE -> {
                        var target = main.stream().max(Comparator.comparingInt(s -> score(meanings(bare(ref)), s)))
                                .filter(s -> score(meanings(bare(ref)), s) > 0).orElse(main.getLast());
                        var n = new Node(id, "ISC", target.phase, "ISC provides " + words,
                                unique(id + "_done", id, states), Set.of(), Set.of(), false);
                        n.requires.add(target.produces);
                        n.capability = ref;
                        path.add(path.indexOf(target) + 1, n);
                    }
                }
            }
        }

        // Success: what the main path brings about that nothing after it needs, and the receipt a branch hangs from.
        var needed = new HashSet<String>();
        path.stream().filter(n -> !n.branch).forEach(n -> needed.addAll(n.requires));
        var success = new ArrayList<String>();
        var hung = path.stream().anyMatch(n -> n.branch);
        for (var n : path) {
            if (!n.branch && (!needed.contains(n.produces) || (hung && n == receipt))) {
                success.add(n.produces);
            }
        }
        var steps = path.stream().map(n -> new Journey.Step(n.id, n.actor, n.phase, n.label, n.capability,
                n.capability == null || !registered.test(n.capability), List.copyOf(n.requires), List.of(n.produces),
                0, null, List.copyOf(n.covers))).toList();
        return new Draft(patternRef, patternName, steps, List.copyOf(success),
                path.stream().filter(n -> n.branch).map(n -> n.id).toList());
    }

    /** The pattern's steps in order, each carrying its flow and the exchanges that happen there; else its exchanges. */
    private static List<Node> mainPath(String patternRef, List<TransactionShape.Step> patternSteps,
                                       List<TransactionShape.Exchange> exchanges, Set<String> ids,
                                       Set<String> states) {
        var out = new ArrayList<Node>();
        var given = exchanges == null ? List.<TransactionShape.Exchange>of() : exchanges;
        if (patternSteps != null && !patternSteps.isEmpty()) {
            for (var i = 0; i < patternSteps.size(); i++) {
                var s = patternSteps.get(i);
                var order = s.order() == null ? i + 1 : s.order();
                var action = withoutActor(s.action(), s.actor());
                var phrase = Phrase.of(action);
                var id = unique(phrase.id(), "step_" + order, ids);
                var label = said(s.action()).startsWith(said(s.actor())) ? s.action() : s.actor() + " " + s.action();
                var n = new Node(id, s.actor(), PatternJourney.chapter(s.kind() == null ? null : s.kind().name()),
                        label, unique(phrase.state(), id + "_done", states), phrase.verbs(), meanings(action), true);
                n.covers.add(patternRef + "#" + order);
                out.add(n);
            }
            for (var i = 0; i < given.size(); i++) {
                where(given.get(i), out).covers.add(patternRef + "#e" + (i + 1));
            }
        } else {
            for (var i = 0; i < given.size(); i++) {
                var x = given.get(i);
                var phrase = Phrase.of("gives " + x.what());
                var id = unique(phrase.id(), "exchange_" + (i + 1), ids);
                var n = new Node(id, x.from(), "", x.from() + " gives " + x.to() + " " + x.what()
                        + (x.when() == null ? "" : " (" + x.when() + ")"), unique(phrase.state(), id + "_done", states),
                        phrase.verbs(), meanings(x.what() + " " + (x.when() == null ? "" : x.when())), true);
                n.covers.add(patternRef + "#e" + (i + 1));
                out.add(n);
            }
        }
        if (out.isEmpty()) {
            throw new IllegalArgumentException("The transaction pattern has no steps and no exchanges: there is "
                    + "nothing to draft a journey from.");
        }
        for (var i = 1; i < out.size(); i++) {
            out.get(i).requires.add(out.get(i - 1).produces);
        }
        return out;
    }

    /** The step an exchange happens at: the giver's, else the receiver's, the one its words share most; else the first. */
    private static Node where(TransactionShape.Exchange x, List<Node> steps) {
        var what = meanings(x.what() + " " + (x.when() == null ? "" : x.when()));
        Node best = steps.getFirst();
        var most = 0;
        for (var s : steps) {
            var score = (sameParty(s.actor, x.from()) ? 3 : sameParty(s.actor, x.to()) ? 1 : 0)
                    + (int) what.stream().filter(s.words::contains).count();
            if (score > most) {
                most = score;
                best = s;
            }
        }
        return best;
    }

    /** A gate: the new step needs what the step it guards needed, and that step now needs it too. */
    private static void gate(Node n, Node target, List<Node> path) {
        n.requires.addAll(target.requires);
        target.requires.add(n.produces);
        path.add(path.indexOf(target), n);
    }

    /** The step where the value is handed over: the collection or the handover, else the last. */
    private static Node handover(List<Node> main) {
        return main.stream().filter(s -> s.verbs.contains("collect") || s.verbs.contains("handover")).findFirst()
                .or(() -> main.stream().filter(s -> s.words.contains("collect") || s.words.contains("handover"))
                        .findFirst())
                .orElse(main.getLast());
    }

    /** The step that delivers: the one whose action says so, else the collection, else the last. */
    private static Node receipt(List<Node> main) {
        return main.stream().filter(s -> s.verbs.contains("collect") && s.label.toLowerCase(Locale.ROOT)
                        .contains("deliver")).findFirst()
                .or(() -> main.stream().filter(s -> s.verbs.contains("collect")).reduce((a, b) -> b))
                .orElse(main.getLast());
    }

    /** Who receives at a step: the receiver of the exchange its actor gives, else its actor. */
    private static String receiverAt(Node step, List<TransactionShape.Exchange> exchanges) {
        if (exchanges != null) {
            for (var i = 0; i < exchanges.size(); i++) {
                var x = exchanges.get(i);
                var key = "#e" + (i + 1);
                if (step.covers.stream().anyMatch(c -> c.endsWith(key)) && sameParty(step.actor, x.from())) {
                    return x.to();
                }
            }
        }
        return step.actor;
    }

    /** Who gives money back: the receiver of the exchange that moves money, else ISC. */
    private static String payee(List<TransactionShape.Exchange> exchanges) {
        if (exchanges != null) {
            for (var x : exchanges) {
                if (meanings(x.what()).contains("pay")) {
                    return x.to();
                }
            }
        }
        return "ISC";
    }

    /** The dispute rule a branch runs on: the one sharing most meaning with the reference, else the first. */
    private static String rule(String ref, List<String> disputeRules) {
        if (disputeRules == null || disputeRules.isEmpty()) {
            return "a person upholds a dispute";
        }
        var want = meanings(bare(ref));
        String best = null;
        var most = 0;
        for (var r : disputeRules) {
            if (r == null || r.isBlank()) {
                continue;
            }
            var shared = (int) meanings(r).stream().filter(want::contains).count();
            if (best == null || shared > most) {
                best = r.strip();
                most = shared;
            }
        }
        return best == null ? "a person upholds a dispute" : best;
    }

    /** How much a reference means what a step does: its very action counts three, other words and the actor one. */
    static int score(Set<String> ref, Node step) {
        var score = 0;
        for (var m : ref) {
            score += step.verbs.contains(m) ? 3 : step.words.contains(m) || step.actorWords.contains(m) ? 1 : 0;
        }
        return score;
    }

    /** Where a reference serves when it names no step of the pattern. */
    static Role roleOf(Set<String> meanings) {
        if (meanings.contains("refund") || meanings.contains("dispute")) {
            return Role.BRANCH;
        }
        if (meanings.contains("evidence")) {
            return Role.EVIDENCE;
        }
        if (meanings.contains("handover") || meanings.contains("safety")) {
            return Role.GATE;
        }
        if (meanings.contains("verify")) {
            return Role.BEFORE;
        }
        return Role.ALONGSIDE;
    }

    /** What the words mean: a stem of {@link #MEANING} names its meaning; any other word, its first five letters. */
    static Set<String> meanings(String text) {
        var out = new LinkedHashSet<String>();
        if (text == null) {
            return out;
        }
        for (var w : text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
            if (w.length() < 3 || STOP.contains(w) || ARTICLES.contains(w) || PRONOUNS.contains(w)
                    || PREPOSITIONS.contains(w)) {
                continue;
            }
            out.add(meaning(w));
        }
        return out;
    }

    private static String meaning(String word) {
        for (var e : MEANING.entrySet()) {
            if (e.getValue().stream().anyMatch(word::startsWith)) {
                return e.getKey();
            }
        }
        return word.length() > 5 ? word.substring(0, 5) : word;
    }

    /** Two names for one party: the same words, or the same last word ("partner", "delivery partner"). */
    private static boolean sameParty(String a, String b) {
        var x = said(a);
        var y = said(b);
        if (x.isEmpty() || y.isEmpty()) {
            return false;
        }
        return x.equals(y) || x.substring(x.lastIndexOf(' ') + 1).equals(y.substring(y.lastIndexOf(' ') + 1));
    }

    /**
     * An action read as a verb and its object: "announces the surplus and leaves" is {@code announce_surplus}, bringing
     * about {@code surplus_announced}; "collects at closing and delivers" is {@code collect_and_deliver}.
     */
    record Phrase(String verb, String second, List<String> object) {

        static Phrase of(String action) {
            var t = new ArrayList<String>();
            for (var w : action.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
                if (!w.isEmpty()) {
                    t.add(w);
                }
            }
            if (t.isEmpty()) {
                return new Phrase("", null, List.of());
            }
            var verb = base(t.getFirst());
            var object = new ArrayList<String>();
            var i = 1;
            while (i < t.size()) {
                var w = t.get(i);
                if (w.equals("and") || PRONOUNS.contains(w)) {
                    break;
                }
                if (PREPOSITIONS.contains(w)) {
                    if (!object.isEmpty()) {
                        break;
                    }
                    while (i < t.size() && !t.get(i).equals("and")) {
                        i++;
                    }
                    continue;
                }
                if (!ARTICLES.contains(w) && !STOP.contains(w)) {
                    object.add(w);
                    if (object.size() == 2) {
                        break;
                    }
                }
                i++;
            }
            String second = null;
            if (object.isEmpty()) {
                var and = t.indexOf("and");
                if (and > 0 && and + 1 < t.size() && !ARTICLES.contains(t.get(and + 1))
                        && !PRONOUNS.contains(t.get(and + 1))) {
                    second = base(t.get(and + 1));
                }
            }
            return new Phrase(verb, second, List.copyOf(object));
        }

        String id() {
            if (verb.isEmpty()) {
                return "";
            }
            return object.isEmpty() ? second == null ? verb : verb + "_and_" + second
                    : verb + "_" + String.join("_", object);
        }

        String state() {
            if (verb.isEmpty()) {
                return "";
            }
            return object.isEmpty() ? second == null ? past(verb) : past(verb) + "_and_" + past(second)
                    : String.join("_", object) + "_" + past(verb);
        }

        Set<String> verbs() {
            var out = new LinkedHashSet<String>();
            if (!verb.isEmpty()) {
                out.add(meaning(verb));
            }
            if (second != null) {
                out.add(meaning(second));
            }
            return out;
        }

        /** "announces" → "announce", "carries" → "carry", "passes" → "pass". */
        static String base(String w) {
            if (w.endsWith("ies") && w.length() > 4) {
                return w.substring(0, w.length() - 3) + "y";
            }
            for (var end : List.of("sses", "shes", "ches", "xes", "zes", "oes")) {
                if (w.endsWith(end)) {
                    return w.substring(0, w.length() - 2);
                }
            }
            if (w.endsWith("s") && !w.endsWith("ss") && w.length() > 3) {
                return w.substring(0, w.length() - 1);
            }
            return w;
        }

        static String past(String verb) {
            if (PAST.containsKey(verb)) {
                return PAST.get(verb);
            }
            if (verb.endsWith("e")) {
                return verb + "d";
            }
            if (verb.endsWith("y") && verb.length() > 2 && "aeiou".indexOf(verb.charAt(verb.length() - 2)) < 0) {
                return verb.substring(0, verb.length() - 1) + "ied";
            }
            return verb + "ed";
        }
    }

    private static String withoutActor(String action, String actor) {
        var a = action.strip();
        var who = said(actor);
        return !who.isEmpty() && said(a).startsWith(who + " ") ? a.substring(actor.strip().length()).strip() : a;
    }

    private static String bare(String ref) {
        var r = ref.strip();
        var lower = r.toLowerCase(Locale.ROOT);
        return lower.startsWith("gap.") || lower.startsWith("cap.") ? r.substring(4) : r;
    }

    private static String words(String ref) {
        return bare(ref).replaceAll("[._:/-]+", " ").strip();
    }

    private static String said(String s) {
        return s == null ? "" : s.strip().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    private static String snake(String s) {
        return s.strip().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_").replaceAll("^_|_$", "");
    }

    /** The id itself, or the fallback when it has no Latin letters, made unique with a number. */
    private static String unique(String id, String fallback, Set<String> taken) {
        var base = snake(id == null ? "" : id);
        if (base.isEmpty()) {
            base = snake(fallback);
        }
        var candidate = base;
        var n = 2;
        while (!taken.add(candidate)) {
            candidate = base + "_" + n++;
        }
        return candidate;
    }
}
