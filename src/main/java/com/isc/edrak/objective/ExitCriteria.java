package com.isc.edrak.objective;

import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.review.ExperienceFacets;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The exit criteria of an Interaction Objective as tests a rule can decide
 * (BAIP-001 §6.3), and the rules that decide them.
 *
 * <p>An exit criterion is a code, a prose {@code test} for a person, and a
 * {@code rule}: one kind from the closed set below, with its parameters. The
 * rule is decided against the decomposition map (BAIP-001 §5.2) and nothing
 * else, by counting: no model, no similarity, no judgement. A criterion whose
 * rule is not in the set is refused when the objective is drafted, with the
 * set named, so no objective is approved that the guard could not decide.
 *
 * <p>What counts as evidenced follows §5.2: a map element with no evidence is
 * EdrakQi's reading and counts for nothing. A component is evidenced when its
 * {@code evidence} is not empty; an experience when its {@code evidence} is not
 * empty or it carries a canonical {@code ref} (a proposal exists, which was
 * made with the expert's quotes).
 *
 * <p>A service is evidenced the same way, and so is a transaction pattern
 * (ADR-070): each sits in the map under its experience, the transactions
 * under the service they are transactions of ({@code services[].transactions}).
 *
 * <p>When the criterion's code is itself a rule kind and no rule is given, the
 * rule is that kind with its defaults, and the objective records the resolved
 * rule, so the person approving it sees exactly what will be decided.
 */
public final class ExitCriteria {

    public static final String COMPONENTS_NAMED = "components-named";
    public static final String EXPERIENCES_PER_COMPONENT = "experiences-per-component";
    public static final String SEAMS_LOCATED = "seams-located";
    public static final String UNKNOWNS_OWNED = "unknowns-owned";
    public static final String EXPERIENCES_NAMED = "experiences-named";
    public static final String PAINS_EVIDENCED = "pains-evidenced";
    public static final String FACETS_EVIDENCED = "facets-evidenced";
    public static final String SERVICES_NAMED = "services-named";
    public static final String TRANSACTIONS_PER_SERVICE = "transactions-per-service";

    /** One rule kind: what it decides, and its parameters with their defaults. */
    public record RuleKind(String kind, String decides, Map<String, Object> defaults) {
    }

    /** The closed set, in the order a decomposition usually meets them. */
    public static final List<RuleKind> KINDS = List.of(
            new RuleKind(COMPONENTS_NAMED,
                    "At least `min` evidenced components; with `requireBoundary` each states its boundary, with "
                            + "`requireOwner` each names its owner.",
                    ordered("min", 1, "requireBoundary", true, "requireOwner", true)),
            new RuleKind(EXPERIENCES_PER_COMPONENT,
                    "Every in-scope component (the objective's focus components, or else every evidenced component) "
                            + "has at least `min` evidenced experiences; with `withPain` each of those has a pain.",
                    ordered("min", 1, "withPain", true)),
            new RuleKind(SEAMS_LOCATED,
                    "At least `min` seams, and every seam is located: it names both ends and either carries evidence "
                            + "or is marked unknown with who could tell.",
                    ordered("min", 1)),
            new RuleKind(UNKNOWNS_OWNED,
                    "Every unknown on every experience names who could tell.",
                    ordered()),
            new RuleKind(EXPERIENCES_NAMED,
                    "At least `min` evidenced experiences across the map; with `withPain` each has a pain.",
                    ordered("min", 1, "withPain", false)),
            new RuleKind(PAINS_EVIDENCED,
                    "At least `min` distinct pains (PAIN- refs) on evidenced experiences.",
                    ordered("min", 1)),
            new RuleKind(FACETS_EVIDENCED,
                    "At least `min` evidenced experiences have every facet in `facets` (ECD-001 codes) marked evidenced.",
                    ordered("facets", List.of(), "min", 1)),
            new RuleKind(SERVICES_NAMED,
                    "At least `min` evidenced services across the evidenced experiences (ADR-070).",
                    ordered("min", 1)),
            new RuleKind(TRANSACTIONS_PER_SERVICE,
                    "Every evidenced service has at least `min` evidenced transaction patterns: who gives what to "
                            + "whom, when money moves, who carries the risk (ADR-070).",
                    ordered("min", 1)));

    private static final int MAX_CRITERIA = 20;
    private static final int MAX_MIN = 1000;

    private ExitCriteria() {
    }

    /** What deciding one criterion found. {@code verdict} is MET or UNMET; there is no third answer. */
    public record Verdict(String code, String test, Map<String, Object> rule, String verdict, String detail) {
        public boolean met() {
            return "MET".equals(verdict);
        }
    }

    /**
     * Checks and resolves a draft's criteria: every one has a code, a test and
     * a rule this class decides, with valid parameters, and codes are unique.
     * Returns them in stored form, {@code {code, test, rule}}, defaults filled.
     */
    public static List<Map<String, Object>> resolve(List<Map<String, Object>> criteria) {
        if (criteria == null || criteria.isEmpty()) {
            throw undecidable("An objective needs at least one exit criterion: without one, nothing says when it is met.");
        }
        if (criteria.size() > MAX_CRITERIA) {
            throw undecidable("An objective takes at most " + MAX_CRITERIA + " exit criteria; this one has " + criteria.size() + ".");
        }
        var out = new ArrayList<Map<String, Object>>();
        var codes = new LinkedHashSet<String>();
        for (var criterion : criteria) {
            var code = text(criterion.get("code"));
            var test = text(criterion.get("test"));
            if (code == null || !code.matches("[a-z0-9][a-z0-9-]{0,63}")) {
                throw undecidable("Every exit criterion has a code of lower-case letters, digits and hyphens; got '"
                        + criterion.get("code") + "'.");
            }
            if (!codes.add(code)) {
                throw undecidable("Exit criterion '" + code + "' appears twice.");
            }
            if (test == null) {
                throw undecidable("Exit criterion '" + code + "' has no test: the sentence a person reads to know what it asks.");
            }
            var rule = rule(code, criterion.get("rule"));
            var stored = new LinkedHashMap<String, Object>();
            stored.put("code", code);
            stored.put("test", test);
            stored.put("rule", rule);
            out.add(stored);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> rule(String code, Object given) {
        Map<String, Object> asked;
        if (given == null) {
            if (kind(code) == null) {
                throw undecidable("Exit criterion '" + code + "' has no rule, and its code is not a rule kind. "
                        + "Name one of: " + kindNames() + ".");
            }
            asked = Map.of("kind", code);
        } else if (given instanceof Map<?, ?> map) {
            asked = (Map<String, Object>) map;
        } else {
            throw undecidable("Exit criterion '" + code + "': rule must be an object {kind, ...parameters}.");
        }
        var kindName = text(asked.get("kind"));
        var kind = kind(kindName);
        if (kind == null) {
            throw undecidable("Exit criterion '" + code + "': no rule decides kind '" + kindName + "'. "
                    + "The kinds a rule can decide are: " + kindNames() + ".");
        }
        var resolved = new LinkedHashMap<String, Object>();
        resolved.put("kind", kind.kind());
        for (var key : asked.keySet()) {
            if (!key.equals("kind") && !kind.defaults().containsKey(key)) {
                throw undecidable("Exit criterion '" + code + "': rule " + kind.kind() + " takes no parameter '" + key
                        + "'. It takes: " + (kind.defaults().isEmpty() ? "none" : String.join(", ", kind.defaults().keySet())) + ".");
            }
        }
        for (var entry : kind.defaults().entrySet()) {
            var value = asked.getOrDefault(entry.getKey(), entry.getValue());
            resolved.put(entry.getKey(), parameter(code, kind.kind(), entry.getKey(), entry.getValue(), value));
        }
        if (FACETS_EVIDENCED.equals(kind.kind()) && ((List<?>) resolved.get("facets")).isEmpty()) {
            throw undecidable("Exit criterion '" + code + "': rule facets-evidenced needs at least one facet.");
        }
        return resolved;
    }

    private static Object parameter(String code, String kind, String name, Object template, Object value) {
        var where = "Exit criterion '" + code + "': rule " + kind + " parameter '" + name + "'";
        if (template instanceof Integer) {
            if (!(value instanceof Number number) || number.doubleValue() != Math.floor(number.doubleValue())
                    || number.intValue() < 0 || number.intValue() > MAX_MIN) {
                throw undecidable(where + " must be a whole number from 0 to " + MAX_MIN + "; got '" + value + "'.");
            }
            return number.intValue();
        }
        if (template instanceof Boolean) {
            if (!(value instanceof Boolean)) {
                throw undecidable(where + " must be true or false; got '" + value + "'.");
            }
            return value;
        }
        if (!(value instanceof List<?> list)) {
            throw undecidable(where + " must be a list of ECD-001 facet codes.");
        }
        var facets = new ArrayList<String>();
        for (var item : list) {
            var facet = text(item);
            if (facet == null || ExperienceFacets.byCode(facet) == null) {
                throw undecidable(where + ": '" + item + "' is not an ECD-001 facet code.");
            }
            facets.add(facet);
        }
        return List.copyOf(facets);
    }

    /**
     * Decides every criterion against a decomposition map.
     *
     * @param focusComponents the objective's {@code scope.components}; empty means every evidenced component
     * @param map             the decomposition map in its §5.2 shape; null or empty decides every criterion UNMET
     *                        except those that hold of nothing (unknowns-owned)
     */
    public static List<Verdict> evaluate(List<Map<String, Object>> criteria, List<String> focusComponents,
                                         Map<String, Object> map) {
        var view = new MapView(map == null ? Map.of() : map, focusComponents == null ? List.of() : focusComponents);
        var out = new ArrayList<Verdict>();
        for (var criterion : criteria) {
            @SuppressWarnings("unchecked")
            var rule = (Map<String, Object>) criterion.get("rule");
            out.add(decide(String.valueOf(criterion.get("code")), String.valueOf(criterion.get("test")), rule, view));
        }
        return out;
    }

    private static Verdict decide(String code, String test, Map<String, Object> rule, MapView map) {
        var kind = String.valueOf(rule.get("kind"));
        return switch (kind) {
            case COMPONENTS_NAMED -> {
                var min = integer(rule, "min");
                var boundary = bool(rule, "requireBoundary");
                var owner = bool(rule, "requireOwner");
                var named = new ArrayList<String>();
                var short_ = new ArrayList<String>();
                for (var c : map.components()) {
                    var key = keyOf(c);
                    if (!evidenced(c)) {
                        short_.add(key + " (no evidence: EdrakQi's reading)");
                    } else if (boundary && blank(c.get("boundary"))) {
                        short_.add(key + " (no boundary)");
                    } else if (owner && blank(c.get("owner"))) {
                        short_.add(key + " (no owner)");
                    } else {
                        named.add(key);
                    }
                }
                yield verdict(code, test, rule, named.size() >= min,
                        named.size() + " of " + min + " component(s) needed" + listed(named) + notCounted(short_));
            }
            case EXPERIENCES_PER_COMPONENT -> {
                var min = integer(rule, "min");
                var withPain = bool(rule, "withPain");
                var inScope = map.inScopeComponents();
                var lacking = new ArrayList<String>();
                for (var c : inScope) {
                    var n = experiences(c).stream().filter(ExitCriteria::evidenced)
                            .filter(e -> !withPain || !list(e.get("pains")).isEmpty()).count();
                    if (n < min) {
                        lacking.add(keyOf(c) + " has " + n);
                    }
                }
                if (inScope.isEmpty()) {
                    yield verdict(code, test, rule, false, "no in-scope component is in the map yet");
                }
                yield verdict(code, test, rule, lacking.isEmpty(), inScope.size() + " in-scope component(s); each needs "
                        + min + " evidenced experience(s)" + (withPain ? " with a pain" : "")
                        + (lacking.isEmpty() ? "; all do" : "; short: " + String.join(", ", lacking)));
            }
            case SEAMS_LOCATED -> {
                var min = integer(rule, "min");
                var seams = map.seams();
                var unlocated = new ArrayList<String>();
                for (var s : seams) {
                    var ends = !blank(s.get("from")) && !blank(s.get("to"));
                    var located = !list(s.get("evidence")).isEmpty()
                            || (Boolean.TRUE.equals(s.get("unknown")) && !blank(s.get("whoCouldTell")));
                    if (!ends || !located) {
                        unlocated.add(s.get("from") + "→" + s.get("to"));
                    }
                }
                yield verdict(code, test, rule, seams.size() >= min && unlocated.isEmpty(),
                        seams.size() + " seam(s), " + min + " needed"
                                + (unlocated.isEmpty() ? "" : "; not located: " + String.join(", ", unlocated)));
            }
            case UNKNOWNS_OWNED -> {
                var unowned = new ArrayList<String>();
                var total = 0;
                for (var c : map.components()) {
                    for (var e : experiences(c)) {
                        for (var u : list(e.get("unknowns"))) {
                            total++;
                            if (!(u instanceof Map<?, ?> unknown) || blank(unknown.get("whoCouldTell"))) {
                                unowned.add(keyOf(e) + ": " + (u instanceof Map<?, ?> m ? m.get("what") : u));
                            }
                        }
                    }
                }
                yield verdict(code, test, rule, unowned.isEmpty(), total + " unknown(s)"
                        + (unowned.isEmpty() ? (total == 0 ? "" : ", each names who could tell")
                        : "; naming nobody who could tell: " + String.join(", ", unowned)));
            }
            case EXPERIENCES_NAMED -> {
                var min = integer(rule, "min");
                var withPain = bool(rule, "withPain");
                var n = map.allExperiences().stream().filter(ExitCriteria::evidenced)
                        .filter(e -> !withPain || !list(e.get("pains")).isEmpty()).count();
                yield verdict(code, test, rule, n >= min, n + " of " + min + " evidenced experience(s) needed"
                        + (withPain ? " with a pain" : ""));
            }
            case PAINS_EVIDENCED -> {
                var min = integer(rule, "min");
                Set<String> pains = new LinkedHashSet<>();
                map.allExperiences().stream().filter(ExitCriteria::evidenced)
                        .forEach(e -> list(e.get("pains")).forEach(p -> pains.add(String.valueOf(p))));
                yield verdict(code, test, rule, pains.size() >= min,
                        pains.size() + " of " + min + " distinct pain(s) needed" + listed(List.copyOf(pains)));
            }
            case FACETS_EVIDENCED -> {
                var min = integer(rule, "min");
                var facets = list(rule.get("facets")).stream().map(String::valueOf).toList();
                var n = map.allExperiences().stream().filter(ExitCriteria::evidenced).filter(e -> {
                    var marked = e.get("facets") instanceof Map<?, ?> m ? m : Map.of();
                    return facets.stream().allMatch(f -> "evidenced".equals(marked.get(f)));
                }).count();
                yield verdict(code, test, rule, n >= min, n + " of " + min + " experience(s) needed with "
                        + String.join(", ", facets) + " evidenced");
            }
            case SERVICES_NAMED -> {
                var min = integer(rule, "min");
                var named = map.services().stream().filter(ExitCriteria::evidenced).map(ExitCriteria::keyOf).toList();
                yield verdict(code, test, rule, named.size() >= min,
                        named.size() + " of " + min + " evidenced service(s) needed" + listed(named));
            }
            case TRANSACTIONS_PER_SERVICE -> {
                var min = integer(rule, "min");
                var services = map.services().stream().filter(ExitCriteria::evidenced).toList();
                if (services.isEmpty()) {
                    yield verdict(code, test, rule, false, "no service is in the map yet, in the expert's words");
                }
                var lacking = new ArrayList<String>();
                for (var s : services) {
                    var n = maps(s.get("transactions")).stream().filter(ExitCriteria::evidenced).count();
                    if (n < min) {
                        lacking.add(keyOf(s) + " has " + n);
                    }
                }
                yield verdict(code, test, rule, lacking.isEmpty(), services.size() + " evidenced service(s); each needs "
                        + min + " evidenced transaction pattern(s)"
                        + (lacking.isEmpty() ? "; all do" : "; short: " + String.join(", ", lacking)));
            }
            default -> verdict(code, test, rule, false, "no rule decides kind '" + kind + "'");
        };
    }

    private static Verdict verdict(String code, String test, Map<String, Object> rule, boolean met, String detail) {
        return new Verdict(code, test, rule, met ? "MET" : "UNMET", detail);
    }

    /** The map, read defensively: anything malformed is simply not there. */
    private record MapView(Map<String, Object> map, List<String> focus) {
        List<Map<String, Object>> components() {
            return maps(map.get("components"));
        }

        List<Map<String, Object>> seams() {
            return maps(map.get("seams"));
        }

        List<Map<String, Object>> inScopeComponents() {
            if (!focus.isEmpty()) {
                return components().stream().filter(c -> focus.contains(keyOf(c))).toList();
            }
            return components().stream().filter(ExitCriteria::evidenced).toList();
        }

        List<Map<String, Object>> allExperiences() {
            return components().stream().flatMap(c -> experiences(c).stream()).toList();
        }

        /** The services of the evidenced experiences: a service of EdrakQi's reading alone counts for nothing. */
        List<Map<String, Object>> services() {
            return allExperiences().stream().filter(ExitCriteria::evidenced)
                    .flatMap(e -> maps(e.get("services")).stream()).toList();
        }
    }

    private static List<Map<String, Object>> experiences(Map<String, Object> component) {
        return maps(component.get("experiences"));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> maps(Object value) {
        if (!(value instanceof List<?> list)) {
            return List.of();
        }
        return list.stream().filter(Map.class::isInstance).map(x -> (Map<String, Object>) x).toList();
    }

    private static List<?> list(Object value) {
        return value instanceof List<?> l ? l : List.of();
    }

    private static boolean evidenced(Map<String, Object> element) {
        return !list(element.get("evidence")).isEmpty() || !blank(element.get("ref"));
    }

    private static String keyOf(Map<String, Object> element) {
        var key = element.get("key");
        return key == null ? String.valueOf(element.get("name")) : String.valueOf(key);
    }

    private static boolean blank(Object value) {
        return value == null || String.valueOf(value).isBlank();
    }

    private static int integer(Map<String, Object> rule, String name) {
        return ((Number) rule.get(name)).intValue();
    }

    private static boolean bool(Map<String, Object> rule, String name) {
        return Boolean.TRUE.equals(rule.get(name));
    }

    private static String listed(List<String> keys) {
        return keys.isEmpty() ? "" : ": " + String.join(", ", keys);
    }

    private static String notCounted(List<String> keys) {
        return keys.isEmpty() ? "" : "; not counted: " + String.join(", ", keys);
    }

    private static String text(Object value) {
        return value == null || String.valueOf(value).isBlank() ? null : String.valueOf(value).trim();
    }

    static RuleKind kind(String name) {
        return KINDS.stream().filter(k -> k.kind().equals(name)).findFirst().orElse(null);
    }

    private static String kindNames() {
        return String.join(", ", KINDS.stream().map(RuleKind::kind).toList());
    }

    private static Map<String, Object> ordered(Object... pairs) {
        var out = new LinkedHashMap<String, Object>();
        for (var i = 0; i < pairs.length; i += 2) {
            out.put((String) pairs[i], pairs[i + 1]);
        }
        return java.util.Collections.unmodifiableMap(out);
    }

    private static RefusedException undecidable(String reason) {
        return new RefusedException("EXIT_CRITERION_NOT_DECIDABLE", 422, reason,
                "Write each exit criterion as {code, test, rule: {kind, ...}} with a kind from GET /api/v1/objectives/exit-rules.");
    }
}
