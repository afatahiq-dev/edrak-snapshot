package com.isc.edrak.hypothesis;

import com.isc.edrak.challenge.EvidenceStance;
import com.isc.edrak.challenge.EvidenceStances;
import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.hypothesis.HypothesisWeighing.Hypothesis;
import com.isc.edrak.hypothesis.HypothesisWeighing.WeighedHypotheses;
import com.isc.edrak.pain.PainRegister;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * A pain's competing hypotheses, weighed from the evidence stances of its memory checks (ADR-102 part C; V164,
 * {@code HYP-}). What the record holds of the pain — its version in force, a revision proposed after it, the
 * versions some check challenged, and each Helix suggestion checked against memory with whether the expert answered it
 * — read within a ceiling, weighed ({@link HypothesisWeighing}), and kept as an append-only snapshot each time what the
 * set rests on changes, caused by what changed it.
 *
 * <p>Never confirms, validates or decides anything: it reads what people and rules validated.
 */
@Service
public class PainHypotheses {

    public static final String OBJECT = "PAIN_HYPOTHESIS_SET";
    public static final String ACTION_READ = "PAIN_HYPOTHESES_READ";
    /** Who writes a snapshot. */
    public static final String WEIGHED_BY = "edrakqi-hypothesis-steering";

    private static final Pattern REF = Pattern.compile("^[A-Z]{2,5}-[0-9]{8}(@[0-9]+)?$");
    private static final Pattern PAIN = Pattern.compile("^PAIN-[0-9]{8}$");
    private static final int MOST_CAUSES = 8;
    private static final int MOST_HISTORY = 200;
    /** At most this many questions kept on a snapshot. */
    private static final int MOST_QUESTIONS = 12;

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final EvidenceStances stances;
    private final HypothesisSteeringProperties properties;
    private final AuditService audit;
    private final PainRegister register;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final com.isc.edrak.challenge.HypothesisParties parties;

    public PainHypotheses(JdbcTemplate jdbc, ObjectMapper json, EvidenceStances stances,
                          HypothesisSteeringProperties properties, AuditService audit, PainRegister register,
                          PlatformTransactionManager transactions, Clock clock,
                          com.isc.edrak.challenge.HypothesisParties parties) {
        this.parties = parties;
        this.jdbc = jdbc;
        this.json = json;
        this.stances = stances;
        this.properties = properties;
        this.audit = audit;
        this.register = register;
        this.tx = new TransactionTemplate(transactions);
        this.clock = clock;
    }

    // =========================================================================
    // shapes
    // =========================================================================

    /**
     * What the record holds of one pain within a ceiling.
     *
     * @param painVersion the version in force
     * @param basis       what the set rests on, ref → state, in set order: compared with the last snapshot's
     */
    public record Held(String painRef, long painVersion, String areaCode, Classification ceiling,
                       List<Hypothesis> hypotheses, List<EvidenceStance> stances, Map<String, String> basis,
                       java.util.Set<String> stakeholders) {

        public Held {
            stakeholders = stakeholders == null ? java.util.Set.of() : java.util.Set.copyOf(stakeholders);
        }

        /** {@code PAIN-…@n}: the hypothesis in force. */
        public String pain() {
            return EvidenceStance.painHypothesis(painRef, painVersion);
        }

        /** Whether anything competes with the pain: at least one suggestion checked against memory. */
        public boolean contested() {
            return hypotheses.stream().anyMatch(Hypothesis::suggestion);
        }
    }

    /** One snapshot as stored: refs and codes only. */
    public record HypothesisSnapshot(String ref, String painRef, long painVersion, String areaCode,
                                     @com.fasterxml.jackson.annotation.JsonIgnore String sessionRef,
                                     Classification ceiling, String understanding, String established, List<String> leading,
                           int margin, List<Map<String, Object>> hypotheses, List<Map<String, Object>> questions,
                           List<String> causedBy, String previousRef, Instant createdAt) {
    }

    /** A re-weighing in a conversation: the record held, the snapshot it is (new or the last), and how it weighs. */
    public record Weighing(Held held, HypothesisSnapshot snapshot, WeighedHypotheses weighed) {
    }

    /** The read: the set weighed now within the reader's clearance (never written), and its history. */
    public record PainHypothesesRead(String painRef, long painVersion, WeighedHypotheses current,
                                     List<HypothesisSnapshot> history) {
    }

    // =========================================================================
    // the switch
    // =========================================================================

    /** Whether a pain of this area is steered (the switch and its areas). */
    public boolean steers(String areaCode) {
        return properties.steers(areaCode);
    }

    public HypothesisSteeringProperties properties() {
        return properties;
    }

    // =========================================================================
    // weighing
    // =========================================================================

    /** Weighs the set as this reader may be asked: only {@code askable} suggestions, discounted by {@code asked}. */
    public WeighedHypotheses weigh(Held held, Predicate<String> askable, Map<String, Integer> asked) {
        return HypothesisWeighing.weigh(held.pain(), held.hypotheses(), held.stances(), properties.rules(), askable,
                asked, held.stakeholders());
    }

    /**
     * Weighs the pain's set within {@code ceiling} and keeps a snapshot when what it rests on changed since the last
     * one at that ceiling. Empty when the pain is unknown, above the ceiling, or nothing competes with it.
     *
     * @param sessionRef the conversation whose sync re-weighed it; null elsewhere
     */
    public Optional<Weighing> reweigh(String painRef, String sessionRef, Classification ceiling) {
        if (painRef == null || !PAIN.matcher(painRef.strip()).matches()) {
            return Optional.empty();
        }
        var pain = painRef.strip();
        var limit = ceiling == null ? Classification.INTERNAL : ceiling;
        for (var attempt = 0; attempt < 3; attempt++) {
            try {
                // The record is read after the lock is taken: a sync that read an older record never writes after a
                // snapshot of a newer one.
                return Optional.ofNullable(tx.execute(status -> {
                    jdbc.queryForList("select pg_advisory_xact_lock(hashtext(?))", "hyp:" + pain + ":" + limit.name());
                    var held = held(pain, limit).filter(Held::contested).orElse(null);
                    if (held == null) {
                        return null;
                    }
                    var level = weigh(held, null, Map.of());
                    return new Weighing(held, keep(held, level, sessionRef), level);
                }));
            } catch (DuplicateKeyException raced) {
                // Another writer without the lock won the successor: weigh again.
            }
        }
        return Optional.empty();
    }

    /**
     * By question key, how many snapshots other than the {@code current} ones this conversation was already given the
     * question under (its INVESTIGATE moves' {@code args.rationale}). Read once per sync.
     */
    public Map<String, Integer> asked(String sessionPublicId, Collection<String> current) {
        var out = new TreeMap<String, Integer>();
        jdbc.query("""
                        select q, count(distinct snap) from (
                            select m.value #>> '{args,rationale,question,key}' as q,
                                   m.value #>> '{args,rationale,snapshot}' as snap
                              from agent_session_event e join agent_session s on s.id = e.session_id
                              cross join lateral jsonb_array_elements(e.payload -> 'moves') m
                             where s.public_id = ? and e.event_type = 'EDRAKQI_TURN'
                               and m.value ->> 'kind' = 'INVESTIGATE') a
                         where q is not null and snap is not null and snap <> all(?)
                         group by q""",
                rs -> {
                    out.put(rs.getString(1), rs.getInt(2));
                }, sessionPublicId, (Object) (current == null ? new String[0] : current.toArray(String[]::new)));
        return out;
    }

    // =========================================================================
    // what the record holds
    // =========================================================================

    private record VersionRow(long version, String state, Classification classification, String area,
                              String causeKind, List<String> causedBy) {
    }

    /** The pain's hypotheses and their evidence within {@code ceiling}; empty when unknown or above it. */
    public Optional<Held> held(String painRef, Classification ceiling) {
        if (painRef == null || !PAIN.matcher(painRef.strip()).matches()) {
            return Optional.empty();
        }
        var pain = painRef.strip();
        var limit = ceiling == null ? Classification.INTERNAL : ceiling;
        var versions = jdbc.query("""
                        select v.version, v.state, v.classification, v.area_code, c.kind as cause_kind,
                               c.caused_by::text as caused_by
                          from pain p join pain_version v on v.pain_id = p.id
                          left join pain_version_cause c on c.pain_version_id = v.id
                         where p.public_id = ? order by v.version""",
                (rs, n) -> new VersionRow(rs.getLong("version"), rs.getString("state"),
                        classification(rs.getString("classification")), rs.getString("area_code"),
                        rs.getString("cause_kind"), strings(rs.getString("caused_by"))), pain);
        var inForce = versions.stream().filter(v -> "CONFIRMED".equals(v.state())).reduce((a, b) -> b)
                .or(() -> versions.stream().filter(v -> "PROPOSED".equals(v.state())).reduce((a, b) -> b))
                .orElse(null);
        if (inForce == null || !limit.isAtLeastAsSensitiveAs(inForce.classification())) {
            return Optional.empty();
        }
        var assessed = new LinkedHashSet<>(jdbc.queryForList(
                "select distinct pain_version from challenge_assessment where pain_ref = ? order by pain_version",
                Long.class, pain));

        var hypotheses = new ArrayList<Hypothesis>();
        var basis = new LinkedHashMap<String, String>();
        for (var v : versions) {
            if (!limit.isAtLeastAsSensitiveAs(v.classification())) {
                continue;
            }
            var ref = EvidenceStance.painHypothesis(pain, v.version());
            if (v.version() == inForce.version()) {
                hypotheses.add(new Hypothesis(ref, HypothesisWeighing.PAIN, v.state(), null, null));
            } else if (v.version() > inForce.version() && "PROPOSED".equals(v.state())) {
                hypotheses.add(new Hypothesis(ref, v.causeKind() == null ? HypothesisWeighing.REVISION
                        : v.causeKind(), "PROPOSED", null, null));
            } else if (v.version() < inForce.version() && assessed.contains(v.version())) {
                hypotheses.add(new Hypothesis(ref, HypothesisWeighing.PAIN, HypothesisWeighing.SUPERSEDED, null,
                        null));
            } else {
                continue;
            }
            basis.put(ref, hypotheses.getLast().state());
        }

        // The suggestions checked against memory, and every stance of those checks, within the ceiling.
        var all = new LinkedHashMap<String, EvidenceStance>();
        var suggestions = new LinkedHashMap<String, String[]>(); // SUG- → kind, CHA-
        for (var version : assessed) {
            var evidence = stances.forPain(pain, version, limit);
            for (var h : evidence.hypotheses()) {
                h.stances().forEach(s -> all.putIfAbsent(s.ref(), s));
                if (h.suggestionRef() != null) {
                    suggestions.putIfAbsent(h.suggestionRef(), new String[]{h.kind(), h.assessmentRef()});
                }
            }
        }
        var answers = answers(pain, versions, suggestions.keySet());
        var ordered = new ArrayList<>(suggestions.entrySet());
        // Challenges first, then in the order they were checked: the order the move offered them in before part C.
        ordered.sort(java.util.Comparator.comparing(e -> "CHALLENGE".equals(e.getValue()[0]) ? 0 : 1));
        for (var e : ordered) {
            var answer = answers.get(e.getKey());
            var state = answer == null ? HypothesisWeighing.OPEN : HypothesisWeighing.ANSWERED;
            hypotheses.add(new Hypothesis(e.getKey(), e.getValue()[0], state, e.getValue()[1], answer));
            basis.put(e.getKey(), answer == null ? state : state + ":" + answer);
        }
        for (var e : ordered) {
            basis.put(e.getValue()[1], "CHECKED");
        }
        for (var s : all.values()) {
            if (s.basis() == EvidenceStance.Basis.RULE && s.stance() == EvidenceStance.Stance.INCONCLUSIVE) {
                continue; // returned by recall and judged by nobody: it weighs nothing and changes nothing
            }
            basis.put(s.ref(), s.validation() + ":" + s.basis() + ":" + s.stance());
        }
        jdbc.query("select public_id, pain_version from pain_reaffirmation where pain_public_id = ? "
                        + "order by recorded_at, public_id",
                rs -> {
                    var v = rs.getLong(2);
                    if (versions.stream().anyMatch(r -> r.version() == v
                            && limit.isAtLeastAsSensitiveAs(r.classification()))) {
                        basis.put(rs.getString(1), "REAFFIRMED@" + v);
                    }
                }, pain);
        return Optional.of(new Held(pain, inForce.version(), inForce.area(), limit, hypotheses,
                List.copyOf(all.values()), basis, parties.ofPain(pain)));
    }

    /**
     * What answered each suggestion: a revision or reaffirmation naming it among its causes ({@code PAIN-…@m},
     * {@code PRA-…}), else an outcome recorded on it (AFFIRMED or DECLINED; NOT_HEARD is not an answer); the first
     * recorded.
     */
    private Map<String, String> answers(String pain, List<VersionRow> versions, Collection<String> suggestions) {
        var out = new LinkedHashMap<String, String>();
        if (suggestions.isEmpty()) {
            return out;
        }
        for (var v : versions) {
            for (var c : v.causedBy()) {
                if (suggestions.contains(c)) {
                    out.putIfAbsent(c, EvidenceStance.painHypothesis(pain, v.version()));
                }
            }
        }
        jdbc.query("select public_id, caused_by::text from pain_reaffirmation where pain_public_id = ? "
                        + "order by recorded_at, public_id",
                rs -> {
                    for (var c : strings(rs.getString(2))) {
                        if (suggestions.contains(c)) {
                            out.putIfAbsent(c, rs.getString(1));
                        }
                    }
                }, pain);
        jdbc.query("""
                        select s.public_id, o.outcome from helix_suggestion_outcome o
                          join helix_suggestion s on s.id = o.suggestion_id
                         where s.public_id = any(?)
                           -- NOT_HEARD is not an answer: the person did not hear it, so it stays a question in every
                           -- conversation (audit A-7, B-7)
                           and o.outcome in ('AFFIRMED', 'DECLINED')
                         order by o.recorded_at, o.id""",
                rs -> {
                    out.putIfAbsent(rs.getString(1), rs.getString(2));
                }, (Object) suggestions.toArray(String[]::new));
        return out;
    }

    // =========================================================================
    // snapshots
    // =========================================================================

    /**
     * The last snapshot when what the set rests on is unchanged; a new one, caused by what changed, otherwise. Called
     * inside {@link #reweigh}'s transaction, under the pain's lock, with the record read after it was taken.
     */
    private HypothesisSnapshot keep(Held held, WeighedHypotheses weighed, String sessionRef) {
        var fingerprint = fingerprint(held);
        var last = last(held.painRef(), held.ceiling());
        if (last != null && fingerprint.equals(last.fingerprint())) {
            return last.snapshot();
        }
        var causes = last == null ? firstCauses(held) : causes(last.basis(), held);
        return insert(held, weighed, sessionRef, fingerprint, causes, last == null ? null : last.snapshot().ref());
    }

    private record Last(HypothesisSnapshot snapshot, String fingerprint, Map<String, String> basis) {
    }

    private Last last(String painRef, Classification ceiling) {
        var rows = jdbc.query("select " + COLUMNS + ", basis::text as basis, fingerprint from pain_hypothesis_set "
                        + "where pain_ref = ? and ceiling = ? order by created_at desc, public_id desc limit 1",
                (rs, n) -> new Last(snapshot(rs), rs.getString("fingerprint"), basis(rs.getString("basis"))),
                painRef, ceiling.name());
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /** The first snapshot rests on the pain version and the checks. */
    private static List<String> firstCauses(Held held) {
        var out = new ArrayList<String>();
        out.add(held.pain());
        held.hypotheses().stream().filter(Hypothesis::suggestion).map(Hypothesis::assessmentRef)
                .filter(java.util.Objects::nonNull).forEach(out::add);
        return out.size() > MOST_CAUSES ? List.copyOf(out.subList(0, MOST_CAUSES)) : out;
    }

    /**
     * What changed since the last snapshot: each ref whose entry is new or changed, the answer that closed a
     * suggestion before the suggestion itself; what left the set when nothing was added.
     */
    static List<String> causes(Map<String, String> before, Held held) {
        var out = new LinkedHashSet<String>();
        for (var e : held.basis().entrySet()) {
            var was = before.get(e.getKey());
            if (e.getValue().equals(was)) {
                continue;
            }
            if (e.getKey().startsWith("SUG-") && e.getValue().startsWith(HypothesisWeighing.ANSWERED + ":")) {
                var answer = e.getValue().substring(HypothesisWeighing.ANSWERED.length() + 1);
                if (REF.matcher(answer).matches()) {
                    out.add(answer);
                }
            }
            out.add(e.getKey());
        }
        if (out.isEmpty()) {
            before.keySet().stream().filter(k -> !held.basis().containsKey(k)).forEach(out::add);
        }
        var refs = out.stream().filter(r -> REF.matcher(r).matches()).toList();
        if (refs.isEmpty()) {
            return List.of("RULE:reweighed");
        }
        return refs.size() > MOST_CAUSES ? List.copyOf(refs.subList(0, MOST_CAUSES)) : refs;
    }

    private HypothesisSnapshot insert(Held held, WeighedHypotheses weighed, String sessionRef, String fingerprint,
                                      List<String> causes, String previous) {
        var n = jdbc.queryForObject("select nextval('pain_hypothesis_set_public_id_seq')", Long.class);
        var ref = "HYP-%08d".formatted(n);
        var at = clock.instant();
        var questions = weighed.questions().size() > MOST_QUESTIONS
                ? weighed.questions().subList(0, MOST_QUESTIONS) : weighed.questions();
        jdbc.update("""
                        insert into pain_hypothesis_set (id, public_id, pain_ref, pain_version, area_code,
                            session_public_id, ceiling, understanding, established_ref, leading_refs, margin, hypotheses,
                            questions, basis, caused_by, previous_ref, fingerprint, weighed_by, created_at)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?::jsonb, ?::jsonb, ?::jsonb, ?::jsonb, ?, ?,
                            ?, ?)""",
                UUID.randomUUID(), ref, held.painRef(), held.painVersion(), held.areaCode(), sessionRef,
                held.ceiling().name(), weighed.understanding().name(), weighed.established(),
                json.writeValueAsString(weighed.leading()), weighed.margin(),
                json.writeValueAsString(weighed.hypotheses()), json.writeValueAsString(questions),
                json.writeValueAsString(held.basis()), json.writeValueAsString(causes), previous, fingerprint,
                WEIGHED_BY, Timestamp.from(at));
        return find(ref).orElseThrow();
    }

    private static final String COLUMNS = """
            public_id, pain_ref, pain_version, area_code, session_public_id, ceiling, understanding, established_ref,
            leading_refs::text as leading_refs, margin, hypotheses::text as hypotheses, questions::text as questions,
            caused_by::text as caused_by, previous_ref, created_at""";

    /** One snapshot, unfiltered. */
    public Optional<HypothesisSnapshot> find(String ref) {
        var rows = jdbc.query("select " + COLUMNS + " from pain_hypothesis_set where public_id = ?",
                (rs, n) -> snapshot(rs), ref);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    /** The snapshots of these pains, oldest first, at every ceiling; unfiltered (the chain withholds by link). */
    public List<HypothesisSnapshot> ofPains(Collection<String> painRefs) {
        if (painRefs == null || painRefs.isEmpty()) {
            return List.of();
        }
        return jdbc.query("select " + COLUMNS + " from pain_hypothesis_set where pain_ref = any(?) "
                + "order by created_at, public_id", (rs, n) -> snapshot(rs), (Object) painRefs.toArray(String[]::new));
    }

    /** The pain's newest snapshots weighed within a ceiling the reader holds (at most 200), oldest first. */
    public List<HypothesisSnapshot> history(String painRef, Classification clearance) {
        var limit = clearance == null ? Classification.INTERNAL : clearance;
        var within = java.util.Arrays.stream(Classification.values()).filter(limit::isAtLeastAsSensitiveAs)
                .map(Classification::name).toArray(String[]::new);
        var newest = new ArrayList<>(jdbc.query("select " + COLUMNS + " from pain_hypothesis_set "
                        + "where pain_ref = ? and ceiling = any(?) order by created_at desc, public_id desc limit "
                        + MOST_HISTORY, (rs, n) -> snapshot(rs), painRef, within));
        java.util.Collections.reverse(newest);
        return newest;
    }

    /**
     * The set as a person reads it: weighed now within their clearance (never written) and its history. An agent is
     * refused (403, audited); a pain they may not read is not found.
     */
    public PainHypothesesRead read(String painRef, CallerIdentity caller) {
        if (caller == null || caller.isAgent() || !caller.hasScope(CallerIdentity.SCOPE_READ)) {
            if (caller != null) {
                audit.recordDenied(caller, ACTION_READ, OBJECT, null, painRef, null,
                        Map.of("reason", "an agent is given the hypotheses only as its own conversation's moves"));
            }
            throw new NotAuthorizedException("A pain's hypotheses are read by people. An agent is given what to ask "
                    + "as INVESTIGATE moves.");
        }
        var pain = register.require(painRef, caller).getPain().getPublicId();
        var held = held(pain, caller.clearance()).orElse(null);
        var current = held == null ? null : weigh(held, null, Map.of());
        var history = history(pain, caller.clearance());
        var detail = new LinkedHashMap<String, Object>();
        detail.put("snapshots", history.size());
        detail.put("understanding", current == null ? null : current.understanding().name());
        audit.recordRead(caller, ACTION_READ, OBJECT, null, pain, held == null ? null : held.painVersion(), detail);
        return new PainHypothesesRead(pain, held == null ? 0 : held.painVersion(), current, history);
    }

    // =========================================================================
    // rows
    // =========================================================================

    @SuppressWarnings("unchecked")
    private HypothesisSnapshot snapshot(ResultSet rs) throws SQLException {
        return new HypothesisSnapshot(rs.getString("public_id"), rs.getString("pain_ref"), rs.getLong("pain_version"),
                rs.getString("area_code"), rs.getString("session_public_id"),
                classification(rs.getString("ceiling")), rs.getString("understanding"),
                rs.getString("established_ref"), strings(rs.getString("leading_refs")), rs.getInt("margin"),
                maps(rs.getString("hypotheses")), maps(rs.getString("questions")), strings(rs.getString("caused_by")),
                rs.getString("previous_ref"), rs.getTimestamp("created_at").toInstant());
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> maps(String text) {
        try {
            return text == null ? List.of() : json.readValue(text, List.class);
        } catch (RuntimeException unreadable) {
            return List.of();
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, String> basis(String text) {
        try {
            return text == null ? Map.of() : json.readValue(text, Map.class);
        } catch (RuntimeException unreadable) {
            return Map.of();
        }
    }

    @SuppressWarnings("unchecked")
    private List<String> strings(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        try {
            List<Object> l = json.readValue(text, List.class);
            return l.stream().filter(java.util.Objects::nonNull).map(String::valueOf).toList();
        } catch (RuntimeException unreadable) {
            return List.of();
        }
    }

    /** What the set rests on, and the ceiling: equal fingerprints are the same set. */
    static String fingerprint(Held held) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update((held.ceiling().name() + "\n" + held.painVersion() + "\n").getBytes(StandardCharsets.UTF_8));
            new TreeMap<>(held.basis()).forEach((k, v) -> digest.update((k + "=" + v + "\n")
                    .getBytes(StandardCharsets.UTF_8)));
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static Classification classification(String said) {
        try {
            return said == null ? Classification.RESTRICTED : Classification.valueOf(said);
        } catch (IllegalArgumentException unknown) {
            return Classification.RESTRICTED;
        }
    }
}
