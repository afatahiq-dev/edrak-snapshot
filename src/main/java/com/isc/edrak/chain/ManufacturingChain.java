package com.isc.edrak.chain;

import com.isc.edrak.common.Classification;
import com.isc.edrak.experience.Experience;
import com.isc.edrak.experience.ExperienceLifecycleService;
import com.isc.edrak.experience.ExperienceNotFoundException;
import com.isc.edrak.experience.ExperienceVersionRepository;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static com.isc.edrak.chain.Rows.array;

/**
 * The manufacturing chain of one experience (ADR-100 part D): every link the record holds of how it came to be — the
 * conversations, Helix's asks and answers, the pain versions, EdrakQi's moves and what caused each, the contests and
 * rulings, the decisions and the evidence they cite, the assemblies, gaps and gate verdicts, the blueprint versions and
 * the build requests — in time order, each with what caused it; and the check Architecture's audit reads it by: which
 * links have a cause that is missing or that resolves nowhere ("broken links").
 *
 * <p>The links come from {@link ManufacturingChainContributor}s, every one asked; the chain merges what two give for the
 * same link. A person reads it (never an agent); a link whose record is classified above the reader's clearance keeps
 * its references and withholds its summary.
 */
@Service
public class ManufacturingChain {

    public static final String ACTION_READ = "MANUFACTURING_CHAIN_READ";
    public static final String EVIDENCE_FORMAT = "edrak.manufacturing-chain.evidence/1";

    /** Why a link is broken. */
    public static final String MISSING_CAUSE = "MISSING_CAUSE";
    public static final String UNRESOLVED = "UNRESOLVED";
    public static final String UNKNOWN_KIND = "UNKNOWN_KIND";

    private static final Pattern SESSION = Pattern.compile("^SES-[0-9]{8}$");

    /** One link as the API serves it. */
    public record Link(int n, String at, String kind, String ref, Long version, String summary, List<String> causedBy,
                       String sessionRef, String turn, String actorType, boolean withheld) {
    }

    /** A cause of a link that resolves nowhere, or a link with none that needs one. */
    public record Broken(String kind, String ref, Long version, String at, String cause, String reason) {
    }

    /** A cause that is on the record but another experience's (ADR-103 G, audit D-8). */
    public static final String OUTSIDE_SUBJECT = "OUTSIDE_SUBJECT";

    /** The steps of manufacturing, in their causal order, that {@link Check#endToEnd()} requires (ADR-103 G). */
    public static final List<String> STEPS = List.of("pain", "helix", "assessment", "hypothesis", "move", "answer",
            "authority", "design", "gate", "blueprint");

    /**
     * The audit's yardstick: how many causes the chain names, how many resolve, and which do not.
     *
     * @param complete    every named cause resolves — within this experience's chain, at the version named — and every
     *                    link that needs a cause has one: the chain is causally closed. It does not say manufacturing
     *                    happened end to end
     * @param endToEnd    every step of {@link #STEPS} is on the chain (ADR-103 G, audit D-8): the pain, Helix, an
     *                    assessment or evidence stance, a hypothesis set, a move, an answer, a person's authority on
     *                    the pain, a design alternative, the gate's verdict whose full standing completes
     *                    manufacturing, and a blueprint issued on that verdict
     * @param missingSteps the steps of {@link #STEPS} absent, in order; empty when {@code endToEnd}
     */
    public record Check(int links, int causes, int resolved, int broken, boolean complete, List<Broken> brokenLinks,
                        boolean endToEnd, List<String> missingSteps) {

        /** A check with the steps not read. */
        public Check(int links, int causes, int resolved, int broken, boolean complete, List<Broken> brokenLinks) {
            this(links, causes, resolved, broken, complete, brokenLinks, false, STEPS);
        }
    }

    /** The chain as the API serves it. */
    public record Chain(String experience, String session, List<String> sessions, Map<String, Integer> kinds,
                        List<Link> links, Check chain) {
    }

    private final JdbcTemplate jdbc;
    private final ExperienceLifecycleService experiences;
    private final ExperienceVersionRepository versions;
    private final RecordRefs record;
    private final AuditService audit;
    private final ObjectProvider<ManufacturingChainContributor> contributors;
    /** ADR-103 G: the gate's verdicts and their full standing, for the end-to-end check's gate step. */
    private ObjectProvider<com.isc.edrak.aspectauthority.gate.ConstitutionalGateVerdicts> gateVerdicts;
    private ObjectProvider<com.isc.edrak.aspectauthority.gate.GateStandings> gateStandings;

    @org.springframework.beans.factory.annotation.Autowired
    void setGate(ObjectProvider<com.isc.edrak.aspectauthority.gate.ConstitutionalGateVerdicts> gateVerdicts,
                 ObjectProvider<com.isc.edrak.aspectauthority.gate.GateStandings> gateStandings) {
        this.gateVerdicts = gateVerdicts;
        this.gateStandings = gateStandings;
    }

    public ManufacturingChain(JdbcTemplate jdbc, ExperienceLifecycleService experiences,
                              ExperienceVersionRepository versions, RecordRefs record, AuditService audit,
                              ObjectProvider<ManufacturingChainContributor> contributors) {
        this.jdbc = jdbc;
        this.experiences = experiences;
        this.versions = versions;
        this.record = record;
        this.audit = audit;
        this.contributors = contributors;
    }

    // ── reading ───────────────────────────────────────────────────────────

    /**
     * The chain of the experience, as a person reads it.
     *
     * @param session only the links of this conversation (SES-…), and the check over them; null for all
     */
    @Transactional(readOnly = true)
    public Chain read(String reference, String session, CallerIdentity caller) {
        if (caller.isAgent()) {
            throw new RefusedException("CHAIN_IS_FOR_PEOPLE", 403,
                    "The manufacturing chain is read by a person reviewing how an experience was made, not by an agent.",
                    "Read the experience and its blueprint; they carry what an agent is given.");
        }
        if (session != null && !SESSION.matcher(session.strip()).matches()) {
            throw new RefusedException("NOT_A_SESSION", 400, "session is a SES- reference; got " + session + ".",
                    "Leave it out for the whole chain.");
        }
        var e = experiences.require(reference);
        if (!readable(e, caller)) {
            throw new ExperienceNotFoundException(reference);
        }
        var subject = subject(e);
        var all = links(subject);
        var check = check(all, subject);
        var missing = missingSteps(all, e.getPublicId());
        var only = session == null ? null : session.strip();
        var shown = only == null ? all : all.stream().filter(l -> only.equals(l.sessionRef())).toList();
        var shownKeys = new HashSet<String>();
        shown.forEach(l -> shownKeys.add(brokenKey(l.kind(), l.ref(), l.version(), l.at() == null ? null : l.at().toString())));
        var broken = only == null ? check.brokenLinks() : check.brokenLinks().stream()
                .filter(b -> shownKeys.contains(brokenKey(b.kind(), b.ref(), b.version(), b.at()))).toList();
        var causes = shown.stream().mapToInt(l -> l.causedBy().size()).sum();
        var brokenCount = broken.size();
        var view = new ArrayList<Link>();
        var kinds = new TreeMap<String, Integer>();
        for (var l : shown) {
            var withheld = l.classification() != null && !caller.mayRead(l.classification());
            view.add(new Link(view.size() + 1, l.at() == null ? null : l.at().toString(), l.kind(), l.ref(), l.version(),
                    withheld ? null : l.summary(), l.causedBy(), l.sessionRef(), l.turn(), l.actorType(), withheld));
            kinds.merge(l.kind(), 1, Integer::sum);
        }
        var result = new Chain(e.getPublicId(), only, subject.sessions(), kinds, view,
                new Check(shown.size(), causes, causes - (int) broken.stream().filter(b -> b.cause() != null).count(),
                        brokenCount, brokenCount == 0, broken, missing.isEmpty(), missing));
        var detail = new LinkedHashMap<String, Object>();
        detail.put("links", view.size());
        detail.put("broken", brokenCount);
        if (only != null) {
            detail.put("session", only);
        }
        audit.recordRead(caller, ACTION_READ, AuditService.OBJECT_EXPERIENCE_VERSION, null, e.getPublicId(), null, detail);
        return result;
    }

    /**
     * The chain as a flat evidence pack: one row per link, one per broken link, the counts, and what it was read from —
     * what an auditor keeps beside the blueprint.
     */
    public Map<String, Object> evidence(Chain chain) {
        var pack = new LinkedHashMap<String, Object>();
        pack.put("format", EVIDENCE_FORMAT);
        pack.put("experience", chain.experience());
        pack.put("session", chain.session());
        pack.put("sessions", chain.sessions());
        pack.put("counts", chain.kinds());
        pack.put("links", chain.links().stream().map(l -> {
            var m = new LinkedHashMap<String, Object>();
            m.put("n", l.n());
            m.put("at", l.at());
            m.put("kind", l.kind());
            m.put("ref", l.ref());
            m.put("version", l.version());
            m.put("causedBy", String.join(" ", l.causedBy()));
            m.put("sessionRef", l.sessionRef());
            m.put("turn", l.turn());
            m.put("actorType", l.actorType());
            m.put("summary", l.summary());
            return m;
        }).toList());
        pack.put("brokenLinks", chain.chain().brokenLinks());
        var check = new LinkedHashMap<String, Object>();
        check.put("links", chain.chain().links());
        check.put("causes", chain.chain().causes());
        check.put("resolved", chain.chain().resolved());
        check.put("broken", chain.chain().broken());
        check.put("complete", chain.chain().complete());
        check.put("endToEnd", chain.chain().endToEnd());
        check.put("missingSteps", chain.chain().missingSteps());
        pack.put("check", check);
        return pack;
    }

    // ── for the blueprint ─────────────────────────────────────────────────

    /**
     * What a blueprint's provenance is drawn from (ADR-100 part D): the subject, and every link of the kinds the
     * parallel parts contribute ({@link ChainLink#PROVENANCE_KINDS}). Record-wide: no reader's clearance applies, and
     * nothing in it is anyone's words.
     */
    @Transactional(readOnly = true)
    public Provenance provenanceOf(Experience e) {
        var subject = subject(e);
        var contributed = new ArrayList<ChainLink>();
        contributors.orderedStream().forEach(c -> {
            var links = c.links(subject);
            if (links != null) {
                links.stream().filter(l -> ChainLink.PROVENANCE_KINDS.contains(l.kind())).forEach(contributed::add);
            }
        });
        return new Provenance(subject, merge(contributed));
    }

    /** The subject and the contributed links of the provenance kinds. */
    public record Provenance(ChainSubject subject, List<ChainLink> contributed) {
    }

    // ── the subject ───────────────────────────────────────────────────────

    /** What the chain is about: the experience and the records the record ties to it. */
    public ChainSubject subject(Experience e) {
        var exp = e.getPublicId();
        var id = e.getId();
        var areas = new TreeSet<String>(jdbc.queryForList(
                "select distinct unnest(domain_codes) from experience_version where experience_id = ?", String.class, id));
        var pains = new TreeSet<String>(jdbc.queryForList("""
                select p.public_id from pain_relationship r join pain p on p.id = r.pain_id
                 where r.experience_id = ? and r.state in ('PROPOSED', 'CONFIRMED')
                union select pain_public_id from pain_observation where experience_ref = ?""", String.class, id, exp));
        var painArray = array(pains);
        var enrichments = new TreeSet<String>(jdbc.queryForList("""
                select public_id from enrichment_request
                 where experience_id = ? or (input ->> 'painRef') = any(?)""", String.class, id, painArray));
        var suggestions = new TreeSet<String>(jdbc.queryForList("""
                select public_id from helix_suggestion
                 where experience_ref = ? or enrichment_ref = any(?) or (detail ->> 'aboutPain') = any(?)
                    or legacy_object_ref = any(?)""", String.class, exp, array(enrichments), painArray,
                array(List.of(exp))));
        var relevant = new LinkedHashSet<String>();
        relevant.add(exp);
        relevant.addAll(pains);
        relevant.addAll(enrichments);
        relevant.addAll(suggestions);
        var relevantArray = array(relevant);
        var sessions = new TreeSet<String>();
        sessions.addAll(jdbc.queryForList("""
                select session_public_id from pain_observation where pain_public_id = any(?) or experience_ref = ?
                union select substring(v.origin_ref from 'SES-[0-9]{8}') from pain p join pain_version v on v.pain_id = p.id
                 where p.public_id = any(?) and v.origin_ref ~ 'SES-[0-9]{8}'
                union select input ->> 'sessionRef' from enrichment_request where public_id = any(?)
                   and input ->> 'sessionRef' is not null
                union select session_public_id from helix_suggestion_outcome where suggestion_public_id = any(?)
                   and session_public_id is not null
                union select session_public_id from move_retirement
                 where jsonb_exists_any(refs, ?) or outcome_ref = any(?)""", String.class,
                painArray, exp, painArray, array(enrichments), array(suggestions), relevantArray, relevantArray));
        sessions.addAll(jdbc.queryForList("""
                select distinct s.public_id from agent_session_event e join agent_session s on s.id = e.session_id
                 where e.event_type = 'EDRAKQI_TURN' and exists (
                       select 1 from jsonb_array_elements(case jsonb_typeof(e.payload -> 'moves')
                                                              when 'array' then e.payload -> 'moves' else '[]'::jsonb end) m
                        where jsonb_typeof(m -> 'refs') = 'array' and jsonb_exists_any(m -> 'refs', ?))""",
                String.class, (Object) relevantArray));
        sessions.removeIf(s -> s == null || !SESSION.matcher(s).matches());
        if (!sessions.isEmpty()) {
            // A test run is withdrawn, not judged (V126): it is not in any chain.
            var tests = new HashSet<>(jdbc.queryForList("select public_id from agent_session where public_id = any(?) "
                    + "and test_run_at is not null", String.class, (Object) array(sessions)));
            sessions.removeAll(tests);
        }
        return new ChainSubject(exp, id, List.copyOf(areas), List.copyOf(pains), List.copyOf(enrichments),
                List.copyOf(suggestions), List.copyOf(sessions));
    }

    // ── the links ─────────────────────────────────────────────────────────

    /** Every contributor's links, merged and in time order. */
    List<ChainLink> links(ChainSubject subject) {
        var all = new ArrayList<ChainLink>();
        contributors.orderedStream().forEach(c -> {
            var links = c.links(subject);
            if (links != null) {
                all.addAll(links);
            }
        });
        return merge(all);
    }

    /** One link per kind, ref, version, session, turn and moment; their causes joined; in time order. */
    static List<ChainLink> merge(List<ChainLink> links) {
        var byKey = new LinkedHashMap<String, ChainLink>();
        for (var l : links) {
            var key = identity(l);
            var held = byKey.get(key);
            if (held == null) {
                byKey.put(key, l);
            } else {
                var causes = new ArrayList<>(held.causedBy());
                causes.addAll(l.causedBy());
                byKey.put(key, new ChainLink(held.at(), held.kind(), held.ref(), held.version(),
                        held.summary() == null ? l.summary() : held.summary(), causes, held.sessionRef(), held.turn(),
                        held.actorType(), stricter(held.classification(), l.classification())));
            }
        }
        var out = new ArrayList<>(byKey.values());
        out.sort(Comparator.comparing(ChainLink::at, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(ChainLink::kind).thenComparing(ChainLink::ref)
                .thenComparing(l -> l.version() == null ? 0L : l.version()));
        return out;
    }

    private static String brokenKey(String kind, String ref, Long version, String at) {
        return kind + "|" + ref + "|" + version + "|" + at;
    }

    private static String identity(ChainLink l) {
        return l.kind() + "|" + l.ref() + "|" + l.version() + "|" + l.sessionRef() + "|" + l.turn() + "|" + l.at();
    }

    private static Classification stricter(Classification a, Classification b) {
        if (a == null) {
            return b;
        }
        return b == null || a.isAtLeastAsSensitiveAs(b) ? a : b;
    }

    // ── the check ─────────────────────────────────────────────────────────

    /**
     * Each link's causes, resolved: against the chain's own links first (a ref, or a ref at a version), then the
     * record, then the contributors. A link with no cause that is not where a chain begins is broken too.
     */
    Check check(List<ChainLink> links) {
        return check(links, null);
    }

    /** @param subject the chain's own subject: causes of a kind that belongs to an experience resolve only within it */
    Check check(List<ChainLink> links, ChainSubject subject) {
        var refs = new HashSet<String>();
        var keys = new HashSet<String>();
        for (var l : links) {
            refs.add(l.ref());
            keys.add(l.key());
        }
        var memo = new HashMap<String, String>(); // cause → "" when it resolves, else why not
        var broken = new ArrayList<Broken>();
        var causes = 0;
        for (var l : links) {
            if (l.causedBy().isEmpty()) {
                if (!l.root()) {
                    broken.add(new Broken(l.kind(), l.ref(), l.version(), l.at() == null ? null : l.at().toString(),
                            null, MISSING_CAUSE));
                }
                continue;
            }
            for (var c : l.causedBy()) {
                causes++;
                var reason = memo.computeIfAbsent(c, x -> {
                    var why = resolve(x, refs, keys, subject);
                    return why == null ? "" : why;
                });
                if (!reason.isEmpty()) {
                    broken.add(new Broken(l.kind(), l.ref(), l.version(), l.at() == null ? null : l.at().toString(), c,
                            reason));
                }
            }
        }
        return new Check(links.size(), causes, causes - (int) broken.stream().filter(b -> b.cause() != null).count(),
                broken.size(), broken.isEmpty(), broken);
    }

    /** Null when the cause resolves; else why not. */
    private String resolve(String cause, Set<String> refs, Set<String> keys, ChainSubject subject) {
        if (keys.contains(cause) || refs.contains(cause)) {
            return null;
        }
        var found = subject == null ? record.find(cause) : record.find(cause, subject);
        if (found == RecordRefs.Found.YES) {
            return null;
        }
        if (found == RecordRefs.Found.OUTSIDE) {
            return OUTSIDE_SUBJECT;
        }
        var contributed = contributors.orderedStream().anyMatch(c -> c.resolves(cause));
        if (contributed) {
            return null;
        }
        return found == RecordRefs.Found.UNKNOWN ? UNKNOWN_KIND : UNRESOLVED;
    }

    // ── end to end (ADR-103 G) ────────────────────────────────────────────

    private static final Pattern SESSION_EVENT = Pattern.compile("^SES-[0-9]{8}/e[0-9]+$");

    /**
     * Which of {@link #STEPS} the chain lacks, in order (audit D-8). The gate step is the latest verdict on the
     * experience whose full standing completes manufacturing ({@link com.isc.edrak.aspectauthority.gate.GateStandings});
     * the blueprint step is a blueprint version caused by that very verdict.
     */
    List<String> missingSteps(List<ChainLink> links, String experienceRef) {
        var present = new java.util.HashSet<String>();
        for (var l : links) {
            switch (l.kind()) {
                case ChainLink.PAIN_VERSION, ChainLink.PAIN_CONFIRMED -> present.add("pain");
                case ChainLink.HELIX_ASK, ChainLink.HELIX_ANSWER, ChainLink.HELIX_SUGGESTION -> present.add("helix");
                case ChainLink.CHALLENGE_ASSESSMENT, ChallengeChainContributor.EVIDENCE_STANCE -> present.add("assessment");
                case HypothesisChainContributor.HYPOTHESIS_SET -> present.add("hypothesis");
                case ChainLink.MOVE -> present.add("move");
                case ChainLink.PAIN_REAFFIRMATION -> present.add("answer");
                case ChainLink.DESIGN_ALTERNATIVE -> present.add("design");
                default -> { }
            }
            if (ChainLink.PAIN_VERSION.equals(l.kind()) && l.causedBy().stream().anyMatch(c -> SESSION_EVENT.matcher(c).matches())) {
                present.add("answer"); // a pain worded anew by the answer to a move
            }
            if ("PERSON".equals(l.actorType()) && (ChainLink.PAIN_CONFIRMED.equals(l.kind())
                    || ChainLink.CORE_RULING.equals(l.kind()) || ChainLink.CONTEST_DECISION.equals(l.kind()))) {
                present.add("authority");
            }
        }
        var completing = completingVerdict(experienceRef);
        if (completing != null) {
            present.add("gate");
            if (links.stream().anyMatch(l -> ChainLink.BLUEPRINT_VERSION.equals(l.kind())
                    && l.causedBy().contains(completing))) {
                present.add("blueprint");
            }
        }
        return STEPS.stream().filter(s -> !present.contains(s)).toList();
    }

    /** The latest gate verdict on the experience when its full standing completes manufacturing; else null. */
    private String completingVerdict(String experienceRef) {
        var verdicts = gateVerdicts.getIfAvailable();
        var standings = gateStandings.getIfAvailable();
        if (verdicts == null || standings == null) {
            return null;
        }
        var latest = verdicts.latest(experienceRef).orElse(null);
        if (latest == null || !latest.passed()) {
            return null;
        }
        var standing = standings.standing(latest);
        return standing != null && standing.completes() ? latest.id() : null;
    }

    // ── who may read ──────────────────────────────────────────────────────

    private boolean readable(Experience e, CallerIdentity caller) {
        return versions.findByExperienceIdOrderByVersionAsc(e.getId()).stream()
                .anyMatch(v -> caller.mayRead(v.getClassification())
                        && (v.getState() != LifecycleState.PROPOSED || caller.mayReadProposals()));
    }
}
