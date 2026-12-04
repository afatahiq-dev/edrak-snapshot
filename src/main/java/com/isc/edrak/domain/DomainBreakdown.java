package com.isc.edrak.domain;

import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.pain.PainObservations;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

/**
 * A domain broken down (ADR-069, ADR-070): the services it offers, the
 * transaction patterns that move value between them, the experiences they
 * serve, the pains felt in them and the personas who feel them — each with the
 * expert's own words and the session and agent it came from, and how much of
 * it a person has confirmed. The owner's "look at the breakdown of the domain
 * in which the experts have enough experience", read-only.
 *
 * <p>Each identity shows its current wording as recall chooses it: the
 * CONFIRMED version, else the latest PROPOSED one, proposals only to callers
 * who may read them, every row clearance-filtered. A REJECTED identity (nothing
 * confirmed or proposed stands) is counted and never listed. A merged pain is
 * not listed; its observations count on its survivor. An experience filed in
 * another domain appears when something here serves it, marked as not filed
 * here, and is not counted in this domain's maturity.
 *
 * <p>One read per kind, with references batched ({@code = any(?)}); never one
 * per row. The read is audited before it is served.
 */
@Component
public class DomainBreakdown {

    public static final String ACTION_READ = "DOMAIN_BREAKDOWN_READ";
    public static final String OBJECT_VERSION = "DOMAIN_VERSION";
    /** The expert's words shown per object: enough to hear them, not a transcript. */
    public static final int QUOTES = 3;

    private static final List<String> STATES = List.of("CONFIRMED", "PROPOSED", "REJECTED");
    private static final String[] CITED = {"SERVICE_VERSION", "TRANSACTION_PATTERN_VERSION", "PAIN_VERSION"};

    private final JdbcTemplate jdbc;
    private final AuditService auditService;
    private final ObjectMapper json;

    public DomainBreakdown(JdbcTemplate jdbc, AuditService auditService, ObjectMapper json) {
        this.jdbc = jdbc;
        this.auditService = auditService;
        this.json = json;
    }

    public record Domain(String code, String name, String kind, String state) {
    }

    /**
     * How far the domain has come: identities by the state of their current
     * wording, and where the words came from. {@code proposalsVisible} is false
     * for a caller who may not read proposals; PROPOSED and REJECTED then
     * count nothing rather than hint at what waits.
     */
    public record Maturity(Map<String, Integer> services, Map<String, Integer> transactionPatterns,
                           Map<String, Integer> pains, Map<String, Integer> experiences,
                           Map<String, Integer> personas, Map<String, Integer> knowledge,
                           Map<String, Integer> solutions, int sessions, int testSessions, List<String> agents,
                           boolean proposalsVisible) {
    }

    /**
     * Where a wording came from. {@code test} is true when its session said it
     * was an integration test, so the view can say so rather than count it as
     * an expert's experience.
     */
    public record Provenance(String session, String agent, String proposedBy, String proposedAt, boolean test) {
    }

    public record Experience(String ref, String name, String intent, String state, boolean inDomain,
                             List<String> personaCodes, List<String> serviceRefs, List<String> patternRefs,
                             List<String> painRefs) {
    }

    public record Service(String ref, long version, String state, String name, String description,
                          List<String> experienceRefs, Provenance provenance, List<String> quotes) {
    }

    public record TransactionPattern(String ref, long version, String state, String name, String summary,
                                     List<String> serviceRefs, List<String> experienceRefs, List<Object> parties,
                                     List<Object> exchanges, List<Object> steps, String moneyFlow,
                                     String settlement, Provenance provenance, List<String> quotes) {
    }

    /** Two services one or more patterns move value between. {@code from} sorts before {@code to}. */
    public record Edge(String from, String to, List<String> via) {
    }

    public record Pain(String ref, long version, String state, String statement, String feltBy,
                       List<String> personaCodes, List<String> experienceRefs, int observations,
                       Provenance provenance, List<String> quotes) {
    }

    /** What stands in the domain and is not yet attached to any experience shown. */
    public record Unplaced(List<String> services, List<String> transactionPatterns, List<String> pains) {
    }

    public record Persona(String code, String name, String state) {
    }

    public record Breakdown(Domain domain, Maturity maturity, List<Experience> experiences, List<Service> services,
                            List<TransactionPattern> transactionPatterns, List<Edge> edges, List<Pain> pains,
                            Unplaced unplaced, List<Persona> personas) {
    }

    /** One version of one identity, as read: newest first per identity. */
    private record Version<T>(String ref, UUID id, String state, Classification classification, boolean retired,
                              T content) {
    }

    /** What the caller sees of one kind: the current wording per identity, and the count by state. */
    private record Seen<T>(List<Version<T>> listed, Map<String, Integer> counts) {

        List<String> refs() {
            return listed.stream().map(Version::ref).toList();
        }
    }

    private record ServiceRow(long version, String name, String description, List<String> experienceRefs,
                              String originRef, String proposedBy, String proposedAt) {
    }

    private record PatternRow(long version, String name, String summary, List<String> serviceRefs,
                              List<String> experienceRefs, String parties, String exchanges, String steps,
                              String moneyFlow, String settlement, String originRef, String proposedBy,
                              String proposedAt) {
    }

    private record PainRow(long version, String statement, String feltBy, List<String> personaCodes,
                           String originRef, String proposedBy, String proposedAt) {
    }

    private record ExperienceRow(String name, String intent, List<String> personaCodes, List<String> domainCodes) {
    }

    private record Session(String agent, boolean test) {
    }

    private record DomainRow(String publicId, UUID id, long version, Domain domain, Classification classification) {
    }

    /** The domain {@code code} broken down, as far as {@code caller} may read it. */
    public Breakdown of(String code, CallerIdentity caller) {
        if (!caller.hasScope(CallerIdentity.SCOPE_READ)) {
            throw new NotAuthorizedException("Reading a domain's breakdown takes the %s scope."
                    .formatted(CallerIdentity.SCOPE_READ));
        }
        var key = code == null ? "" : code.strip().toLowerCase(Locale.ROOT);
        var found = jdbc.query("""
                select d.public_id, v.id, v.version, d.code, v.name, v.kind, v.state, v.classification
                from knowledge_domain d join knowledge_domain_version v on v.domain_id = d.id
                where d.code = ?
                order by (v.state = 'CONFIRMED') desc, v.version desc
                limit 1
                """, (rs, n) -> new DomainRow(rs.getString("public_id"), (UUID) rs.getObject("id"),
                rs.getLong("version"), new Domain(rs.getString("code"), rs.getString("name"), rs.getString("kind"),
                rs.getString("state")), Classification.valueOf(rs.getString("classification"))), key);
        if (found.isEmpty() || !caller.mayRead(found.getFirst().classification())) {
            throw new DomainNotFoundException(key);
        }
        var head = found.getFirst();
        var domain = head.domain();

        var services = seen(jdbc.query("""
                select s.public_id, v.id, v.state, v.classification, s.archived_at is not null as retired,
                       v.version, v.name, v.description, v.experience_refs, v.origin_ref, v.proposed_by, v.proposed_at
                from business_service s join business_service_version v on v.service_id = s.id
                where s.domain_code = ? and v.state = any(?)
                order by s.public_id, v.version desc
                """, (rs, n) -> version(rs, new ServiceRow(rs.getLong("version"), rs.getString("name"),
                rs.getString("description"), strings(rs.getArray("experience_refs")), rs.getString("origin_ref"),
                rs.getString("proposed_by"), ts(rs, "proposed_at"))), key, states()), caller);
        var patterns = seen(jdbc.query("""
                select p.public_id, v.id, v.state, v.classification, p.archived_at is not null as retired,
                       v.version, v.name, v.summary, v.service_refs, v.experience_refs, v.parties::text as parties,
                       v.exchanges::text as exchanges, v.steps::text as steps, v.money_flow, v.settlement, v.origin_ref, v.proposed_by, v.proposed_at
                from transaction_pattern p join transaction_pattern_version v on v.pattern_id = p.id
                where ? = any(v.domain_codes) and v.state = any(?)
                order by p.public_id, v.version desc
                """, (rs, n) -> version(rs, new PatternRow(rs.getLong("version"), rs.getString("name"),
                rs.getString("summary"), strings(rs.getArray("service_refs")), strings(rs.getArray("experience_refs")),
                rs.getString("parties"), rs.getString("exchanges"), rs.getString("steps"), rs.getString("money_flow"),
                rs.getString("settlement"), rs.getString("origin_ref"), rs.getString("proposed_by"),
                ts(rs, "proposed_at"))), key, states()), caller);
        var pains = seen(jdbc.query("""
                select p.public_id, v.id, v.state, v.classification, p.archived_at is not null as retired, v.version,
                       v.statement, v.felt_by,
                       v.persona_codes, v.origin_ref, v.proposed_by, v.proposed_at
                from pain p join pain_version v on v.pain_id = p.id
                where v.area_code = ? and p.merged_into is null and v.state = any(?)
                order by p.public_id, v.version desc
                """, (rs, n) -> version(rs, new PainRow(rs.getLong("version"), rs.getString("statement"),
                rs.getString("felt_by"), strings(rs.getArray("persona_codes")), rs.getString("origin_ref"),
                rs.getString("proposed_by"), ts(rs, "proposed_at"))), key, states()), caller);

        // Pain → experience: the edges that stand (a proposed one only to who may read proposals).
        var painExperiences = new LinkedHashMap<String, Set<String>>();
        var edgeStates = caller.mayReadProposals() ? new String[]{"CONFIRMED", "PROPOSED"} : new String[]{"CONFIRMED"};
        jdbc.query("""
                select p.public_id as pain, e.public_id as experience
                from pain_relationship r join pain p on p.id = r.pain_id join experience e on e.id = r.experience_id
                where p.public_id = any(?) and r.state = any(?)
                order by 1, 2
                """, rs -> {
            painExperiences.computeIfAbsent(rs.getString("pain"), k -> new TreeSet<>()).add(rs.getString("experience"));
        }, array(pains.refs()), edgeStates);

        // The experiences filed here, and those filed elsewhere that something here serves.
        var referenced = new TreeSet<String>();
        services.listed().forEach(v -> referenced.addAll(v.content().experienceRefs()));
        patterns.listed().forEach(v -> referenced.addAll(v.content().experienceRefs()));
        painExperiences.values().forEach(referenced::addAll);
        var allExperiences = seen(jdbc.query("""
                select e.public_id, v.id, v.state, v.classification, false as retired, v.name, v.intent,
                       v.persona_codes, v.domain_codes
                from experience e join experience_version v on v.experience_id = e.id
                where (? = any(v.domain_codes) or e.public_id = any(?)) and v.state = any(?)
                order by e.public_id, v.version desc
                """, (rs, n) -> version(rs, new ExperienceRow(rs.getString("name"), rs.getString("intent"),
                strings(rs.getArray("persona_codes")), strings(rs.getArray("domain_codes")))),
                key, array(referenced), states()), caller);
        // Maturity counts what is filed here; an experience from elsewhere is shown, not counted.
        var experiences = seen(jdbc.query("""
                select e.public_id, v.id, v.state, v.classification, false as retired
                from experience e join experience_version v on v.experience_id = e.id
                where ? = any(v.domain_codes) and v.state = any(?)
                order by e.public_id, v.version desc
                """, (rs, n) -> version(rs, null), key, states()), caller);
        var personas = seen(jdbc.query("""
                select p.code as public_id, v.id, v.state, v.classification, false as retired, v.name
                from persona p join persona_version v on v.persona_id = p.id
                where ? = any(v.domain_codes) and v.state = any(?)
                order by p.code, v.version desc
                """, (rs, n) -> version(rs, rs.getString("name")), key, states()), caller);
        var knowledge = seen(jdbc.query("""
                select k.public_id, v.id, v.state, v.classification, false as retired
                from knowledge_entry k join knowledge_version v on v.knowledge_id = k.id
                where ? = any(v.domain_codes) and v.state = any(?)
                order by k.public_id, v.version desc
                """, (rs, n) -> version(rs, null), key, states()), caller);
        var solutions = seen(jdbc.query("""
                select s.public_id, v.id, v.state, v.classification, s.archived_at is not null as retired
                from solution s join solution_version v on v.solution_id = s.id
                where v.domain_code = ? and v.state = any(?)
                order by s.public_id, v.version desc
                """, (rs, n) -> version(rs, null), key, states()), caller);

        var quotes = quotes(services, patterns, pains);
        var observed = observations(pains.refs());

        // Sessions: every origin the listed wordings and observations name.
        var origins = new LinkedHashSet<String>();
        services.listed().forEach(v -> origins.add(session(v.content().originRef())));
        patterns.listed().forEach(v -> origins.add(session(v.content().originRef())));
        pains.listed().forEach(v -> origins.add(session(v.content().originRef())));
        observed.values().forEach(o -> origins.addAll(o.sessions()));
        origins.remove(null);
        var sessions = sessions(origins);

        var serviceViews = new ArrayList<Service>();
        for (var v : services.listed()) {
            var c = v.content();
            serviceViews.add(new Service(v.ref(), c.version(), v.state(), c.name(), c.description(),
                    c.experienceRefs(), provenance(c.originRef(), c.proposedBy(), c.proposedAt(), sessions),
                    quotes.getOrDefault(v.id(), List.of())));
        }
        var patternViews = new ArrayList<TransactionPattern>();
        for (var v : patterns.listed()) {
            var c = v.content();
            patternViews.add(new TransactionPattern(v.ref(), c.version(), v.state(), c.name(), c.summary(),
                    c.serviceRefs(), c.experienceRefs(), list(c.parties()), list(c.exchanges()), list(c.steps()),
                    c.moneyFlow(), c.settlement(), provenance(c.originRef(), c.proposedBy(), c.proposedAt(), sessions),
                    quotes.getOrDefault(v.id(), List.of())));
        }
        var painViews = new ArrayList<Pain>();
        for (var v : pains.listed()) {
            var c = v.content();
            var o = observed.getOrDefault(v.ref(), Observed.NONE);
            var words = new LinkedHashSet<>(quotes.getOrDefault(v.id(), List.of()));
            words.addAll(o.quotes());
            painViews.add(new Pain(v.ref(), c.version(), v.state(), c.statement(), c.feltBy(), c.personaCodes(),
                    List.copyOf(painExperiences.getOrDefault(v.ref(), Set.of())), o.count(),
                    provenance(c.originRef(), c.proposedBy(), c.proposedAt(), sessions),
                    words.stream().limit(QUOTES).toList()));
        }

        var shownServices = Set.copyOf(services.refs());
        var experienceViews = new ArrayList<Experience>();
        var placedServices = new TreeSet<String>();
        var placedPatterns = new TreeSet<String>();
        var placedPains = new TreeSet<String>();
        for (var e : allExperiences.listed()) {
            var ref = e.ref();
            var own = serviceViews.stream().filter(s -> s.experienceRefs().contains(ref)).map(Service::ref).toList();
            // A pattern belongs where it names the experience, or where it moves value between its services.
            var through = patternViews.stream().filter(p -> p.experienceRefs().contains(ref)
                    || p.serviceRefs().stream().anyMatch(own::contains)).map(TransactionPattern::ref).toList();
            var felt = painViews.stream().filter(p -> p.experienceRefs().contains(ref)).map(Pain::ref).toList();
            placedServices.addAll(own);
            placedPatterns.addAll(through);
            placedPains.addAll(felt);
            experienceViews.add(new Experience(ref, e.content().name(), e.content().intent(), e.state(),
                    e.content().domainCodes().contains(key), e.content().personaCodes(), own, through, felt));
        }
        // Filed here first, confirmed before proposed, then by name.
        experienceViews.sort(Comparator.comparing((Experience x) -> !x.inDomain())
                .thenComparing(x -> !"CONFIRMED".equals(x.state()))
                .thenComparing(Experience::name, String.CASE_INSENSITIVE_ORDER));

        var sessionsTotal = sessions.size();
        var tests = (int) sessions.values().stream().filter(Session::test).count();
        var agents = new TreeSet<String>();
        sessions.values().forEach(s -> agents.add(s.agent()));
        var maturity = new Maturity(services.counts(), patterns.counts(), pains.counts(), experiences.counts(),
                personas.counts(), knowledge.counts(), solutions.counts(), sessionsTotal, tests, List.copyOf(agents),
                caller.mayReadProposals());

        var breakdown = new Breakdown(domain, maturity, List.copyOf(experienceViews), List.copyOf(serviceViews),
                List.copyOf(patternViews), edges(patternViews, shownServices), List.copyOf(painViews),
                new Unplaced(
                        services.refs().stream().filter(r -> !placedServices.contains(r)).toList(),
                        patterns.refs().stream().filter(r -> !placedPatterns.contains(r)).toList(),
                        pains.refs().stream().filter(r -> !placedPains.contains(r)).toList()),
                personas.listed().stream().map(p -> new Persona(p.ref(), p.content(), p.state())).toList());

        var detail = new LinkedHashMap<String, Object>();
        detail.put("domain", key);
        detail.put("services", serviceViews.size());
        detail.put("transactionPatterns", patternViews.size());
        detail.put("pains", painViews.size());
        detail.put("experiences", experienceViews.size());
        auditService.recordRead(caller, ACTION_READ, OBJECT_VERSION, head.id(), head.publicId(), head.version(),
                detail);
        return breakdown;
    }

    /**
     * The edges between services: each pair of distinct services a pattern
     * names, both of them shown, with every pattern that joins them.
     */
    static List<Edge> edges(List<TransactionPattern> patterns, Set<String> shown) {
        var out = new TreeMap<String, Edge>();
        for (var p : patterns) {
            var refs = new TreeSet<>(p.serviceRefs());
            refs.retainAll(shown);
            var sorted = List.copyOf(refs);
            for (int i = 0; i < sorted.size(); i++) {
                for (int j = i + 1; j < sorted.size(); j++) {
                    var from = sorted.get(i);
                    var to = sorted.get(j);
                    var edge = out.computeIfAbsent(from + "|" + to, k -> new Edge(from, to, new ArrayList<>()));
                    if (!edge.via().contains(p.ref())) {
                        edge.via().add(p.ref());
                    }
                }
            }
        }
        return out.values().stream().map(e -> new Edge(e.from(), e.to(), List.copyOf(e.via()))).toList();
    }

    /**
     * True when the session said it was an integration test: its purpose or
     * business objective begins "[integration test]" or "Integration test".
     */
    static boolean isTest(String purpose, String objective) {
        return com.isc.edrak.session.TestRuns.stated(purpose, objective);
    }

    // =========================================================================
    // helpers
    // =========================================================================

    private record Observed(int count, Set<String> sessions, List<String> quotes) {
        static final Observed NONE = new Observed(0, Set.of(), List.of());
    }

    /**
     * The current wording per identity — CONFIRMED, else the latest PROPOSED,
     * else the latest REJECTED — kept when the caller may read it, listed
     * unless REJECTED, and counted by state. A retired (archived) identity
     * is counted only when it was retired by its rejection.
     */
    private static <T> Seen<T> seen(List<Version<T>> newestFirst, CallerIdentity caller) {
        var current = new LinkedHashMap<String, Version<T>>();
        for (var v : newestFirst) {
            current.merge(v.ref(), v, (a, b) -> rank(b.state()) < rank(a.state()) ? b : a);
        }
        var counts = new LinkedHashMap<String, Integer>();
        STATES.forEach(s -> counts.put(s, 0));
        var listed = new ArrayList<Version<T>>();
        for (var v : current.values()) {
            // A rejection with nothing left standing retires the identity: it still counts as REJECTED.
            if (!caller.mayRead(v.classification())
                    || (!"CONFIRMED".equals(v.state()) && !caller.mayReadProposals())
                    || (v.retired() && !"REJECTED".equals(v.state()))) {
                continue;
            }
            counts.merge(v.state(), 1, Integer::sum);
            if (!"REJECTED".equals(v.state())) {
                listed.add(v);
            }
        }
        return new Seen<>(List.copyOf(listed), counts);
    }

    private static int rank(String state) {
        return STATES.indexOf(state);
    }

    private static <T> Version<T> version(ResultSet rs, T content) throws SQLException {
        return new Version<>(rs.getString("public_id"), (UUID) rs.getObject("id"), rs.getString("state"),
                Classification.valueOf(rs.getString("classification")), rs.getBoolean("retired"), content);
    }

    /** Up to {@link #QUOTES} distinct quotes per version, first cited first: its citations' words or fragments. */
    private Map<UUID, List<String>> quotes(Seen<ServiceRow> services, Seen<PatternRow> patterns, Seen<PainRow> pains) {
        var ids = new ArrayList<String>();
        services.listed().forEach(v -> ids.add(v.id().toString()));
        patterns.listed().forEach(v -> ids.add(v.id().toString()));
        pains.listed().forEach(v -> ids.add(v.id().toString()));
        var out = new LinkedHashMap<UUID, List<String>>();
        if (ids.isEmpty()) {
            return out;
        }
        jdbc.query("""
                select object_id, quote from (
                    select q.object_id, q.quote, row_number() over (partition by q.object_id
                           order by q.first_cited, q.quote) as n
                    from (select r.object_id, coalesce(r.quote, f.excerpt) as quote, min(r.created_at) as first_cited
                          from object_source_ref r left join source_fragment f on f.id = r.source_fragment_id
                          where r.object_type = any(?) and r.object_id = any(?::uuid[])
                            and coalesce(r.quote, f.excerpt) is not null
                          group by r.object_id, coalesce(r.quote, f.excerpt)) q
                ) ranked
                where n <= ?
                order by object_id, n
                """, rs -> {
            out.computeIfAbsent((UUID) rs.getObject("object_id"), k -> new ArrayList<>()).add(rs.getString("quote"));
        }, CITED, ids.toArray(String[]::new), QUOTES);
        return out;
    }

    /** Per live pain: how often agents brought it, from which sessions, and the first words they brought. */
    private Map<String, Observed> observations(List<String> painRefs) {
        var counts = new LinkedHashMap<String, Integer>();
        var sessions = new LinkedHashMap<String, Set<String>>();
        var words = new LinkedHashMap<String, Set<String>>();
        if (painRefs.isEmpty()) {
            return Map.of();
        }
        jdbc.query(PainObservations.SURVIVORS + """
                select s.public_id as pain, o.session_public_id as session, o.quotes::text as quotes
                from chain c join pain s on s.id = c.pain_id and s.merged_into is null
                join pain_observation o on o.pain_id = c.origin_id
                where s.public_id = any(?)
                order by o.observed_at, o.id
                """, rs -> {
            var pain = rs.getString("pain");
            counts.merge(pain, 1, Integer::sum);
            sessions.computeIfAbsent(pain, k -> new LinkedHashSet<>()).add(rs.getString("session"));
            var bag = words.computeIfAbsent(pain, k -> new LinkedHashSet<>());
            for (var q : list(rs.getString("quotes"))) {
                if (bag.size() < QUOTES && q != null && !String.valueOf(q).isBlank()) {
                    bag.add(String.valueOf(q));
                }
            }
        }, (Object) array(painRefs));
        var out = new LinkedHashMap<String, Observed>();
        counts.forEach((pain, n) -> out.put(pain, new Observed(n, sessions.get(pain),
                List.copyOf(words.getOrDefault(pain, Set.of())))));
        return out;
    }

    /** The sessions on the record among {@code refs}: who held each, and whether it was a test. */
    private Map<String, Session> sessions(Collection<String> refs) {
        var out = new LinkedHashMap<String, Session>();
        if (refs.isEmpty()) {
            return out;
        }
        jdbc.query("""
                select public_id, agent_id, purpose, context ->> 'business_objective' as objective,
                       test_run_at is not null as test_run
                from agent_session where public_id = any(?)
                order by public_id
                """, rs -> {
            out.put(rs.getString("public_id"), new Session(rs.getString("agent_id"),
                    rs.getBoolean("test_run") || isTest(rs.getString("purpose"), rs.getString("objective"))));
        }, (Object) array(refs));
        return out;
    }

    private static Provenance provenance(String originRef, String proposedBy, String proposedAt,
                                         Map<String, Session> sessions) {
        var ref = session(originRef);
        var session = ref == null ? null : sessions.get(ref);
        return new Provenance(ref == null ? originRef : ref, session == null ? null : session.agent(), proposedBy,
                proposedAt, session != null && session.test());
    }

    /** {@code SES-00000012#t3} → {@code SES-00000012}; anything not a session → null. */
    private static String session(String originRef) {
        if (originRef == null || !originRef.startsWith("SES-")) {
            return null;
        }
        var hash = originRef.indexOf('#');
        return hash < 0 ? originRef : originRef.substring(0, hash);
    }

    private static String[] states() {
        return STATES.toArray(String[]::new);
    }

    private static String[] array(Collection<String> values) {
        return values.toArray(String[]::new);
    }

    private static List<String> strings(Array array) throws SQLException {
        return array == null ? List.of() : List.of((String[]) array.getArray());
    }

    private static String ts(ResultSet rs, String column) throws SQLException {
        var t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant().toString();
    }

    @SuppressWarnings("unchecked")
    private List<Object> list(String value) {
        return value == null ? List.of() : json.readValue(value, List.class);
    }
}
