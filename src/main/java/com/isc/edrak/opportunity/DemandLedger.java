package com.isc.edrak.opportunity;

import com.isc.edrak.directed.DecompositionMap;
import com.isc.edrak.directed.DirectedSession;
import com.isc.edrak.directed.DirectedSessionRepository;
import com.isc.edrak.directed.DirectedState;
import com.isc.edrak.objective.InteractionObjectiveRepository;
import com.isc.edrak.session.AgentSessionRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Demand signals (BAIP-001 §12A.1; ADR-057): for each experience, how many
 * experts and how many sessions named it, in which components and areas, and
 * how often, counted from <b>sealed</b> sessions only, never estimated: sealed
 * directed sessions, and — since 19 October 2026, when the owner chose MCP
 * rather than directed sessions for Nawaar — a business agent's sealed
 * relationships whose seal bound an expert's words to a proposal about the
 * experience ({@link #relationships}).
 *
 * <p>A sealed session names an experience when either
 * <ul>
 *   <li>its sealed decomposition map holds the experience's {@code EXP-} ref on
 *       an experience whose evidence includes that session's own turns
 *       ({@code SES-…#turnRef}); or</li>
 *   <li>a proposal of the experience, or of a pain related to it, cites words
 *       the seal bound to that session's statements.</li>
 * </ul>
 * Experts are counted by the key the agent gave at open (a pseudonym); a
 * session without one counts as its own expert. Frequency is the number of the
 * expert's turns that evidence the experience. Helix suggestions are never
 * demand.
 *
 * <p><b>Customer demand</b> (ADR-072; ADR-069): the distinct persons Labeeb
 * observed with a confirmed pain related to the experience — the
 * {@code pain_observation} rows of {@code edrak.propose_pain}, from sessions of
 * an ENTERPRISE_AGENT or a HUMAN_MEDIATED_AGENT (Nawaar's BUSINESS_AGENT
 * sessions hold experts, counted above), on a live pain with a confirmed
 * version and a proposed or confirmed edge to the experience, a merged pain's
 * observations counted on its survivor. A person is counted once however often
 * they were observed ({@link com.isc.edrak.pain.PainObservations#personOf}). An
 * experience with customers and no sealed session is demanded too.
 */
@Component
public class DemandLedger {

    private final DirectedSessionRepository directed;
    private final AgentSessionRepository sessions;
    private final InteractionObjectiveRepository objectives;
    private final JdbcTemplate jdbc;

    public DemandLedger(DirectedSessionRepository directed, AgentSessionRepository sessions,
                        InteractionObjectiveRepository objectives, JdbcTemplate jdbc) {
        this.directed = directed;
        this.sessions = sessions;
        this.objectives = objectives;
        this.jdbc = jdbc;
    }

    /** One sealed session's part in an experience's demand. */
    public record Mention(String session, String expert, String expertFunction, String domain, String objective,
                          String capturedBy, Set<String> components, int turns) {
    }

    /**
     * One time Labeeb observed a person with a confirmed pain related to the experience (ADR-072). The person is a
     * key to count distinct, never shown.
     */
    public record Observation(String id, String person, String pain, String session) {

        /** The prefix of a key that names only the session, not a person ({@code PainObservations.KeySource.SESSION}). */
        static final String SESSION_KEY = "session:";

        /**
         * Whether the key names a person: the human the session acts for, or the speaker the agent named. A key that
         * is only the session names nobody, so one tester opening twenty-two chats is not twenty-two customers (the
         * manufacturing audit of 25 October 2026, finding 11).
         */
        public boolean identified() {
            return person != null && !person.isBlank() && !person.startsWith(SESSION_KEY);
        }
    }

    /** The demand for one experience: every sealed session that named it, and every customer observed with it. */
    public record Demand(String experience, List<Mention> mentions, List<Observation> observations) {

        public Demand(String experience, List<Mention> mentions) {
            this(experience, mentions, List.of());
        }

        /**
         * Distinct persons Labeeb observed (ADR-072): the same person twice counts once, and an observation that
         * names only its session counts as nobody ({@link #unidentifiedSessions}).
         */
        public Set<String> customers() {
            var out = new TreeSet<String>();
            observations.stream().filter(Observation::identified).forEach(o -> out.add(o.person()));
            return out;
        }

        /** The sessions whose observations name no person: shown, never counted as customers. */
        public Set<String> unidentifiedSessions() {
            var out = new TreeSet<String>();
            observations.stream().filter(o -> !o.identified()).forEach(o -> out.add(o.session()));
            return out;
        }

        public Set<String> customerPains() {
            var out = new TreeSet<String>();
            observations.forEach(o -> out.add(o.pain()));
            return out;
        }

        public Set<String> customerSessions() {
            var out = new TreeSet<String>();
            observations.forEach(o -> out.add(o.session()));
            return out;
        }

        public Set<String> experts() {
            var out = new TreeSet<String>();
            mentions.forEach(m -> out.add(m.expert()));
            return out;
        }

        public Set<String> sessions() {
            var out = new TreeSet<String>();
            mentions.forEach(m -> out.add(m.session()));
            return out;
        }

        public Set<String> areas() {
            var out = new TreeSet<String>();
            mentions.forEach(m -> out.add(m.domain()));
            return out;
        }

        public Set<String> components() {
            var out = new TreeSet<String>();
            mentions.forEach(m -> out.addAll(m.components()));
            return out;
        }

        public Set<String> objectives() {
            var out = new TreeSet<String>();
            mentions.forEach(m -> out.add(m.objective()));
            return out;
        }

        public Set<String> capturedBy() {
            var out = new TreeSet<String>();
            mentions.forEach(m -> out.add(m.capturedBy()));
            return out;
        }

        public Set<String> functions() {
            var out = new TreeSet<String>();
            mentions.forEach(m -> out.add(m.expertFunction()));
            return out;
        }

        public int frequency() {
            return mentions.stream().mapToInt(Mention::turns).sum();
        }

        /** Several experiences' demand as one (§12A.3 across domains): the same session counted once. */
        public static Demand merged(String experience, List<Demand> all) {
            var bySession = new LinkedHashMap<String, Mention>();
            for (var d : all) {
                for (var m : d.mentions()) {
                    bySession.merge(m.session(), m, (a, b) -> {
                        var components = new TreeSet<>(a.components());
                        components.addAll(b.components());
                        return new Mention(a.session(), a.expert(), a.expertFunction(), a.domain(), a.objective(),
                                a.capturedBy(), components, a.turns() + b.turns());
                    });
                }
            }
            var observed = new LinkedHashMap<String, Observation>();
            all.forEach(d -> d.observations().forEach(o -> observed.putIfAbsent(o.id(), o)));
            return new Demand(experience, List.copyOf(bySession.values()), List.copyOf(observed.values()));
        }

        /** The wire's {@code demand} block (§12A.2). */
        public Map<String, Object> wire() {
            var out = new LinkedHashMap<String, Object>();
            out.put("experts", experts().size());
            out.put("sessions", sessions().size());
            out.put("components", components().size());
            out.put("areas", List.copyOf(areas()));
            out.put("frequency", frequency() + " turn(s) of the experts' own words");
            out.put("whoToldUs", List.copyOf(functions()));
            out.put("sessionRefs", List.copyOf(sessions()));
            out.put("customers", customers().size());
            out.put("customerObservations", observations.size());
            out.put("customerSessions", customerSessions().size());
            out.put("unidentifiedCustomerSessions", unidentifiedSessions().size());
            out.put("customerPains", List.copyOf(customerPains()));
            out.put("countedFrom", "experts: sealed directed sessions (BAIP-001 §12A.1) and a business agent's sealed "
                    + "relationships whose seal bound an expert's words to it (19 Oct 2026); customers: distinct "
                    + "persons Labeeb observed with a confirmed pain related to it (ADR-072), a session that names no person "
                    + "counting as nobody; never a test run (ADR-082)");
            return out;
        }
    }

    /**
     * Every experience named in a sealed directed session, in a business agent's sealed relationship, or observed by
     * Labeeb's customers, with its demand.
     */
    public Map<String, Demand> all() {
        var mentions = new LinkedHashMap<String, List<Mention>>();
        for (var d : directed.findByStateInOrderByOpenedAtDesc(java.util.List.of(DirectedState.SEALED))) {
            if (sessions.findByPublicId(d.getSessionPublicId()).map(s -> s.isTestRun()).orElse(false)) {
                continue; // a test run is never demand (ADR-082)
            }
            for (var entry : named(d).entrySet()) {
                mentions.computeIfAbsent(entry.getKey(), k -> new ArrayList<>()).add(entry.getValue());
            }
        }
        for (var entry : relationships().entrySet()) {
            mentions.computeIfAbsent(entry.getKey(), k -> new ArrayList<>()).addAll(entry.getValue());
        }
        var observed = customers();
        observed.keySet().forEach(exp -> mentions.computeIfAbsent(exp, k -> new ArrayList<>()));
        var out = new LinkedHashMap<String, Demand>();
        mentions.forEach((exp, list) -> out.put(exp, new Demand(exp, List.copyOf(list),
                List.copyOf(observed.getOrDefault(exp, List.of())))));
        return out;
    }

    /**
     * Customer demand (ADR-072): experience ref → each observation by Labeeb of a person with a confirmed pain
     * related to it. One read for every experience.
     */
    Map<String, List<Observation>> customers() {
        var out = new LinkedHashMap<String, List<Observation>>();
        for (var row : jdbc.queryForList(com.isc.edrak.pain.PainObservations.SURVIVORS + """
                select distinct e.public_id as experience, o.id::text as id, o.person_key as person,
                       s.public_id as pain, o.session_public_id as session
                from chain c join pain s on s.id = c.pain_id and s.merged_into is null and s.archived_at is null
                join pain_observation o on o.pain_id = c.origin_id
                join pain_relationship pr on pr.pain_id = s.id and pr.state in ('PROPOSED', 'CONFIRMED')
                join experience e on e.id = pr.experience_id
                where o.agent_class in ('ENTERPRISE_AGENT', 'HUMAN_MEDIATED_AGENT')
                  and exists (select 1 from pain_version pv where pv.pain_id = s.id and pv.state = 'CONFIRMED')
                  and not exists (select 1 from agent_session a where a.public_id = o.session_public_id
                                  and a.test_run_at is not null)
                order by experience, id
                """)) {
            out.computeIfAbsent(String.valueOf(row.get("experience")), k -> new ArrayList<>()).add(new Observation(
                    String.valueOf(row.get("id")), String.valueOf(row.get("person")), String.valueOf(row.get("pain")),
                    String.valueOf(row.get("session"))));
        }
        return out;
    }

    /**
     * Expert demand from Nawaar over MCP (19 October 2026, the line rehearsal's gap 6; the owner chose MCP, not
     * directed sessions, for Nawaar): experience ref → one mention per sealed relationship of a BUSINESS_AGENT (not a
     * directed session, counted above) whose seal bound an expert's words to a proposal about the experience — the
     * experience itself, a pain felt in it, a solution for it, a transaction pattern or service serving it, or
     * knowledge bound to it ({@code experience:EXP-…}). The expert is the person the bound citations rest on (V104),
     * else the session; frequency is the number of quotes the seal bound. One read for every experience.
     */
    Map<String, List<Mention>> relationships() {
        var out = new LinkedHashMap<String, List<Mention>>();
        for (var row : jdbc.queryForList("""
                with s as (
                    select a.id, a.public_id, a.agent_id, a.sealed_artifact_id, a.domain_scope
                    from agent_session a
                    where a.agent_class = 'BUSINESS_AGENT' and a.sealed_artifact_id is not null
                      and a.test_run_at is null -- a test run is never demand (ADR-082)
                      and not exists (select 1 from directed_session d where d.session_id = a.id)
                ), bound as (
                    select s.public_id as session, r.id as ref_id, r.object_type, r.object_id, r.object_public_id,
                           r.person_key
                    from s join source_fragment f on f.source_artifact_id = s.sealed_artifact_id
                    join object_source_ref r on r.source_fragment_id = f.id
                ), named as (
                    select b.session, b.ref_id, b.person_key, b.object_public_id as experience
                    from bound b where b.object_type = 'EXPERIENCE_VERSION'
                    union all
                    select b.session, b.ref_id, b.person_key, e.public_id
                    from bound b join pain p on p.public_id = b.object_public_id
                    join pain_relationship pr on pr.pain_id = p.id and pr.state in ('PROPOSED', 'CONFIRMED')
                    join experience e on e.id = pr.experience_id
                    where b.object_type = 'PAIN_VERSION'
                    union all
                    select b.session, b.ref_id, b.person_key, v.experience_ref
                    from bound b join solution_version v on v.id = b.object_id
                    where b.object_type = 'SOLUTION_VERSION' and v.experience_ref is not null
                    union all
                    select b.session, b.ref_id, b.person_key, x.ref
                    from bound b join transaction_pattern_version v on v.id = b.object_id
                    cross join lateral unnest(v.experience_refs) as x(ref)
                    where b.object_type = 'TRANSACTION_PATTERN_VERSION'
                    union all
                    select b.session, b.ref_id, b.person_key, x.ref
                    from bound b join business_service_version v on v.id = b.object_id
                    cross join lateral unnest(v.experience_refs) as x(ref)
                    where b.object_type = 'SERVICE_VERSION'
                    union all
                    select b.session, b.ref_id, b.person_key, substring(c.code from 12)
                    from bound b join knowledge_version v on v.id = b.object_id
                    cross join lateral unnest(v.concept_codes) as c(code)
                    where b.object_type = 'KNOWLEDGE_VERSION' and c.code like 'experience:EXP-%'
                )
                select n.experience, n.session, s.agent_id, coalesce(s.domain_scope[1], '') as domain,
                       edrak_expert_person(n.session, null, min(n.person_key)) as expert,
                       count(distinct n.ref_id) as quotes,
                       coalesce((select t.speaker_function from agent_session_turn t where t.session_id = s.id
                          and t.role = 'HUMAN' and t.speaker_function is not null
                        order by t.sequence limit 1), 'EXPERT') as expert_function
                from named n join s on s.public_id = n.session
                join experience e on e.public_id = n.experience
                group by n.experience, n.session, s.id, s.agent_id, s.domain_scope
                order by n.experience, n.session
                """)) {
            var session = String.valueOf(row.get("session"));
            out.computeIfAbsent(String.valueOf(row.get("experience")), k -> new ArrayList<>()).add(new Mention(
                    session, String.valueOf(row.get("expert")),
                    String.valueOf(row.get("expert_function")),
                    String.valueOf(row.get("domain")), "relationship:" + session,
                    String.valueOf(row.get("agent_id")), Set.of(),
                    row.get("quotes") instanceof Number q ? q.intValue() : 1));
        }
        return out;
    }

    /**
     * The expert of a directed session as a person (ADR-090; V133 {@code edrak_expert_person}): the session's single
     * speaker, else {@code key:} its expert key, else {@code session:} the session — the resolution every expert count
     * uses, so one person is never two experts.
     */
    String expertOf(DirectedSession d) {
        var fallback = d.getExpertKey() == null || d.getExpertKey().isBlank()
                ? "session:" + d.getSessionPublicId() : "key:" + d.getExpertKey().strip();
        if (jdbc == null) {
            return fallback;
        }
        try {
            var person = jdbc.queryForObject("select edrak_expert_person(?, ?, null)", String.class,
                    d.getSessionPublicId(), d.getExpertKey());
            return person == null ? fallback : person;
        } catch (RuntimeException unread) {
            return fallback;
        }
    }

    /** What one sealed session named: experience ref → its mention. */
    Map<String, Mention> named(DirectedSession d) {
        var domain = objectives.findByPublicIdAndVersion(d.getObjectiveRef(), d.getObjectiveVersion())
                .map(o -> o.getDomainCode()).orElse("");
        var expert = expertOf(d);
        var prefix = d.getSessionPublicId() + "#";
        var components = new LinkedHashMap<String, Set<String>>();
        var turns = new LinkedHashMap<String, Set<String>>();
        var map = new DecompositionMap(d.getDecompositionMap());
        for (var c : map.components()) {
            if (!(c.get("experiences") instanceof List<?> experiences)) {
                continue;
            }
            for (var e : experiences) {
                if (!(e instanceof Map<?, ?> m) || !(m.get("ref") instanceof String ref) || !ref.startsWith("EXP-")) {
                    continue;
                }
                var own = new LinkedHashSet<String>();
                for (var field : List.of("evidence", "pains", "outcome", "journey", "capabilities", "mustBeTrue",
                        "unknownsInTheirWords")) {
                    if (m.get(field) instanceof List<?> l) {
                        l.stream().map(String::valueOf).filter(x -> x.startsWith(prefix)).forEach(own::add);
                    }
                }
                if (own.isEmpty()) {
                    continue; // on the shared map from another session; this expert did not speak to it
                }
                components.computeIfAbsent(ref, k -> new TreeSet<>()).add(String.valueOf(c.get("name")));
                turns.computeIfAbsent(ref, k -> new LinkedHashSet<>()).addAll(own);
            }
        }
        var bound = new LinkedHashMap<String, Integer>();
        var artifact = sessions.findByPublicId(d.getSessionPublicId()).map(s -> s.getSealedArtifactId()).orElse(null);
        if (artifact != null) {
            for (var row : jdbc.queryForList("""
                    select e.public_id as experience, count(distinct r.id) as quotes
                    from object_source_ref r join source_fragment f on f.id = r.source_fragment_id
                    join experience e on e.public_id = r.object_public_id
                    where f.source_artifact_id = ? and r.object_type = 'EXPERIENCE_VERSION'
                    group by e.public_id
                    union all
                    select e.public_id as experience, count(distinct r.id) as quotes
                    from object_source_ref r join source_fragment f on f.id = r.source_fragment_id
                    join pain p on p.public_id = r.object_public_id
                    join pain_relationship pr on pr.pain_id = p.id and pr.state in ('PROPOSED', 'CONFIRMED')
                    join experience e on e.id = pr.experience_id
                    where f.source_artifact_id = ? and r.object_type = 'PAIN_VERSION'
                    group by e.public_id
                    """, artifact, artifact)) {
                var ref = String.valueOf(row.get("experience"));
                components.computeIfAbsent(ref, k -> new TreeSet<>());
                turns.computeIfAbsent(ref, k -> new LinkedHashSet<>());
                bound.merge(ref, row.get("quotes") instanceof Number q ? q.intValue() : 1, Integer::sum);
            }
        }
        var out = new LinkedHashMap<String, Mention>();
        // Frequency: the expert's turns that evidence it on the map; failing those, the quotes the seal bound.
        turns.forEach((ref, evidence) -> out.put(ref, new Mention(d.getSessionPublicId(), expert,
                d.getExpertFunction(), domain, d.getObjectiveRef() + "@" + d.getObjectiveVersion(), d.getAgentId(),
                components.getOrDefault(ref, Set.of()), evidence.isEmpty() ? bound.getOrDefault(ref, 1) : evidence.size())));
        return out;
    }
}
