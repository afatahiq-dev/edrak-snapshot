package com.isc.edrak.directed;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The decomposition map (BAIP-001 §5): domain → components → experiences, with
 * pains, outcomes, journeys, capabilities, what must be true and unknowns. It
 * is working memory (ADR-033), not canonical truth.
 *
 * <p>A component is a canonical object since D-2 (Architecture, 14 October
 * 2026; ADR-059), and the map is where it is first seen. While the expert
 * speaks, a component is only here: EdrakQi's reading, then revealed by the
 * expert's words. Once something said in it is put on the record with the
 * expert's agreement, EdrakQi proposes the component ({@code COMP-…}) and the
 * map carries that ref and its standing ({@link #componentRecorded}), as it
 * carries an experience's {@code EXP-} ref. The map itself stays working
 * memory: it is sealed with the transcript, never confirmed.
 *
 * <p>Every change is a JSON Patch operation, applied to the map as it is
 * recorded, so the operations collected here are exactly the {@code map} event
 * an agent receives (§9.2). Every element carries evidence: the expert's turn
 * ({@code SES-…#turnRef}) or a record identifier. An element with no evidence
 * is {@code READING}, EdrakQi's reading, and is never proposed and never counts
 * for an exit criterion (§5.2).
 *
 * <p>The deterministic agenda (PR-B) records only what it can know without a
 * model: that the expert spoke to a step of a component, in their own words,
 * at a turn. A pain is carried as the reference of the turn that holds it in
 * the expert's words until a {@code PAIN-} proposal exists for it. Naming
 * experiences, boundaries, owners and seams needs the composer (PR-C), which
 * writes through the same operations.
 *
 * <p>ADR-069 and ADR-070: an experience carries the services it offers
 * ({@code services}), and each service the transaction patterns it is made
 * of ({@code services[].transactions}): who gives what to whom, when the money
 * moves, who carries the risk. Both are shaped as the experience is: a key,
 * the canonical ref once proposed ({@code SVC-}, {@code TXP-}), a name, a
 * state and the evidence. A map written before them has no {@code services}
 * on its experiences; the first service adds the list.
 */
public final class DecompositionMap {

    public static final String STATE_READING = "READING";
    public static final String STATE_REVEALED = "REVEALED";

    private final Map<String, Object> map;
    private final List<Map<String, Object>> operations = new ArrayList<>();

    /** Wraps a map already deep-copied by the caller; every change mutates it. */
    public DecompositionMap(Map<String, Object> map) {
        this.map = map;
    }

    /** A new map for an objective (§5.2's shape). */
    public static Map<String, Object> empty(String objective, String domain) {
        var out = new LinkedHashMap<String, Object>();
        out.put("objective", objective);
        out.put("domain", domain);
        out.put("components", new ArrayList<>());
        out.put("seams", new ArrayList<>());
        out.put("parked", new ArrayList<>());
        out.put("coverage", coverageOf(List.of(), 0));
        out.put("suggestionsNotYetPutToTheExpert", new ArrayList<>());
        return out;
    }

    public Map<String, Object> map() {
        return map;
    }

    public List<Map<String, Object>> operations() {
        return List.copyOf(operations);
    }

    public boolean changed() {
        return !operations.isEmpty();
    }

    /** Applies one operation from outside the agenda: PR-C's composer, through the same path. */
    public void apply(Map<String, Object> operation) {
        // Two copies: the one applied becomes part of the map and is changed by
        // later operations; the one kept must stay what was sent.
        JsonPatch.apply(map, List.of(JsonPatch.copy(operation)));
        operations.add(JsonPatch.copy(operation));
    }

    private void record(Map<String, Object> operation) {
        apply(operation);
    }

    public void setObjective(String objective) {
        if (!objective.equals(map.get("objective"))) {
            record(JsonPatch.op(map.containsKey("objective") ? "replace" : "add", "/objective", objective));
        }
    }

    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> components() {
        return map.get("components") instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
    }

    /**
     * A component named by the objective's scope and not yet in the map is added
     * as EdrakQi's reading: a place to ask about, with no evidence until the
     * expert speaks to it.
     */
    public void ensureComponentsNamed(List<String> names) {
        for (var name : names) {
            var known = components().stream().anyMatch(c -> name.equalsIgnoreCase(String.valueOf(c.get("name"))));
            if (known) {
                continue;
            }
            var component = new LinkedHashMap<String, Object>();
            component.put("key", "c" + (components().size() + 1));
            component.put("ref", null);
            component.put("name", name);
            component.put("boundary", null);
            component.put("owner", null);
            component.put("people", new ArrayList<>());
            component.put("evidence", new ArrayList<>());
            component.put("state", STATE_READING);
            component.put("experiences", new ArrayList<>());
            record(JsonPatch.add("/components/-", component));
        }
    }

    /** The expert spoke to this component: their turn is its evidence, and it is revealed. */
    public void evidenceComponent(int component, String evidence) {
        var c = components().get(component);
        if (!list(c.get("evidence")).contains(evidence)) {
            record(JsonPatch.add("/components/" + component + "/evidence/-", evidence));
        }
        if (STATE_READING.equals(c.get("state"))) {
            record(JsonPatch.replace("/components/" + component + "/state", STATE_REVEALED));
        }
    }

    /**
     * The experience the agenda is asking about in this component, created on
     * the expert's first words about a pain in it. Returns its index.
     */
    public int experienceFor(int component, String evidence) {
        var experiences = experiences(component);
        if (!experiences.isEmpty()) {
            return experiences.size() - 1;
        }
        var e = new LinkedHashMap<String, Object>();
        e.put("key", "e" + (allExperiences() + 1));
        e.put("ref", null);
        e.put("version", null);
        e.put("name", null);
        e.put("state", STATE_REVEALED);
        e.put("evidence", new ArrayList<>(List.of(evidence)));
        e.put("pains", new ArrayList<>());
        e.put("outcome", new ArrayList<>());
        e.put("journey", new ArrayList<>());
        e.put("services", new ArrayList<>());
        e.put("capabilities", new ArrayList<>());
        e.put("mustBeTrue", new ArrayList<>());
        e.put("unknowns", new ArrayList<>());
        e.put("unknownsInTheirWords", new ArrayList<>());
        e.put("facets", new LinkedHashMap<>());
        record(JsonPatch.add("/components/" + component + "/experiences/-", e));
        return experiences(component).size() - 1;
    }

    /** Adds the turn to one field of an experience, its evidence, and marks the facet evidenced. */
    public void evidenceExperience(int component, int experience, String field, Object value, String facet,
                                   String evidence) {
        var base = "/components/" + component + "/experiences/" + experience;
        var e = experiences(component).get(experience);
        if (field != null && !list(e.get(field)).contains(value)) {
            record(JsonPatch.add(base + "/" + field + "/-", value));
        }
        if (!list(e.get("evidence")).contains(evidence)) {
            record(JsonPatch.add(base + "/evidence/-", evidence));
        }
        if (facet != null) {
            var facets = e.get("facets") instanceof Map<?, ?> f ? f : Map.of();
            if (!"evidenced".equals(facets.get(facet))) {
                record(JsonPatch.add(base + "/facets/" + facet, "evidenced"));
            }
        }
    }

    /** Valuable but out of scope (§7.3 PARK): noted on the map for another session, never followed. */
    public void park(String term, String evidence) {
        if (!map.containsKey("parked")) {
            record(JsonPatch.add("/parked", new ArrayList<>()));
        }
        var item = new LinkedHashMap<String, Object>();
        item.put("about", term);
        item.put("evidence", List.of(evidence));
        record(JsonPatch.add("/parked/-", item));
    }

    /** Recomputes the coverage block from the map; a patch only when it changed. */
    public void refreshCoverage(int componentsTarget) {
        var coverage = coverageOf(components(), componentsTarget);
        if (!coverage.equals(map.get("coverage"))) {
            record(JsonPatch.op(map.containsKey("coverage") ? "replace" : "add", "/coverage", coverage));
        }
    }

    /** The names a scope check matches the expert's words against (§8.3: the map's names). */
    public List<String> names() {
        var out = new ArrayList<String>();
        for (var c : components()) {
            if (c.get("name") != null) {
                out.add(String.valueOf(c.get("name")));
            }
            for (var e : list(c.get("experiences"))) {
                if (e instanceof Map<?, ?> m && m.get("name") != null) {
                    out.add(String.valueOf(m.get("name")));
                }
                if (e instanceof Map<?, ?> m) {
                    for (var sv : list(m.get("services"))) {
                        if (sv instanceof Map<?, ?> service && service.get("name") != null) {
                            out.add(String.valueOf(service.get("name")));
                        }
                    }
                }
            }
        }
        return out;
    }

    /**
     * The records the map names, which a GROUND or CONTRAST may put to the
     * expert (ADR-056): components' and experiences' canonical refs, pains held
     * as {@code PAIN-} refs, and what EdrakQi proposed on the record in these
     * sessions. Each with the standing the map holds for it; a ref the map
     * holds no standing for is {@code PROPOSED}, never more.
     */
    public List<Map<String, Object>> grounding() {
        var out = new LinkedHashMap<String, Map<String, Object>>();
        for (var c : components()) {
            add(out, c.get("ref"), c.get("standing") != null ? c.get("standing") : c.get("state"), c.get("name"));
            for (var e : list(c.get("experiences"))) {
                if (e instanceof Map<?, ?> m) {
                    add(out, m.get("ref"), m.get("standing") != null ? m.get("standing") : m.get("state"), m.get("name"));
                    for (var p : list(m.get("pains"))) {
                        if (p instanceof String s && s.startsWith("PAIN-")) {
                            add(out, s, null, "a pain of " + (m.get("name") == null ? c.get("name") : m.get("name")));
                        }
                    }
                    for (var sv : list(m.get("services"))) {
                        if (sv instanceof Map<?, ?> service) {
                            add(out, service.get("ref"), service.get("standing"), service.get("name"));
                            for (var x : list(service.get("transactions"))) {
                                if (x instanceof Map<?, ?> t) {
                                    add(out, t.get("ref"), t.get("standing"), t.get("name"));
                                }
                            }
                        }
                    }
                }
            }
        }
        for (var r : list(map.get("recorded"))) {
            if (r instanceof Map<?, ?> m) {
                add(out, m.get("ref"), m.get("standing"), m.get("title"));
            }
        }
        return List.copyOf(out.values());
    }

    private static void add(Map<String, Map<String, Object>> out, Object ref, Object standing, Object what) {
        if (!(ref instanceof String r) || r.isBlank() || out.containsKey(r) || !r.matches("[A-Z]{2,5}-[0-9A-Za-z-]+")) {
            return;
        }
        var s = standing == null ? "PROPOSED" : String.valueOf(standing).toUpperCase();
        if (!s.equals("CONFIRMED") && !s.equals("PROPOSED") && !s.equals("DISPUTED") && !s.equals("DEPRECATED")) {
            s = "PROPOSED";
        }
        var entry = new LinkedHashMap<String, Object>();
        entry.put("ref", r);
        entry.put("standing", s);
        entry.put("what", what == null ? "" : String.valueOf(what));
        out.put(r, entry);
    }

    /** The index of the component with this key, or -1. */
    public int componentIndex(Object key) {
        var all = components();
        for (var i = 0; i < all.size(); i++) {
            if (java.util.Objects.equals(all.get(i).get("key"), key)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * REVEAL's reading, put on the component as a proposal for the expert to
     * correct (§12.3: "EdrakQi's reveal, before the expert agrees: nothing; the
     * map only"). It carries no evidence and counts for no exit criterion.
     */
    public void proposeReveal(int component, Map<String, Object> reveal, String directive) {
        var reading = new LinkedHashMap<String, Object>();
        if (reveal.get("boundary") != null) {
            reading.put("boundary", reveal.get("boundary"));
        }
        if (reveal.get("experience") != null) {
            reading.put("experience", reveal.get("experience"));
        }
        if (reveal.get("transaction") != null) {
            reading.put("transaction", reveal.get("transaction"));
        }
        reading.put("state", STATE_READING);
        reading.put("directive", directive);
        reading.put("evidence", new ArrayList<>());
        record(JsonPatch.op("add", "/components/" + component + "/reveal", reading));
    }

    /**
     * The expert answered a REVEAL. Agreed, the reading becomes theirs: the
     * boundary and the experience's name are set, with the agreeing turn as
     * their evidence. Either way the proposal is taken off the map.
     */
    @SuppressWarnings("unchecked")
    public boolean settleReveal(int component, boolean agreed, String evidence) {
        var c = components().get(component);
        if (!(c.get("reveal") instanceof Map<?, ?> raw)) {
            return false;
        }
        var reading = (Map<String, Object>) raw;
        var base = "/components/" + component;
        if (agreed) {
            if (reading.get("boundary") instanceof String b && !b.isBlank()) {
                record(JsonPatch.op("add", base + "/boundary", b));
            }
            evidenceComponent(component, evidence);
            if (reading.get("experience") instanceof Map<?, ?> e && e.get("name") instanceof String name && !name.isBlank()) {
                var index = experienceFor(component, evidence);
                var ex = experiences(component).get(index);
                if (ex.get("name") == null) {
                    record(JsonPatch.op("add", base + "/experiences/" + index + "/name", name));
                }
                if (e.get("steps") instanceof List<?> steps && !steps.isEmpty() && ex.get("steps") == null) {
                    record(JsonPatch.op("add", base + "/experiences/" + index + "/steps", new ArrayList<>(steps)));
                }
                if (!list(ex.get("evidence")).contains(evidence)) {
                    record(JsonPatch.add(base + "/experiences/" + index + "/evidence/-", evidence));
                }
                if (e.get("services") instanceof List<?> named) {
                    for (var n : named) {
                        if (n instanceof String serviceName && !serviceName.isBlank()) {
                            serviceNamed(component, index, serviceName, evidence);
                        }
                    }
                }
            }
            if (reading.get("transaction") instanceof Map<?, ?> x && x.get("name") instanceof String name
                    && !name.isBlank()) {
                var index = experienceFor(component, evidence);
                var service = x.get("service") instanceof String sn && !sn.isBlank()
                        ? serviceNamed(component, index, sn, evidence) : serviceFor(component, index, evidence);
                var t = transactionFor(component, index, service, evidence);
                var at = "/components/" + component + "/experiences/" + index + "/services/" + service
                        + "/transactions/" + t;
                var held = transactions(component, index, service).get(t);
                if (held.get("name") == null) {
                    record(JsonPatch.replace(at + "/name", name));
                }
                if (x.get("steps") instanceof List<?> steps && !steps.isEmpty() && held.get("steps") == null) {
                    record(JsonPatch.op("add", at + "/steps", new ArrayList<>(steps)));
                }
            }
        }
        record(JsonPatch.op("remove", base + "/reveal", null));
        return true;
    }

    /**
     * The service the agenda is asking about in this experience (ADR-070): its last service, created on the
     * expert's first words about one, with their turn as its evidence. Returns its index.
     */
    public int serviceFor(int component, int experience, String evidence) {
        var services = services(component, experience);
        if (!services.isEmpty()) {
            evidenceService(component, experience, services.size() - 1, evidence);
            return services.size() - 1;
        }
        return addService(component, experience, null, evidence);
    }

    /** The service of this name in the experience, found by name or added with the turn as its evidence. */
    public int serviceNamed(int component, int experience, String name, String evidence) {
        var services = services(component, experience);
        for (var i = 0; i < services.size(); i++) {
            if (name.equalsIgnoreCase(String.valueOf(services.get(i).get("name")))) {
                evidenceService(component, experience, i, evidence);
                return i;
            }
        }
        // The service the agenda opened in the expert's words, not yet named, takes the name.
        if (!services.isEmpty() && services.getLast().get("name") == null && services.getLast().get("ref") == null) {
            var last = services.size() - 1;
            record(JsonPatch.replace(serviceBase(component, experience, last) + "/name", name));
            evidenceService(component, experience, last, evidence);
            return last;
        }
        return addService(component, experience, name, evidence);
    }

    private int addService(int component, int experience, String name, String evidence) {
        var base = "/components/" + component + "/experiences/" + experience;
        if (!(experiences(component).get(experience).get("services") instanceof List<?>)) {
            record(JsonPatch.add(base + "/services", new ArrayList<>()));
        }
        var service = new LinkedHashMap<String, Object>();
        service.put("key", "s" + (allServices() + 1));
        service.put("ref", null);
        service.put("version", null);
        service.put("name", name);
        service.put("state", STATE_REVEALED);
        service.put("evidence", new ArrayList<>(List.of(evidence)));
        service.put("transactions", new ArrayList<>());
        record(JsonPatch.add(base + "/services/-", service));
        return services(component, experience).size() - 1;
    }

    private void evidenceService(int component, int experience, int service, String evidence) {
        var s = services(component, experience).get(service);
        if (!list(s.get("evidence")).contains(evidence)) {
            record(JsonPatch.add(serviceBase(component, experience, service) + "/evidence/-", evidence));
        }
    }

    /**
     * The transaction pattern the agenda is asking about in this service (ADR-070): its last one, created on the
     * expert's first words about who gives what to whom, with their turn as its evidence. Returns its index.
     */
    public int transactionFor(int component, int experience, int service, String evidence) {
        var base = serviceBase(component, experience, service);
        var all = transactions(component, experience, service);
        if (!all.isEmpty()) {
            var last = all.size() - 1;
            if (!list(all.get(last).get("evidence")).contains(evidence)) {
                record(JsonPatch.add(base + "/transactions/" + last + "/evidence/-", evidence));
            }
            return last;
        }
        if (!(services(component, experience).get(service).get("transactions") instanceof List<?>)) {
            record(JsonPatch.add(base + "/transactions", new ArrayList<>()));
        }
        var t = new LinkedHashMap<String, Object>();
        t.put("key", "x" + (allTransactions() + 1));
        t.put("ref", null);
        t.put("version", null);
        t.put("name", null);
        t.put("state", STATE_REVEALED);
        t.put("evidence", new ArrayList<>(List.of(evidence)));
        record(JsonPatch.add(base + "/transactions/-", t));
        return transactions(component, experience, service).size() - 1;
    }

    /**
     * A service the expert agreed to record was proposed on the record (ADR-070): the agenda's service in the
     * experience gains its {@code SVC-} ref, version and PROPOSED standing, and its name when it had none. A
     * service already holding another ref is left as it is and the proposed one is added beside it.
     */
    public void serviceRecorded(int component, int experience, String ref, long version, String name,
                                String evidence) {
        var services = services(component, experience);
        int index;
        if (!services.isEmpty() && (services.getLast().get("ref") == null || ref.equals(services.getLast().get("ref")))) {
            index = services.size() - 1;
            evidenceService(component, experience, index, evidence);
        } else {
            index = addService(component, experience, name, evidence);
        }
        stamp(serviceBase(component, experience, index), services(component, experience).get(index), ref, version,
                name);
    }

    /**
     * A transaction pattern the expert agreed to record was proposed on the record (ADR-070): the agenda's
     * transaction in the service in focus gains its {@code TXP-} ref, version and PROPOSED standing.
     */
    public void transactionRecorded(int component, int experience, String ref, long version, String name,
                                    String evidence) {
        var service = serviceFor(component, experience, evidence);
        var all = transactions(component, experience, service);
        var base = serviceBase(component, experience, service) + "/transactions/";
        int index;
        if (!all.isEmpty() && (all.getLast().get("ref") == null || ref.equals(all.getLast().get("ref")))) {
            index = all.size() - 1;
            if (!list(all.get(index).get("evidence")).contains(evidence)) {
                record(JsonPatch.add(base + index + "/evidence/-", evidence));
            }
        } else {
            var t = new LinkedHashMap<String, Object>();
            t.put("key", "x" + (allTransactions() + 1));
            t.put("ref", null);
            t.put("version", null);
            t.put("name", name);
            t.put("state", STATE_REVEALED);
            t.put("evidence", new ArrayList<>(List.of(evidence)));
            record(JsonPatch.add(base + "-", t));
            index = transactions(component, experience, service).size() - 1;
        }
        stamp(base + index, transactions(component, experience, service).get(index), ref, version, name);
    }

    private void stamp(String base, Map<String, Object> element, String ref, long version, String name) {
        record(JsonPatch.op(element.containsKey("ref") ? "replace" : "add", base + "/ref", ref));
        record(JsonPatch.op(element.containsKey("version") ? "replace" : "add", base + "/version", version));
        record(JsonPatch.op(element.containsKey("standing") ? "replace" : "add", base + "/standing", "PROPOSED"));
        if (element.get("name") == null && name != null) {
            record(JsonPatch.op(element.containsKey("name") ? "replace" : "add", base + "/name", name));
        }
    }

    /** The {@code SVC-} ref of the agenda's service in this experience, or null when it has none on the record. */
    public String serviceRefInFocus(int component, int experience) {
        if (component < 0 || component >= components().size() || experience < 0
                || experience >= experiences(component).size()) {
            return null;
        }
        var services = services(component, experience);
        for (var i = services.size() - 1; i >= 0; i--) {
            if (services.get(i).get("ref") instanceof String r && r.startsWith("SVC-")) {
                return r;
            }
        }
        return null;
    }

    /** The index of the agenda's experience in this component: its last, or -1 when it has none. */
    public int lastExperience(int component) {
        return component < 0 || component >= components().size() ? -1 : experiences(component).size() - 1;
    }

    private static String serviceBase(int component, int experience, int service) {
        return "/components/" + component + "/experiences/" + experience + "/services/" + service;
    }

    /** What EdrakQi proposed on the record after the expert agreed (§12.2): the ref, with the turns it rests on. */
    public void recorded(Map<String, Object> entry) {
        if (!map.containsKey("recorded")) {
            record(JsonPatch.add("/recorded", new ArrayList<>()));
        }
        record(JsonPatch.add("/recorded/-", new LinkedHashMap<>(entry)));
    }

    /**
     * An experience the expert agreed to record was proposed on the record (ADR-057): the map's experience
     * gains its canonical ref, its version and PROPOSED standing, and its name when it had none. Returns the
     * experience's index in the component.
     */
    public int experienceRecorded(int component, String ref, long version, String name, String evidence) {
        return experienceRecordedAt(component, experienceFor(component, evidence), ref, version, name, evidence);
    }

    /**
     * The same, for one experience by its index (ADR-060): an offer EdrakQi made before close names the
     * experience it is about, which need not be the last one in its component. An index the component does
     * not hold falls back to the agenda's experience.
     */
    public int experienceRecordedAt(int component, int index, String ref, long version, String name,
                                    String evidence) {
        if (index < 0 || index >= experiences(component).size()) {
            index = experienceFor(component, evidence);
        }
        var base = "/components/" + component + "/experiences/" + index;
        var e = experiences(component).get(index);
        record(JsonPatch.op(e.containsKey("ref") ? "replace" : "add", base + "/ref", ref));
        record(JsonPatch.op(e.containsKey("version") ? "replace" : "add", base + "/version", version));
        record(JsonPatch.op(e.containsKey("standing") ? "replace" : "add", base + "/standing", "PROPOSED"));
        if (e.get("name") == null && name != null) {
            record(JsonPatch.op(e.containsKey("name") ? "replace" : "add", base + "/name", name));
        }
        if (!list(e.get("evidence")).contains(evidence)) {
            record(JsonPatch.add(base + "/evidence/-", evidence));
        }
        return index;
    }

    /**
     * An experience the expert evidenced in this session that is not on the record yet (ADR-060): no
     * {@code EXP-} ref, and a pain in the expert's words at a turn of this session. The turns are the
     * session's own turnRefs, so their words can be quoted and resolve when the session is sealed.
     */
    public record Unrecorded(int component, int experience, String componentKey, String componentName,
                             String experienceKey, String name, List<String> painTurns, List<String> outcomeTurns) {

        /** Whether the expert's words hold both the pain and the outcome: what an experience on the record needs. */
        public boolean offerable() {
            return !painTurns.isEmpty() && !outcomeTurns.isEmpty();
        }
    }

    /** The experiences of this map the expert evidenced in {@code sessionPublicId} and nobody has put on the record. */
    public List<Unrecorded> unrecorded(String sessionPublicId) {
        var prefix = sessionPublicId + "#";
        var out = new ArrayList<Unrecorded>();
        var all = components();
        for (var ci = 0; ci < all.size(); ci++) {
            var c = all.get(ci);
            var experiences = experiences(ci);
            for (var ei = 0; ei < experiences.size(); ei++) {
                var e = experiences.get(ei);
                if (e.get("ref") instanceof String r && r.startsWith("EXP-")) {
                    continue;
                }
                var pains = turnsOf(e.get("pains"), prefix);
                if (pains.isEmpty()) {
                    continue;
                }
                out.add(new Unrecorded(ci, ei, c.get("key") == null ? null : String.valueOf(c.get("key")),
                        c.get("name") == null ? null : String.valueOf(c.get("name")),
                        e.get("key") == null ? null : String.valueOf(e.get("key")),
                        e.get("name") instanceof String n && !n.isBlank() ? n : null, pains,
                        turnsOf(e.get("outcome"), prefix)));
            }
        }
        return List.copyOf(out);
    }

    /** A service or a transaction pattern the expert evidenced in this session that is not on the record (ADR-070). */
    public record UnrecordedPart(String kind, String key, String experienceKey, String name, List<String> turns) {
    }

    /**
     * The services ({@code SERVICE}) and transaction patterns ({@code TRANSACTION_PATTERN}) of this map with the
     * expert's words at a turn of {@code sessionPublicId} and no canonical ref yet, in map order.
     */
    public List<UnrecordedPart> unrecordedServices(String sessionPublicId) {
        var prefix = sessionPublicId + "#";
        var out = new ArrayList<UnrecordedPart>();
        for (var c = 0; c < components().size(); c++) {
            for (var e = 0; e < experiences(c).size(); e++) {
                var experienceKey = experiences(c).get(e).get("key") == null ? null
                        : String.valueOf(experiences(c).get(e).get("key"));
                for (var s = 0; s < services(c, e).size(); s++) {
                    var service = services(c, e).get(s);
                    part(out, "SERVICE", service, experienceKey, prefix);
                    for (var t : transactions(c, e, s)) {
                        part(out, "TRANSACTION_PATTERN", t, experienceKey, prefix);
                    }
                }
            }
        }
        return List.copyOf(out);
    }

    private static void part(List<UnrecordedPart> out, String kind, Map<String, Object> element, String experienceKey,
                             String prefix) {
        if (element.get("ref") instanceof String r && !r.isBlank()) {
            return;
        }
        var turns = turnsOf(element.get("evidence"), prefix);
        if (!turns.isEmpty()) {
            out.add(new UnrecordedPart(kind, String.valueOf(element.get("key")), experienceKey,
                    element.get("name") instanceof String n && !n.isBlank() ? n : null, turns));
        }
    }

    private static List<String> turnsOf(Object evidence, String prefix) {
        return list(evidence).stream().map(String::valueOf).filter(x -> x.startsWith(prefix))
                .map(x -> x.substring(prefix.length())).filter(x -> !x.isBlank()).distinct().toList();
    }

    /**
     * The component was put on the record (D-2; ADR-059): the map's component
     * gains its canonical ref, the version and its standing. Patches only what
     * changed, so a component found again in a later session adds nothing.
     */
    public void componentRecorded(int component, String ref, long version, String standing) {
        var base = "/components/" + component;
        var c = components().get(component);
        if (!ref.equals(c.get("ref"))) {
            record(JsonPatch.op(c.containsKey("ref") ? "replace" : "add", base + "/ref", ref));
        }
        if (!Long.valueOf(version).equals(c.get("version") instanceof Number n ? n.longValue() : null)) {
            record(JsonPatch.op(c.containsKey("version") ? "replace" : "add", base + "/version", version));
        }
        if (!standing.equals(c.get("standing"))) {
            record(JsonPatch.op(c.containsKey("standing") ? "replace" : "add", base + "/standing", standing));
        }
    }

    /** The canonical component refs the map holds ({@code COMP-…}), in map order, each once. */
    public List<String> componentRefs() {
        var out = new java.util.LinkedHashSet<String>();
        for (var c : components()) {
            if (c.get("ref") instanceof String r && r.startsWith("COMP-")) {
                out.add(r);
            }
        }
        return List.copyOf(out);
    }

    /** The canonical experience refs the map holds ({@code EXP-…}), in map order, each once. */
    public List<String> experienceRefs() {
        var out = new java.util.LinkedHashSet<String>();
        for (var c : components()) {
            for (var e : list(c.get("experiences"))) {
                if (e instanceof Map<?, ?> m && m.get("ref") instanceof String r && r.startsWith("EXP-")) {
                    out.add(r);
                }
            }
        }
        return List.copyOf(out);
    }

    /** The outside suggestions not yet put to the expert (§5.2: the only place a Helix suggestion may appear). */
    public List<String> suggestionsNotYetPut() {
        return list(map.get("suggestionsNotYetPutToTheExpert")).stream().map(String::valueOf).toList();
    }

    /** Whether this suggestion was already put to the expert in these sessions. */
    public boolean suggestionPut(String enr) {
        return list(map.get("suggestionsPut")).stream()
                .anyMatch(x -> x instanceof Map<?, ?> m && enr.equals(m.get("ref")));
    }

    /** A Helix suggestion landed in the session's pool (§13): listed, never evidence, until it is put to the expert. */
    public boolean addSuggestion(String enr) {
        if (suggestionsNotYetPut().contains(enr) || suggestionPut(enr)) {
            return false;
        }
        if (!map.containsKey("suggestionsNotYetPutToTheExpert")) {
            record(JsonPatch.add("/suggestionsNotYetPutToTheExpert", new ArrayList<>()));
        }
        record(JsonPatch.add("/suggestionsNotYetPutToTheExpert/-", enr));
        return true;
    }

    /**
     * The expert answered a PUT_SUGGESTION (§12.3): the suggestion leaves the pool and is listed as put, with
     * the expert's answering turn and how they answered. The answer is the evidence; the suggestion never is.
     */
    public void suggestionAnswered(String enr, String directive, String evidence, String answer) {
        var pool = suggestionsNotYetPut();
        var at = pool.indexOf(enr);
        if (at >= 0) {
            record(JsonPatch.op("remove", "/suggestionsNotYetPutToTheExpert/" + at, null));
        }
        if (!map.containsKey("suggestionsPut")) {
            record(JsonPatch.add("/suggestionsPut", new ArrayList<>()));
        }
        var entry = new LinkedHashMap<String, Object>();
        entry.put("ref", enr);
        entry.put("directive", directive);
        entry.put("answer", answer);
        entry.put("evidence", new ArrayList<>(List.of(evidence)));
        record(JsonPatch.add("/suggestionsPut/-", entry));
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> experiences(int component) {
        var c = components().get(component);
        return c.get("experiences") instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> services(int component, int experience) {
        var e = experiences(component).get(experience);
        return e.get("services") instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> transactions(int component, int experience, int service) {
        var s = services(component, experience).get(service);
        return s.get("transactions") instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
    }

    private int allServices() {
        var n = 0;
        for (var c = 0; c < components().size(); c++) {
            for (var e = 0; e < experiences(c).size(); e++) {
                n += services(c, e).size();
            }
        }
        return n;
    }

    private int allTransactions() {
        var n = 0;
        for (var c = 0; c < components().size(); c++) {
            for (var e = 0; e < experiences(c).size(); e++) {
                for (var s = 0; s < services(c, e).size(); s++) {
                    n += transactions(c, e, s).size();
                }
            }
        }
        return n;
    }

    private int allExperiences() {
        var n = 0;
        for (var i = 0; i < components().size(); i++) {
            n += experiences(i).size();
        }
        return n;
    }

    private static Map<String, Object> coverageOf(List<Map<String, Object>> components, int target) {
        var revealed = 0;
        var withPain = 0;
        var unknowns = 0;
        for (var c : components) {
            if (!list(c.get("evidence")).isEmpty()) {
                revealed++;
            }
            for (var e : list(c.get("experiences"))) {
                if (e instanceof Map<?, ?> m) {
                    if (!list(m.get("pains")).isEmpty()) {
                        withPain++;
                    }
                    for (var u : list(m.get("unknowns"))) {
                        if (!(u instanceof Map<?, ?> um) || um.get("whoCouldTell") == null) {
                            unknowns++;
                        }
                    }
                }
            }
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("components", revealed);
        out.put("componentsTarget", target);
        out.put("experiencesWithPain", withPain);
        out.put("openUnknowns", unknowns);
        return out;
    }

    private static List<?> list(Object value) {
        return value instanceof List<?> l ? l : List.of();
    }
}
