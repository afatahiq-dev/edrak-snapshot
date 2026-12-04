package com.isc.edrak.capabilitycontext;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What ISC's own capability register holds for an action, by its words (owner, 24 October 2026).
 *
 * <p>On 23 October a console conversation revealed «صمون حار ومقرمش بموعد محدد» and declared four capability gaps —
 * taking the order, baking to order, telling the customer, organising pickup — because Labeeb's {@code search_tools}
 * answered {@code []}. The register held 108 capabilities, all announced by Labeeb itself: Gini's orders, stock and
 * checkout, QiMAP's nearby places and geofence. Nothing looked there. This does, before a gap is declared.
 *
 * <p>It only reads. The register is kept in step with what ISC actually offers by the capability authority's sync
 * ({@code CapabilityAuthorityService}): what Labeeb announces is registered or refreshed there, and nowhere else. A
 * match here is "ISC's register holds this, as Labeeb last announced it", never "it is available now": that stays
 * Labeeb's to say, and the caller says so.
 *
 * <p>Words, not meaning: the register's names and descriptions are English, and the action is asked in English. A
 * few families of words a person uses for the same thing («order», «checkout», «basket») are read as one; nothing is
 * inferred beyond them. At least half the step's telling words must be in a capability's id or name.
 */
@Component
public class CapabilityRegisterSearch {

    /** One capability the register holds for the action. */
    public record Match(String registryId, String name, String description, String source, Instant lastAnnounced,
                        boolean sandboxOnly, int score, String kind, String state, String ownerFunction,
                        String server) {

        /** A Qi (ISC) capability: Qi's own, filed by a person or from a capability server (ADR-105). */
        public boolean qi() {
            return "ISC".equals(kind);
        }
    }

    /** How many matches are returned for one action. */
    public static final int LIMIT = 6;
    /** Characters of a description read and returned. */
    private static final int DESCRIPTION_CHARS = 240;
    private static final String SANDBOX_ONLY = "[sandbox only]";
    private static final Pattern NON_WORD = Pattern.compile("[^\\p{L}\\p{N}]+");

    /** Words that name no capability: an action's grammar, not its subject. */
    private static final Set<String> GENERIC = Set.of(
            "a", "an", "the", "to", "of", "for", "and", "or", "in", "on", "at", "by", "with", "from", "into", "is",
            "are", "be", "it", "its", "their", "his", "her", "them", "this", "that", "these", "those", "who", "what",
            "when", "how", "one", "each", "every", "all", "any", "some", "via", "as", "can", "will", "do", "does",
            "get", "make", "let", "use", "using", "show", "list", "give", "take", "set", "see", "find", "manage",
            "handle", "verify", "check", "confirm", "know", "create", "update", "send", "print", "add", "change",
            "choose", "select", "keep", "allow", "run", "read", "write", "open", "close", "help", "person", "people", "customer", "customers", "user", "users", "someone", "time", "times", "new",
            "edrak", "isc", "qi", "tool", "tools", "api", "post", "id", "own", "only", "sandbox", "s");

    /** Words a person uses for the same thing, read as one family. */
    private static final List<Set<String>> FAMILIES = List.of(
            Set.of("order", "purchase", "buy", "basket", "cart", "checkout"),
            Set.of("pay", "payment", "charge", "checkout", "quote", "price", "cost", "bill"),
            Set.of("near", "nearby", "nearest", "location", "locate", "place", "map", "where", "around", "distance",
                    "reachable", "gis"),
            Set.of("arrive", "arrival", "pickup", "collect", "geofence"),
            Set.of("stock", "inventory", "quantity"),
            Set.of("product", "catalog", "catalogue", "menu", "item"),
            Set.of("notify", "notification", "message", "sms", "alert"),
            Set.of("deliver", "delivery", "courier", "track", "tracking", "shipping"),
            Set.of("receipt", "invoice"),
            Set.of("merchant", "shop", "store", "seller", "vendor", "branch"),
            Set.of("schedule", "slot", "booking", "book", "reserve", "reservation", "appointment"),
            Set.of("rule", "regulation", "law", "compliance", "licence", "license", "clause"));

    private final JdbcTemplate jdbc;

    public CapabilityRegisterSearch(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** One capability as the register holds it. */
    public record Row(String registryId, String name, String description, String source, Instant lastAnnounced,
                      String kind, String state, String ownerFunction, String server) {

        /** A builder block as Labeeb announced it. */
        public Row(String registryId, String name, String description, String source, Instant lastAnnounced) {
            this(registryId, name, description, source, lastAnnounced, "BUILDER", "ANNOUNCED", null, null);
        }
    }

    /** The register's capabilities for the action, best first; empty when its words name none. */
    public List<Match> search(String action) {
        if (words(action).isEmpty()) {
            return List.of();
        }
        return rank(action, jdbc.query("""
                select c.registry_id, c.name, c.description, c.registry_source,
                       coalesce(c.updated_at, c.created_at), c.kind, c.state, c.owner_function, m.name
                  from capability_reference c
                  left join mcp_endpoint m on c.registry_source = 'mcp:' || m.id::text
                 where c.state <> 'RETIRED'""",
                (rs, n) -> new Row(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getTimestamp(5) == null ? null : rs.getTimestamp(5).toInstant(), rs.getString(6),
                        rs.getString(7), rs.getString(8), rs.getString(9))));
    }

    /** The rows that name the action, best first: a word of the action in the id or the name, at least. */
    static List<Match> rank(String action, List<Row> rows) {
        var asked = new ArrayList<Set<String>>();
        for (var w : words(action)) {
            asked.add(readAs(w));
        }
        if (asked.isEmpty()) {
            return List.of();
        }
        var out = new ArrayList<Match>();
        for (var r : rows) {
            var description = r.description() == null ? "" : r.description();
            // The id and the name say what it is; the description only supports them.
            // A capability server's tool is named by the tool, not by the server: "Qi Merchant ID"'s ping is no
            // merchant capability (ADR-105).
            var id = r.source() != null && r.source().startsWith("mcp:")
                    ? r.registryId().substring(r.registryId().lastIndexOf('.') + 1) : r.registryId();
            var named = readAs(words(id + " " + r.name()));
            var described = readAs(words(description.length() > DESCRIPTION_CHARS * 2
                    ? description.substring(0, DESCRIPTION_CHARS * 2) : description));
            var score = 0;
            var inName = 0;
            for (var word : asked) {
                if (meets(word, named)) {
                    score += 3;
                    inName++;
                }
                if (meets(word, described)) {
                    score += 1;
                }
            }
            // A name made of the step's words ranks above a name that merely shares one: "List nearby places" before
            // "Qi_Maps__help" for "the bakeries near the customer".
            for (var w : words(id + " " + r.name())) {
                for (var word : asked) {
                    if (meets(word, readAs(w))) {
                        score++;
                        break;
                    }
                }
            }
            // At least half the step's telling words name it: "schedule baking to order" is not an order lookup.
            if (inName > 0 && inName * 2 >= asked.size()) {
                var clipped = description.length() > DESCRIPTION_CHARS ? description.substring(0, DESCRIPTION_CHARS) + "…"
                        : description;
                out.add(new Match(r.registryId(), r.name(), clipped.strip(), r.source(), r.lastAnnounced(),
                        description.strip().toLowerCase(Locale.ROOT).startsWith(SANDBOX_ONLY), score, r.kind(),
                        r.state(), r.ownerFunction(), r.server()));
            }
        }
        out.sort(Comparator.comparingInt(Match::score).reversed().thenComparing(Match::registryId));
        return out.size() > LIMIT ? List.copyOf(out.subList(0, LIMIT)) : List.copyOf(out);
    }

    /** The telling words of a text, lower-cased and stemmed. */
    static Set<String> words(String text) {
        var out = new LinkedHashSet<String>();
        if (text == null) {
            return out;
        }
        // registry ids split on their dots and underscores; camel case is not used in them.
        for (var raw : NON_WORD.split(text.toLowerCase(Locale.ROOT).replace('_', ' '))) {
            var w = stem(raw);
            if (w.length() > 1 && !GENERIC.contains(w) && !GENERIC.contains(raw)) {
                out.add(w);
            }
        }
        return out;
    }

    /** A word and every family it belongs to: «checkout» is an order and a payment. */
    private static Set<String> readAs(String word) {
        var out = new LinkedHashSet<String>();
        out.add(word);
        for (var i = 0; i < FAMILIES.size(); i++) {
            if (FAMILIES.get(i).contains(word)) {
                out.add("#" + i);
            }
        }
        return out;
    }

    /** The words of a text, each with its families. */
    private static Set<String> readAs(Set<String> words) {
        var out = new LinkedHashSet<String>();
        words.forEach(w -> out.addAll(readAs(w)));
        return out;
    }

    private static boolean meets(Set<String> word, Set<String> text) {
        for (var w : word) {
            if (text.contains(w)) {
                return true;
            }
        }
        return false;
    }

    /** A light English stem: plurals and verb endings, enough for "orders"/"ordering" to read as "order". */
    static String stem(String w) {
        if (w.length() > 5 && w.endsWith("ing")) {
            return w.substring(0, w.length() - 3);
        }
        if (w.length() > 4 && w.endsWith("ies")) {
            return w.substring(0, w.length() - 3) + "y";
        }
        if (w.length() > 4 && (w.endsWith("ches") || w.endsWith("shes") || w.endsWith("xes"))) {
            return w.substring(0, w.length() - 2);
        }
        if (w.length() > 3 && w.endsWith("s") && !w.endsWith("ss")) {
            return w.substring(0, w.length() - 1);
        }
        if (w.length() > 4 && w.endsWith("ed")) {
            return w.substring(0, w.length() - 2);
        }
        return w;
    }
}
