package com.isc.edrak.review;

import com.isc.edrak.common.Classification;
import com.isc.edrak.experience.Experience;
import com.isc.edrak.experience.ExperienceVersion;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Array;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * What the governed records behind an experience say for its facets (the
 * line's rehearsal, 19 October 2026, gap 1).
 *
 * <p>EdrakQi's draft fills facets from the confirmed record — the pain in the
 * person's words, how value changes hands, the solution's steps — and until
 * now the review read none of it: the pain only from knowledge the version
 * cites, every other facet only from knowledge or decisions tagged with it.
 * An agreed draft that had filled money flow, trust, disputes and who bears
 * each cost from a confirmed {@code TXP-} became a version whose readiness
 * read all four MISSING.
 *
 * <p>The records read, and which facet each speaks for:
 * <ul>
 *   <li><b>pain</b> — a pain ({@code PAIN-}) the version was composed from
 *       (V106), or one the experience is confirmed to be felt in or to remove
 *       (a confirmed {@code pain_relationship}): its statement, in the
 *       person's words;</li>
 *   <li><b>business-model, money-flow, trust, dispute, cost-owners</b> — a
 *       transaction pattern ({@code TXP-}) the version was composed from, one
 *       linked to the experience, one a confirmed solution below runs through,
 *       or (ADR-087) one that names a confirmed service of the experience — a
 *       service that names the experience or that the version was composed
 *       from: its exchanges, its money flow and settlement, its trust rules,
 *       its dispute rules, its risk carriers. Since ADR-087 the patterns are
 *       read whole — parties, steps, exchanges, risk carriers — because
 *       readiness requires a confirmed one, checks the journey carries its
 *       flows, and hands it to the builder in full;</li>
 *   <li><b>journey, personas</b> — a solution ({@code SOL-}) the version was
 *       composed from or proposed for the experience: its steps, whom it is
 *       proposed for. Evidence beside the record's own fields, which still
 *       decide these two (ECD-001: a journey is a drawn assembly, whom it
 *       serves is a confirmed persona).</li>
 * </ul>
 *
 * <p>Each record is read as it stands: its confirmed version when it has one,
 * else its proposal. An item is CONFIRMED only when the record is — and, for a
 * pain found through an edge, the edge too — so a proposal never covers a
 * facet (ADR-004). A caller who may not read proposals sees confirmed items
 * only, and nothing above their clearance.
 */
final class RecordEvidence {

    static final String NOTE_PAIN = "pain";
    static final String NOTE_PATTERN = "transaction pattern";
    static final String NOTE_SOLUTION = "solution";

    record Pain(String ref, String statement, String feltBy, String state, String by, String at) {
    }

    /**
     * One pattern as it stands. {@code exchanges} and {@code riskCarriers} are in words, for the facets; the shape
     * beside them is the pattern whole (ADR-087), and {@code via} says how it is linked to the experience.
     */
    record Pattern(String ref, String name, String state, String by, String at, String exchanges, String moneyFlow,
                   String settlement, List<String> trustRules, List<String> disputeRules, String riskCarriers,
                   long version, String summary, String validatedBy, String via,
                   List<com.isc.edrak.transaction.TransactionShape.Party> parties,
                   List<com.isc.edrak.transaction.TransactionShape.Exchange> exchangeList,
                   List<com.isc.edrak.transaction.TransactionShape.Step> steps,
                   List<com.isc.edrak.transaction.TransactionShape.RiskCarrier> riskCarrierList) {

        /** A pattern read for its facets only: version 1, no shape. */
        Pattern(String ref, String name, String state, String by, String at, String exchanges, String moneyFlow,
                String settlement, List<String> trustRules, List<String> disputeRules, String riskCarriers) {
            this(ref, name, state, by, at, exchanges, moneyFlow, settlement, trustRules, disputeRules, riskCarriers,
                    1, null, null, "it names the experience", List.of(), List.of(), List.of(), List.of());
        }

        boolean confirmed() {
            return "CONFIRMED".equals(state);
        }
    }

    record Solution(String ref, String title, String state, String by, String at, List<String> steps,
                    String proposedFor) {
    }

    static final RecordEvidence NONE = new RecordEvidence(List.of(), List.of(), List.of());

    private final List<Pain> pains;
    private final List<Pattern> patterns;
    private final List<Solution> solutions;

    RecordEvidence(List<Pain> pains, List<Pattern> patterns, List<Solution> solutions) {
        this.pains = List.copyOf(pains);
        this.patterns = List.copyOf(patterns);
        this.solutions = List.copyOf(solutions);
    }

    /** The transaction patterns linked to the experience, as they stand (ADR-087). */
    List<Pattern> patterns() {
        return patterns;
    }

    /** The pains, as items of the journey's pain stage. */
    List<ExperienceJourneyService.Item> painItems() {
        var out = new ArrayList<ExperienceJourneyService.Item>();
        for (var p : pains) {
            out.add(new ExperienceJourneyService.Item(p.ref(), p.statement(), p.state(), p.by(), p.at(),
                    NOTE_PAIN));
        }
        return out;
    }

    /** What the records say for one facet; empty for a facet no record here speaks for. */
    List<ExperienceJourneyService.Item> forFacet(String code) {
        var out = new ArrayList<ExperienceJourneyService.Item>();
        switch (code) {
            case "business-model" -> patterns.forEach(t -> add(out, t, t.exchanges()));
            case "money-flow" -> patterns.forEach(t -> {
                var parts = new ArrayList<String>();
                if (nb(t.moneyFlow())) {
                    parts.add(t.moneyFlow().strip());
                }
                if (nb(t.settlement())) {
                    parts.add("settlement: " + t.settlement().strip());
                }
                add(out, t, String.join("; ", parts));
            });
            case "trust" -> patterns.forEach(t -> add(out, t, String.join("; ", t.trustRules())));
            case "dispute" -> patterns.forEach(t -> add(out, t, String.join("; ", t.disputeRules())));
            case "cost-owners" -> patterns.forEach(t -> add(out, t, t.riskCarriers()));
            case "journey" -> solutions.stream().filter(s -> !s.steps().isEmpty()).forEach(s -> {
                var line = new StringBuilder();
                for (var i = 0; i < s.steps().size(); i++) {
                    line.append(i == 0 ? "" : "; ").append(i + 1).append(". ").append(s.steps().get(i));
                }
                out.add(new ExperienceJourneyService.Item(s.ref(), s.title() + ": " + line, s.state(), s.by(),
                        s.at(), NOTE_SOLUTION));
            });
            case "personas" -> solutions.stream().filter(s -> nb(s.proposedFor())).forEach(s -> out.add(
                    new ExperienceJourneyService.Item(s.ref(), s.title() + ": proposed for " + s.proposedFor().strip(),
                            s.state(), s.by(), s.at(), NOTE_SOLUTION)));
            default -> {
                // No record here speaks for it: knowledge or a decision filed against the facet does.
            }
        }
        return out;
    }

    private static void add(List<ExperienceJourneyService.Item> out, Pattern t, String said) {
        if (nb(said)) {
            out.add(new ExperienceJourneyService.Item(t.ref(), t.name() + ": " + said.strip(), t.state(), t.by(),
                    t.at(), NOTE_PATTERN));
        }
    }

    // ── reading the record ────────────────────────────────────────────────

    private static final String STATES = "('CONFIRMED','PROPOSED')";
    private static final String ORDER = "CASE %s.state WHEN 'CONFIRMED' THEN 0 ELSE 1 END, %s.version DESC";

    /** The records behind one version of an experience, as {@code caller} may read them. */
    static RecordEvidence read(JdbcTemplate jdbc, Experience e, ExperienceVersion v, CallerIdentity caller) {
        var carried = v.getRecordRefs().toArray(String[]::new);
        var proposals = caller.mayReadProposals();

        var pains = new ArrayList<Pain>();
        for (var m : jdbc.queryForList("SELECT DISTINCT ON (p.public_id) p.public_id, pv.statement, pv.felt_by, "
                + "pv.state, pv.proposed_by, pv.proposed_at::text AS at, pv.classification, "
                + "(p.public_id = ANY(?) OR EXISTS (SELECT 1 FROM pain_relationship r WHERE r.pain_id = p.id "
                + "AND r.experience_id = ? AND r.state = 'CONFIRMED')) AS bound "
                + "FROM pain p JOIN pain_version pv ON pv.pain_id = p.id "
                + "WHERE pv.state IN " + STATES + " AND p.archived_at IS NULL AND p.merged_into IS NULL "
                + "AND (p.public_id = ANY(?) OR EXISTS (SELECT 1 FROM pain_relationship r WHERE r.pain_id = p.id "
                + "AND r.experience_id = ? AND r.state IN " + STATES + ")) "
                + "ORDER BY p.public_id, " + ORDER.formatted("pv", "pv"), carried, e.getId(), carried, e.getId())) {
            var state = "CONFIRMED".equals(m.get("state")) && Boolean.TRUE.equals(m.get("bound")) ? "CONFIRMED"
                    : "PROPOSED";
            if (readable(m, state, proposals, caller)) {
                pains.add(new Pain(str(m, "public_id"), str(m, "statement"), str(m, "felt_by"), state,
                        str(m, "proposed_by"), str(m, "at")));
            }
        }

        var solutions = new ArrayList<Solution>();
        var patternRefs = new LinkedHashSet<String>(v.getRecordRefs());
        for (var m : jdbc.queryForList("SELECT DISTINCT ON (s.public_id) s.public_id, sv.title, sv.state, "
                + "sv.proposed_by, sv.proposed_at::text AS at, sv.classification, sv.steps, sv.proposed_for, "
                + "sv.transaction_pattern_refs FROM solution s JOIN solution_version sv ON sv.solution_id = s.id "
                + "WHERE sv.state IN " + STATES + " AND (s.public_id = ANY(?) OR sv.experience_ref = ?) "
                + "ORDER BY s.public_id, " + ORDER.formatted("sv", "sv"), carried, e.getPublicId())) {
            var state = str(m, "state");
            if (readable(m, state, proposals, caller)) {
                solutions.add(new Solution(str(m, "public_id"), str(m, "title"), state, str(m, "proposed_by"),
                        str(m, "at"), array(m.get("steps")), str(m, "proposed_for")));
                if ("CONFIRMED".equals(state)) {
                    // How value changes hands in a confirmed solution is how it changes hands in the experience.
                    patternRefs.addAll(array(m.get("transaction_pattern_refs")));
                }
            }
        }

        // ADR-087: the patterns Nawaar brings with the experts name a service, and the service names the
        // experience. A confirmed service of the experience links its patterns.
        var linkedServices = jdbc.queryForList("SELECT DISTINCT s.public_id FROM business_service s "
                + "JOIN business_service_version sv ON sv.service_id = s.id WHERE sv.state = 'CONFIRMED' "
                + "AND s.archived_at IS NULL AND (sv.experience_refs @> ARRAY[?]::text[] OR s.public_id = ANY(?))",
                String.class, e.getPublicId(), carried);
        var serviceArray = linkedServices.toArray(String[]::new);

        var patterns = new ArrayList<Pattern>();
        var named = patternRefs.toArray(String[]::new);
        for (var m : jdbc.queryForList("SELECT DISTINCT ON (t.public_id) t.public_id, tv.name, tv.state, "
                + "tv.proposed_by, tv.proposed_at::text AS at, tv.classification, tv.money_flow, tv.settlement, "
                + "tv.trust_rules, tv.dispute_rules, tv.version, tv.summary, tv.validated_by, tv.experience_refs, "
                + "tv.service_refs, tv.parties::text AS parties_json, tv.exchanges::text AS exchanges_json, "
                + "tv.steps::text AS steps_json, tv.risk_carriers::text AS risk_json, "
                + "(SELECT string_agg(concat_ws(' ', x->>'from', 'gives', x->>'to', x->>'what', "
                + "CASE WHEN x->>'when' IS NULL THEN NULL ELSE '(' || (x->>'when') || ')' END), '; ') "
                + "FROM jsonb_array_elements(tv.exchanges) x) AS exchanges, "
                + "(SELECT string_agg(concat_ws(' — carried by ', x->>'risk', x->>'carriedBy'), '; ') "
                + "FROM jsonb_array_elements(tv.risk_carriers) x) AS risk_carriers "
                + "FROM transaction_pattern t JOIN transaction_pattern_version tv ON tv.pattern_id = t.id "
                + "WHERE tv.state IN " + STATES + " AND (t.public_id = ANY(?) OR tv.experience_refs @> ARRAY[?]::text[] "
                + "OR tv.service_refs && ?::text[]) "
                + "ORDER BY t.public_id, " + ORDER.formatted("tv", "tv"), named, e.getPublicId(), serviceArray)) {
            var state = str(m, "state");
            if (readable(m, state, proposals, caller)) {
                var ref = str(m, "public_id");
                var services = new ArrayList<>(array(m.get("service_refs")));
                services.retainAll(linkedServices);
                var via = v.getRecordRefs().contains(ref) ? "the version was composed from it"
                        : patternRefs.contains(ref) ? "a confirmed solution of the experience runs through it"
                        : array(m.get("experience_refs")).contains(e.getPublicId()) ? "it names the experience"
                        : "it names " + String.join(", ", services) + ", a confirmed service of the experience";
                patterns.add(new Pattern(ref, str(m, "name"), state, str(m, "proposed_by"),
                        str(m, "at"), str(m, "exchanges"), str(m, "money_flow"), str(m, "settlement"),
                        array(m.get("trust_rules")), array(m.get("dispute_rules")), str(m, "risk_carriers"),
                        ((Number) m.get("version")).longValue(), str(m, "summary"), str(m, "validated_by"), via,
                        shape(str(m, "parties_json"), p -> new com.isc.edrak.transaction.TransactionShape.Party(
                                text(p, "role"), text(p, "description"))),
                        shape(str(m, "exchanges_json"), x -> new com.isc.edrak.transaction.TransactionShape.Exchange(
                                text(x, "from"), text(x, "to"), text(x, "what"), text(x, "when"))),
                        shape(str(m, "steps_json"), x -> new com.isc.edrak.transaction.TransactionShape.Step(
                                x.get("order") instanceof Number n ? n.intValue() : null, text(x, "actor"),
                                text(x, "action"), x.get("kind") == null ? null
                                : com.isc.edrak.transaction.TransactionShape.StepKind.valueOf(text(x, "kind")))),
                        shape(str(m, "risk_json"), x -> new com.isc.edrak.transaction.TransactionShape.RiskCarrier(
                                text(x, "risk"), text(x, "carriedBy")))));
            }
        }
        return new RecordEvidence(pains, patterns, solutions);
    }

    private static boolean readable(Map<String, Object> row, String state, boolean proposals, CallerIdentity caller) {
        if (!"CONFIRMED".equals(state) && !proposals) {
            return false;
        }
        try {
            return caller.mayRead(Classification.valueOf(str(row, "classification")));
        } catch (IllegalArgumentException unknown) {
            return false;
        }
    }

    private static final tools.jackson.databind.ObjectMapper JSON = new tools.jackson.databind.ObjectMapper();

    /** A JSONB array of objects, each made into a record; an element that does not make one is left out. */
    @SuppressWarnings("unchecked")
    private static <T> List<T> shape(String json, java.util.function.Function<Map<String, Object>, T> make) {
        var out = new ArrayList<T>();
        if (json == null || json.isBlank()) {
            return out;
        }
        try {
            for (var o : JSON.readValue(json, List.class)) {
                if (o instanceof Map<?, ?> m) {
                    try {
                        out.add(make.apply((Map<String, Object>) m));
                    } catch (IllegalArgumentException incomplete) {
                        // A row the register would not have taken: not part of the pattern as a builder reads it.
                    }
                }
            }
        } catch (RuntimeException unreadable) {
            return List.of();
        }
        return out;
    }

    private static String text(Map<String, Object> m, String key) {
        var value = m.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private static String str(Map<String, Object> row, String key) {
        var value = row.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private static List<String> array(Object value) {
        try {
            if (value instanceof Array a) {
                var out = new ArrayList<String>();
                for (var o : (Object[]) a.getArray()) {
                    if (o != null && !String.valueOf(o).isBlank()) {
                        out.add(String.valueOf(o));
                    }
                }
                return out;
            }
        } catch (SQLException unreadable) {
            return List.of();
        }
        return List.of();
    }

    private static boolean nb(String s) {
        return s != null && !s.isBlank();
    }
}
