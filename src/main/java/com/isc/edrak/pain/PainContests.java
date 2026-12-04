package com.isc.edrak.pain;

import com.isc.edrak.accounts.ConsoleAccounts;
import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.OwnProposals;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.governance.ValidationDecision;
import com.isc.edrak.governance.ValidationRecord;
import com.isc.edrak.governance.ValidationRecordRepository;
import com.isc.edrak.manufacturing.AreaExperts;
import com.isc.edrak.observability.CorrelationId;
import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Contested pains and a person's ruling on which pain is core (ADR-090 amendments 2 and 3; ADR-095 §3 and §6.3).
 *
 * <p><strong>A contest</strong> is one contradiction of a confirmed pain version, kept beside it and shown with it
 * until it is decided. Helix raises one when its weighing says the pain is not real or not core
 * ({@link #openFromHelix}, after every weighing and every confirmation, and once over the record by an administrator's
 * {@link #backfill}); a person — a peer or an expert, never an agent — raises one in their own words ({@link #raise}).
 * A later weighing never closes it. The person who raised it may withdraw it ({@link #withdraw}).
 *
 * <p><strong>Two acts close it</strong> (amendment 3; ADR-095 §3, "Helix contradicts an expert: the expert decides and
 * must answer the contradiction"). The pain's expert answers it ({@link #respond}): a live named {@code area_expert} of
 * the pain's area or, where the area has none, the person who confirmed the contested version; never an agent, never
 * the raiser. AGREE accepts the challenge, DISAGREE stands by the pain; the contest is then RESPONDED, and the expert may
 * amend the answer until it is decided. A second person decides it ({@link #decide}): one holding
 * {@code edrak.validate} and confirming authority over the area who is not the responder, not the raiser and not the
 * contested version's proposer (their own agent included, {@link OwnProposals#isOwn}). UPHELD, the pain stands;
 * OVERTURNED, the contest wins and is recorded, and the pain itself changes only when a person rejects or supersedes it
 * through the ordinary path. The decision needs the response first, unless {@link #RESPONSE_WINDOW} passed without one.
 * A RESPONDED contest for which nobody else known holds that authority is shown AWAITING_PEER ("authority missing").
 * The decision is a decision on the record ({@code validation_record}, {@link #OBJECT_PAIN_CONTEST}), so its evidence
 * is recorded with Helix's position, the expert's response and the peer's rationale.
 *
 * <p>Amendment 2's single act ({@link #resolve}) is kept behind {@code edrak.pain.contest.peer-required}: while true
 * (the default) it refuses with {@link #TWO_ACTS_REQUIRED}; false restores it.
 *
 * <p>Recording and showing a contest is all this does. Whether a contested pain is kept out of the core choice is
 * ADR-095 ruling 3's, pending with Architecture: {@link CorePain} applies it only behind
 * {@code edrak.pain.contested.exclude-from-core}, default false.
 *
 * <p><strong>A core ruling</strong> is a person's decision that a pain is, or is not, core, by someone holding
 * confirming authority over its area (ADR-095 §1: knowledge authority decides which pains are core) who is independent
 * of the pain — not its proposer, nor whose agent filed it, nor whose testimony it records (ADR-103 part A). It applies
 * at once: {@link CorePain} reads the live ruling before Helix's view. The latest ruling supersedes any earlier one. A
 * ruling binds the version it was made on; a material revision put in force after it is unruled ({@link #rulingsOf}).
 */
@Service
public class PainContests {

    private static final Logger log = LoggerFactory.getLogger(PainContests.class);

    public static final String OBJECT_PAIN_CONTEST = "PAIN_CONTEST";
    public static final String OBJECT_PAIN_CORE_RULING = "PAIN_CORE_RULING";
    public static final String ACTION_CONTEST_RAISED = "PAIN_CONTEST_RAISED";
    public static final String ACTION_CONTEST_OPENED_BY_HELIX = "PAIN_CONTEST_OPENED_BY_HELIX";
    public static final String ACTION_CONTEST_RESOLVED = "PAIN_CONTEST_RESOLVED";
    public static final String ACTION_CONTEST_RESPONDED = "PAIN_CONTEST_RESPONDED";
    public static final String ACTION_CONTEST_RESPONSE_AMENDED = "PAIN_CONTEST_RESPONSE_AMENDED";
    public static final String ACTION_CONTEST_DECIDED = "PAIN_CONTEST_DECIDED";
    public static final String ACTION_CONTEST_WITHDRAWN = "PAIN_CONTEST_WITHDRAWN";
    public static final String ACTION_CONTEST_BACKFILL = "PAIN_CONTEST_BACKFILL";
    public static final String ACTION_CORE_RULED = "PAIN_CORE_RULED";
    /** ADR-103 part A (audit B-11): a standing contest closed because the version it contests was superseded. */
    public static final String ACTION_CONTEST_SUPERSEDED = "PAIN_CONTEST_SUPERSEDED";

    /** Who a Helix contest is raised by on the record. */
    public static final String HELIX = "helix";
    /** The system identity that opens Helix's contests. */
    static final String OPENED_BY = "edrakqi-pain-contests";
    /** At most this many evidence references travel with a contest or a response. */
    static final int MOST_EVIDENCE = 20;
    /** At most this many contests in one review listing. */
    static final int MOST_REVIEWED = 500;

    /** How long the expert has to answer before the second person may decide on the record without them. */
    public static final Duration RESPONSE_WINDOW = Duration.ofDays(14);

    /** The refusal codes a caller branches on. */
    public static final String TWO_ACTS_REQUIRED = "TWO_ACTS_REQUIRED";
    /** ADR-103 part A (audit B-3): the pain's proposer, or whose testimony it records, rules on it. */
    public static final String CORE_RULING_NOT_INDEPENDENT = "CORE_RULING_NOT_INDEPENDENT";
    public static final String RESPONSE_REQUIRED = "RESPONSE_REQUIRED";
    public static final String ALREADY_RESPONDED = "ALREADY_RESPONDED";

    /** Who may answer a contest: the area's named experts, or the confirmer where the area has none. */
    public static final String EXPERT_AREA = "AREA_EXPERT";
    public static final String EXPERT_CONFIRMER = "CONFIRMER";

    public enum Source { HELIX, PERSON }

    /** AWAITING_PEER is never stored: it is a RESPONDED contest nobody else may decide, as it is read. */
    public enum State { OPEN, RESPONDED, AWAITING_PEER, UPHELD, OVERTURNED, WITHDRAWN, SUPERSEDED }

    public enum Position { AGREE, DISAGREE }

    /** States a contest still stands in, as stored. */
    private static final Set<String> STORED_STANDING = Set.of(State.OPEN.name(), State.RESPONDED.name());
    /** States a contest still stands in, as shown. */
    private static final Set<String> STANDING = Set.of(State.OPEN.name(), State.RESPONDED.name(),
            State.AWAITING_PEER.name());

    /** The expert's answer: AGREE (the challenge is right) or DISAGREE (the pain stands), why, and on what. */
    public record Response(String by, String byFunction, Instant at, String position, String text,
                           List<String> evidence) {

        public Response {
            evidence = evidence == null ? List.of() : List.copyOf(evidence);
        }
    }

    /** The second person's decision, why, and whether it was taken without the expert's answer. */
    public record Decision(String by, String byFunction, Instant at, String outcome, String rationale,
                           boolean withoutResponse) {
    }

    /**
     * Where a standing contest waits, as it is read: who may answer it ({@code experts}, named by
     * {@code expertSource}), until when, how many second persons known could decide it, what it waits for in words,
     * and — for the person reading — which acts are theirs. A closed contest waits for nothing.
     */
    public record Standing(String expertSource, List<String> experts, Instant respondBy, int peers,
                           String waitingFor, boolean mayRespond, boolean mayDecide, boolean mayResolve) {

        static final Standing CLOSED = new Standing(null, List.of(), null, 0, null, false, false, false);

        public Standing {
            experts = experts == null ? List.of() : List.copyOf(experts);
        }
    }

    /** One contest, as the record holds it; {@code state} as it is shown (AWAITING_PEER included). */
    public record Contest(String ref, String painRef, long painVersion, String areaCode, String source,
                          String raisedBy, String raisedByFunction, String enrichmentRef, String reason,
                          List<String> evidence, String state, String resolvedBy, String resolvedByFunction,
                          Instant resolvedAt, String resolution, Instant openedAt, Response response,
                          Decision decision, Standing standing) {

        public Contest {
            evidence = evidence == null ? List.of() : List.copyOf(evidence);
            standing = standing == null ? Standing.CLOSED : standing;
        }

        /** Still standing: OPEN, RESPONDED or AWAITING_PEER. */
        public boolean open() {
            return STANDING.contains(state);
        }
    }

    /** A person's ruling that a pain is, or is not, core. */
    public record CoreRuling(String ref, String painRef, long painVersion, boolean core, String reason,
                             String ruledBy, String ruledByFunction, Instant ruledAt) {

        /** On what authority it was ruled (ADR-103 amendment 2): a person's, or Helix's weighing. */
        public String basis() {
            return ConfirmationBasis.of(ruledByFunction);
        }
    }

    /** What the administrator's backfill did. */
    public record Backfill(int examined, int opened, List<String> contests) {

        public Backfill {
            contests = contests == null ? List.of() : List.copyOf(contests);
        }
    }

    /** One expert's answers over the contests listed, and how the second person decided the ones they answered. */
    public record ExpertTally(String expert, int responded, int agreed, int disagreed, int upheld, int overturned,
                              int undecided) {
    }

    /** One second person's decisions over the contests listed. */
    public record DeciderTally(String decider, int upheld, int overturned, int withoutResponse) {
    }

    /** The contests listed for review, with the outcomes per expert and per decider (grant review reads it). */
    public record Review(List<Contest> contests, List<ExpertTally> experts, List<DeciderTally> deciders) {

        public Review {
            contests = contests == null ? List.of() : List.copyOf(contests);
            experts = experts == null ? List.of() : List.copyOf(experts);
            deciders = deciders == null ? List.of() : List.copyOf(deciders);
        }
    }

    /** One stored contest with the facts of the version it contests. */
    private record Row(UUID id, String ref, String painRef, long painVersion, String source, String raisedBy,
                       String raisedByFunction, String enrichmentRef, String reason, List<String> evidence,
                       String state, String resolvedBy, String resolvedByFunction, Instant resolvedAt,
                       String resolution, Instant openedAt, Response response, Decision decision, UUID versionId,
                       String areaCode, String proposedBy, String validatedBy, String classification) {

        boolean standing() {
            return STORED_STANDING.contains(state);
        }

        Instant respondBy() {
            return openedAt.plus(RESPONSE_WINDOW);
        }
    }

    private final JdbcTemplate jdbc;
    private final PainRegister register;
    private final AuthorityService authority;
    private final AuditService audit;
    private final ObjectMapper json;
    private final Clock clock;
    private final AreaExperts experts;
    private final OwnProposals own;
    private final ContestPeers peers;
    private final ValidationRecordRepository validations;
    private final boolean peerRequired;

    /** Who holds domain authority in an area (ADR-103 amendment 2, Q1/Q2); absent where no context wires it. */
    private DomainAuthority domainAuthority;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setDomainAuthority(DomainAuthority domainAuthority) {
        this.domainAuthority = domainAuthority;
    }

    /** Says a core ruling was recorded ({@link PainRuledCore}); absent in narrow wiring. */
    private org.springframework.context.ApplicationEventPublisher events;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setEvents(org.springframework.context.ApplicationEventPublisher events) {
        this.events = events;
    }

    private void ruled(String painRef, long version, boolean core) {
        if (events != null) {
            events.publishEvent(new PainRuledCore(painRef, version, core));
        }
    }
    /** ADR-103 part A (audit A-1): whether Helix's weighing alone opens a contest; default false. */
    private volatile boolean helixWeightOpens;
    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.challenge.EvidenceStances> stances;

    public PainContests(JdbcTemplate jdbc, PainRegister register, AuthorityService authority, AuditService audit,
                        ObjectMapper json, Clock clock, AreaExperts experts, OwnProposals own, ContestPeers peers,
                        ValidationRecordRepository validations, PainProperties properties) {
        this.jdbc = jdbc;
        this.register = register;
        this.authority = authority;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
        this.experts = experts;
        this.own = own;
        this.peers = peers;
        this.validations = validations;
        this.peerRequired = properties == null || properties.contestPeerRequired();
        this.helixWeightOpens = properties != null && properties.helixWeightOpensContest();
    }

    /**
     * Whether Helix's PAIN_WEIGHT alone opens a contest ({@code edrak.pain.contest-from-helix-weight}, default false;
     * ADR-103 part A). Off, Helix's view stays on the pain as advice ({@link PainHelixWeights}) and only a person opens
     * a contest.
     */
    public boolean helixWeightOpensContest() {
        return helixWeightOpens;
    }

    /** For tests: the switch, as {@code EDRAK_PAIN_CONTEST_FROM_HELIX_WEIGHT} sets it; the value it had. */
    boolean helixWeightOpensContest(boolean on) {
        var was = helixWeightOpens;
        helixWeightOpens = on;
        return was;
    }

    /** ADR-102 part B: what a challenge's evidence comes to is read from its validated stances. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setStances(org.springframework.beans.factory.ObjectProvider<com.isc.edrak.challenge.EvidenceStances>
                                   stances) {
        this.stances = stances;
    }

    /** Whether a contest is closed in two acts (the default) rather than amendment 2's single act. */
    public boolean peerRequired() {
        return peerRequired;
    }

    // =========================================================================
    // reads
    // =========================================================================

    /** The contest's columns, with the contested version's own facts (its id, area, proposer, confirmer). */
    private static final String CONTEST_COLUMNS = """
            c.id, c.public_id, c.pain_public_id, c.pain_version, c.source, c.raised_by, c.raised_by_function,
            c.enrichment_ref, c.reason, c.evidence::text as evidence, c.state, c.resolved_by, c.resolved_by_function,
            c.resolved_at, c.resolution, c.opened_at, c.responded_by, c.responded_by_function, c.responded_at,
            c.position, c.response, c.response_evidence::text as response_evidence, c.decided_by,
            c.decided_by_function, c.decided_at, c.rationale, c.decided_without_response,
            v.id as version_id, v.area_code, v.proposed_by, v.validated_by, v.classification""";

    private static final String CONTEST_FROM = " from pain_contest c "
            + "join pain_version v on v.pain_id = c.pain_id and v.version = c.pain_version ";

    /** Every contest of a pain the caller may read, standing first, then newest first; with the caller's acts. */
    @Transactional(readOnly = true)
    public List<Contest> of(String painRef, CallerIdentity caller) {
        var pain = register.require(painRef, caller).getPain();
        var cache = new HashMap<String, List<ContestPeers.Candidate>>();
        return rowsOf(pain.getPublicId()).stream().map(r -> shown(r, caller, cache)).toList();
    }

    /** Every contest of a pain, standing first, then newest first. For a reader that already read the pain. */
    public List<Contest> contestsOf(String painRef) {
        var cache = new HashMap<String, List<ContestPeers.Candidate>>();
        return rowsOf(painRef).stream().map(r -> shown(r, null, cache)).toList();
    }

    private List<Row> rowsOf(String painRef) {
        return jdbc.query("select " + CONTEST_COLUMNS + CONTEST_FROM + "where c.pain_public_id = ? "
                        + "order by (c.state in ('OPEN', 'RESPONDED')) desc, c.opened_at desc, c.public_id desc",
                (rs, n) -> row(rs), painRef);
    }

    /** The standing contests (PCT-; OPEN or RESPONDED) of each pain that has one; a pain with none is absent. */
    public Map<String, List<String>> openOf(Collection<String> painRefs) {
        var out = new LinkedHashMap<String, List<String>>();
        if (painRefs == null || painRefs.isEmpty()) {
            return out;
        }
        jdbc.query("""
                        select pain_public_id, public_id from pain_contest
                        where state in ('OPEN', 'RESPONDED') and pain_public_id = any(?)
                        order by pain_public_id, public_id""",
                rs -> {
                    out.computeIfAbsent(rs.getString(1), k -> new ArrayList<>()).add(rs.getString(2));
                }, (Object) painRefs.toArray(String[]::new));
        return out;
    }

    /** How a pain stands contested: its standing contests (PCT-) and how many were decided or withdrawn. */
    public record Summary(List<String> open, int closed) {

        public static final Summary NONE = new Summary(List.of(), 0);

        public Summary {
            open = open == null ? List.of() : List.copyOf(open);
        }

        public boolean contested() {
            return !open.isEmpty();
        }
    }

    /** Each pain's contests, counted; a pain never contested is absent. */
    public Map<String, Summary> summariesOf(Collection<String> painRefs) {
        var open = new LinkedHashMap<String, List<String>>();
        var closed = new LinkedHashMap<String, Integer>();
        if (painRefs == null || painRefs.isEmpty()) {
            return Map.of();
        }
        jdbc.query("""
                        select pain_public_id, public_id, state from pain_contest
                        where pain_public_id = any(?) order by pain_public_id, public_id""",
                rs -> {
                    var pain = rs.getString(1);
                    if (STORED_STANDING.contains(rs.getString(3))) {
                        open.computeIfAbsent(pain, k -> new ArrayList<>()).add(rs.getString(2));
                    } else {
                        closed.merge(pain, 1, Integer::sum);
                    }
                }, (Object) painRefs.toArray(String[]::new));
        var out = new LinkedHashMap<String, Summary>();
        var refs = new LinkedHashSet<String>(open.keySet());
        refs.addAll(closed.keySet());
        refs.forEach(ref -> out.put(ref, new Summary(open.getOrDefault(ref, List.of()), closed.getOrDefault(ref, 0))));
        return out;
    }

    /**
     * The live core ruling of each pain that has one and that binds the version in force; a pain never ruled on, or
     * whose ruling was made on a version since materially revised, is absent (ADR-103 part A; audit B-5).
     *
     * <p>A ruling binds the version it was made on. It still binds a later version in force only when every version
     * put in force after it was a REFINEMENT of the one before (the same claim, narrowed or sharpened, as the expert's
     * answer recorded it, {@code pain_version_cause}); a REVISION, or a new wording with no recorded answer behind it,
     * is a different claim nobody ruled on. A reaffirmation changes no version, so it keeps the ruling. A pain with no
     * version in force keeps the ruling of the version it was made on.
     */
    public Map<String, CoreRuling> rulingsOf(Collection<String> painRefs) {
        var out = new LinkedHashMap<String, CoreRuling>();
        if (painRefs == null || painRefs.isEmpty()) {
            return out;
        }
        jdbc.query("""
                        select r.public_id, r.pain_public_id, r.pain_version, r.core, r.reason, r.ruled_by,
                               r.ruled_by_function, r.ruled_at
                        from pain_core_ruling r
                        where r.superseded_at is null and r.pain_public_id = any(?)
                          and not exists (
                              select 1 from pain_version v
                              where v.pain_id = r.pain_id and v.version > r.pain_version
                                and v.state in ('CONFIRMED', 'SUPERSEDED')
                                and v.version <= coalesce((select max(f.version) from pain_version f
                                                           where f.pain_id = r.pain_id and f.state = 'CONFIRMED'),
                                                          r.pain_version)
                                and not exists (select 1 from pain_version_cause c
                                                where c.pain_version_id = v.id and c.kind = 'REFINEMENT'))""",
                rs -> {
                    out.put(rs.getString(2), new CoreRuling(rs.getString(1), rs.getString(2), rs.getLong(3),
                            rs.getBoolean(4), rs.getString(5), rs.getString(6), rs.getString(7),
                            rs.getTimestamp(8).toInstant()));
                }, (Object) painRefs.toArray(String[]::new));
        return out;
    }

    /**
     * Whether the pain's live ruling, if any, was made on an earlier version than the one in force and no longer binds
     * it: the ruling as recorded, for a reader that says why the pain is unruled now. Empty when the pain has no live
     * ruling or its ruling binds.
     */
    public Optional<CoreRuling> staleRulingOf(String painRef) {
        if (painRef == null || rulingOf(painRef).isPresent()) {
            return Optional.empty();
        }
        var rows = jdbc.query("""
                        select public_id, pain_public_id, pain_version, core, reason, ruled_by, ruled_by_function,
                               ruled_at
                        from pain_core_ruling where superseded_at is null and pain_public_id = ?""",
                (rs, n) -> new CoreRuling(rs.getString(1), rs.getString(2), rs.getLong(3), rs.getBoolean(4),
                        rs.getString(5), rs.getString(6), rs.getString(7), rs.getTimestamp(8).toInstant()),
                painRef.strip());
        return rows.stream().findFirst();
    }

    /** The live core ruling of a pain, if a person recorded one. */
    public Optional<CoreRuling> rulingOf(String painRef) {
        return Optional.ofNullable(rulingsOf(List.of(painRef)).get(painRef));
    }

    /**
     * The contests for review (ADR-095 §3: "outcomes feed grant review, never automatic revocation"): in a shown state
     * ({@code state}, any when null), of pains in {@code area} (any when null), opened in [{@code from}, {@code to})
     * (either open-ended when null), that the caller may read; newest first, at most {@value #MOST_REVIEWED}. With, per
     * expert, how they answered and how the contests they answered were decided, and, per second person, how they
     * decided. Read-only: nothing here grants, revokes or changes anything.
     */
    @Transactional(readOnly = true)
    public Review review(String state, String area, Instant from, Instant to, CallerIdentity caller) {
        if (caller == null || !caller.hasScope(CallerIdentity.SCOPE_READ)) {
            throw new NotAuthorizedException("Reading contests needs the %s scope."
                    .formatted(CallerIdentity.SCOPE_READ));
        }
        State wanted = null;
        if (state != null && !state.isBlank()) {
            try {
                wanted = State.valueOf(state.strip().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException unknown) {
                throw new IllegalArgumentException("A contest is OPEN, RESPONDED, AWAITING_PEER, UPHELD, OVERTURNED or "
                        + "WITHDRAWN, not " + state + ".");
            }
        }
        var sql = new StringBuilder("select " + CONTEST_COLUMNS + CONTEST_FROM + "where true");
        var args = new ArrayList<Object>();
        if (wanted != null) {
            sql.append(" and c.state = ?");
            args.add(wanted == State.AWAITING_PEER ? State.RESPONDED.name() : wanted.name());
        }
        if (area != null && !area.isBlank()) {
            sql.append(" and lower(v.area_code) = lower(?)");
            args.add(area.strip());
        }
        if (from != null) {
            sql.append(" and c.opened_at >= ?");
            args.add(Timestamp.from(from));
        }
        if (to != null) {
            sql.append(" and c.opened_at < ?");
            args.add(Timestamp.from(to));
        }
        sql.append(" order by c.opened_at desc, c.public_id desc limit ").append(MOST_REVIEWED);
        var cache = new HashMap<String, List<ContestPeers.Candidate>>();
        var filter = wanted;
        var listed = jdbc.query(sql.toString(), (rs, n) -> row(rs), args.toArray()).stream()
                .filter(r -> caller.mayRead(classification(r.classification())))
                .map(r -> shown(r, caller, cache))
                .filter(c -> filter == null || filter.name().equals(c.state()))
                .toList();
        var byExpert = new TreeMap<String, int[]>();
        var byDecider = new TreeMap<String, int[]>();
        for (var c : listed) {
            if (c.response() != null) {
                var t = byExpert.computeIfAbsent(c.response().by(), k -> new int[6]);
                t[0]++;
                t[Position.AGREE.name().equals(c.response().position()) ? 1 : 2]++;
                if (c.decision() == null) {
                    t[5]++;
                } else {
                    t[State.UPHELD.name().equals(c.decision().outcome()) ? 3 : 4]++;
                }
            }
            if (c.decision() != null) {
                var t = byDecider.computeIfAbsent(c.decision().by(), k -> new int[3]);
                t[State.UPHELD.name().equals(c.decision().outcome()) ? 0 : 1]++;
                if (c.decision().withoutResponse()) {
                    t[2]++;
                }
            }
        }
        return new Review(listed,
                byExpert.entrySet().stream().map(e -> new ExpertTally(e.getKey(), e.getValue()[0], e.getValue()[1],
                        e.getValue()[2], e.getValue()[3], e.getValue()[4], e.getValue()[5])).toList(),
                byDecider.entrySet().stream().map(e -> new DeciderTally(e.getKey(), e.getValue()[0], e.getValue()[1],
                        e.getValue()[2])).toList());
    }

    private static Classification classification(String value) {
        try {
            return value == null ? Classification.RESTRICTED : Classification.valueOf(value);
        } catch (IllegalArgumentException unknown) {
            return Classification.RESTRICTED;
        }
    }

    // =========================================================================
    // where a contest waits
    // =========================================================================

    /** Who may answer the contest: the area's live named experts, else the version's confirmer; never the raiser. */
    private record Experts(String source, List<String> people) {
    }

    private Experts expertsOf(Row r) {
        var named = experts.of(List.of(r.areaCode())).stream().map(AreaExperts.AreaExpert::personSub).distinct()
                .toList();
        if (!named.isEmpty()) {
            return new Experts(EXPERT_AREA, named.stream().filter(p -> !p.equals(r.raisedBy())).toList());
        }
        if (r.validatedBy() == null || r.validatedBy().equals(r.raisedBy())) {
            return new Experts(EXPERT_CONFIRMER, List.of());
        }
        return new Experts(EXPERT_CONFIRMER, List.of(r.validatedBy()));
    }

    /**
     * The people who could decide the contest now: known to hold confirming authority over the area, and none of the
     * responder, the raiser or the contested version's proposer (their own agent included).
     */
    private List<String> peersOf(Row r, Map<String, List<ContestPeers.Candidate>> cache) {
        var candidates = cache.computeIfAbsent(r.areaCode().toLowerCase(Locale.ROOT), a -> peers.holding(a));
        var out = new ArrayList<String>();
        for (var c : candidates) {
            var subject = c.subject();
            if (subject == null || out.contains(subject) || subject.equals(r.raisedBy())
                    || (r.response() != null && subject.equals(r.response().by()))) {
                continue;
            }
            var person = new CallerIdentity(subject, ActorType.HUMAN, null, c.function(), Classification.RESTRICTED,
                    Set.of(CallerIdentity.SCOPE_VALIDATE));
            if (subject.equals(r.proposedBy())
                    || own.isOwn(person, PainRegister.OBJECT_PAIN_VERSION, r.versionId(), r.proposedBy())) {
                continue;
            }
            out.add(subject);
        }
        return out;
    }

    /** The contest as it is shown: its state (AWAITING_PEER where nobody may decide it) and where it waits. */
    private Contest shown(Row r, CallerIdentity caller, Map<String, List<ContestPeers.Candidate>> cache) {
        var state = r.state();
        var standing = Standing.CLOSED;
        if (r.standing()) {
            var who = expertsOf(r);
            var deciders = peersOf(r, cache);
            var responded = r.response() != null;
            var overdue = !responded && !clock.instant().isBefore(r.respondBy());
            if (responded && deciders.isEmpty()) {
                state = State.AWAITING_PEER.name();
            }
            String waitingFor;
            if (responded) {
                waitingFor = deciders.isEmpty()
                        ? "no second person holds authority over %s".formatted(r.areaCode())
                        : "a second person with authority over %s to decide".formatted(r.areaCode());
            } else if (overdue) {
                waitingFor = deciders.isEmpty()
                        ? ("the expert did not answer within %d days, and no second person holds authority over %s")
                        .formatted(RESPONSE_WINDOW.toDays(), r.areaCode())
                        : ("the expert did not answer within %d days: a second person with authority over %s may "
                        + "decide on the record").formatted(RESPONSE_WINDOW.toDays(), r.areaCode());
            } else if (who.people().isEmpty()) {
                waitingFor = ("no expert of %s who did not raise it can answer; after %s a second person with "
                        + "authority over %s may decide on the record").formatted(r.areaCode(), r.respondBy(),
                        r.areaCode());
            } else {
                waitingFor = "the expert's response (%s), until %s".formatted(String.join(", ", who.people()),
                        r.respondBy());
            }
            standing = new Standing(who.source(), who.people(), r.respondBy(), deciders.size(), waitingFor,
                    caller != null && respondRefusal(r, who, caller) == null,
                    caller != null && decideRefusal(r, caller) == null && (responded || overdue),
                    caller != null && !peerRequired && resolveRefusal(r, caller) == null);
        }
        return new Contest(r.ref(), r.painRef(), r.painVersion(), r.areaCode(), r.source(), r.raisedBy(),
                r.raisedByFunction(), r.enrichmentRef(), r.reason(), r.evidence(), state, r.resolvedBy(),
                r.resolvedByFunction(), r.resolvedAt(), r.resolution(), r.openedAt(), r.response(), r.decision(),
                standing);
    }

    // =========================================================================
    // a person's contest
    // =========================================================================

    /**
     * A person contests a confirmed pain, in their own words, with the references it rests on. Any person who may
     * propose and may read the pain: a peer or an expert. Never an agent, never the system.
     */
    @Transactional
    public Contest raise(String painRef, String reason, List<String> evidence, CallerIdentity caller) {
        var current = register.require(painRef, caller);
        var pain = current.getPain();
        if (caller.actorType() != ActorType.HUMAN || !caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            audit.recordDenied(caller, ACTION_CONTEST_RAISED, PainRegister.OBJECT_PAIN_VERSION, current.getId(),
                    pain.getPublicId(), current.getVersion(), Map.of("actorType", caller.actorType().name(),
                            "reason", caller.actorType() != ActorType.HUMAN ? "not a person" : "missing scope "
                                    + CallerIdentity.SCOPE_PROPOSE));
            throw new NotAuthorizedException(caller.actorType() != ActorType.HUMAN
                    ? "A pain is contested by a person, a peer or an expert; an agent brings what it heard as "
                    + "evidence and never contests a pain itself."
                    : "Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE));
        }
        requireText(reason, "A contest needs the reason, in your words.");
        requireContestable(current);
        var refs = refs(evidence);
        var ref = nextRef("pain_contest_public_id_seq", "PCT");
        var now = clock.instant();
        jdbc.update("""
                        insert into pain_contest (id, public_id, pain_id, pain_public_id, pain_version, source,
                            raised_by, raised_by_function, reason, evidence, state, opened_at, correlation_id)
                        values (?, ?, ?, ?, ?, 'PERSON', ?, ?, ?, ?::jsonb, 'OPEN', ?, ?)""",
                UUID.randomUUID(), ref, pain.getId(), pain.getPublicId(), current.getVersion(), caller.subject(),
                caller.function(), reason.strip(), write(refs), Timestamp.from(now), CorrelationId.current());
        var detail = new LinkedHashMap<String, Object>();
        detail.put("contest", ref);
        detail.put("source", Source.PERSON.name());
        detail.put("reason", reason.strip());
        detail.put("evidence", refs);
        detail.put("areaCode", current.getAreaCode());
        audit.recordAllowed(caller, ACTION_CONTEST_RAISED, PainRegister.OBJECT_PAIN_VERSION, current.getId(),
                pain.getPublicId(), current.getVersion(), detail);
        return requireContest(pain.getPublicId(), ref, caller);
    }

    // =========================================================================
    // the expert answers (amendment 3)
    // =========================================================================

    /** Why this caller may not answer this contest as its expert; null when they may. */
    private static String respondRefusal(Row r, Experts who, CallerIdentity caller) {
        if (caller.actorType() != ActorType.HUMAN) {
            return "A contest is answered by the pain's expert, a person, never an agent.";
        }
        if (caller.subject().equals(r.raisedBy())) {
            return "You raised %s; the pain's expert answers it. You may withdraw it.".formatted(r.ref());
        }
        if (!who.people().contains(caller.subject())) {
            return EXPERT_AREA.equals(who.source())
                    ? "%s is answered by an expert named for %s (%s), not by you."
                    .formatted(r.ref(), r.areaCode(), String.join(", ", who.people()))
                    : ("%s has no expert named; it is answered by the person who confirmed version %d of %s (%s), "
                    + "not by you.").formatted(r.areaCode(), r.painVersion(), r.painRef(),
                            r.validatedBy() == null ? "nobody" : r.validatedBy());
        }
        if (r.response() != null && !caller.subject().equals(r.response().by())) {
            return "%s was answered by %s; they may amend it until it is decided."
                    .formatted(r.ref(), r.response().by());
        }
        return null;
    }

    /**
     * The pain's expert answers a standing contest: AGREE (the challenge is right) or DISAGREE (the pain stands), why,
     * and the references it rests on. The expert is a live named {@code area_expert} of the pain's area or, where the
     * area has none, the person who confirmed the contested version; never an agent and never the raiser. The contest
     * becomes RESPONDED. The same expert may amend the answer until the contest is decided; each answer stays in the
     * audit trail.
     */
    @Transactional
    public Contest respond(String painRef, String contestRef, String position, String response,
                           List<String> evidence, CallerIdentity caller) {
        var pain = register.require(painRef, caller).getPain();
        var r = lockedStanding(pain.getPublicId(), contestRef);
        Position stance;
        try {
            stance = position == null ? null : Position.valueOf(position.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            stance = null;
        }
        if (stance == null) {
            throw new IllegalArgumentException("The expert AGREEs with the contest (the challenge is right) or "
                    + "DISAGREEs (the pain stands), not " + position + ".");
        }
        var who = expertsOf(r);
        var refusal = respondRefusal(r, who, caller);
        if (refusal != null) {
            var detail = new LinkedHashMap<String, Object>();
            detail.put("pain", pain.getPublicId());
            detail.put("position", stance.name());
            detail.put("actorType", caller.actorType().name());
            detail.put("expertSource", who.source());
            detail.put("experts", who.people());
            detail.put("areaCode", r.areaCode());
            audit.recordDenied(caller, ACTION_CONTEST_RESPONDED, OBJECT_PAIN_CONTEST, r.id(), r.ref(),
                    r.painVersion(), detail);
            if (r.response() != null && caller.actorType() == ActorType.HUMAN
                    && who.people().contains(caller.subject())) {
                throw new RefusedException(ALREADY_RESPONDED, 409, refusal,
                        "Ask %s to amend their answer, or answer as the second person by deciding it if you hold "
                                .formatted(r.response().by()) + "authority over " + r.areaCode() + ".");
            }
            throw new NotAuthorizedException(refusal);
        }
        requireText(response, "The expert's response needs the answer, on the record.");
        var refs = refs(evidence);
        var now = clock.instant();
        jdbc.update("""
                        update pain_contest set state = 'RESPONDED', responded_by = ?, responded_by_function = ?,
                            responded_at = ?, position = ?, response = ?, response_evidence = ?::jsonb
                        where id = ? and state in ('OPEN', 'RESPONDED')""",
                caller.subject(), caller.function(), Timestamp.from(now), stance.name(), response.strip(),
                write(refs), r.id());
        var detail = new LinkedHashMap<String, Object>();
        detail.put("pain", pain.getPublicId());
        detail.put("position", stance.name());
        detail.put("response", response.strip());
        detail.put("evidence", refs);
        detail.put("expertSource", who.source());
        detail.put("source", r.source());
        detail.put("raisedBy", r.raisedBy());
        if (r.enrichmentRef() != null) {
            detail.put("enrichmentRef", r.enrichmentRef());
        }
        detail.put("areaCode", r.areaCode());
        if (r.response() != null) {
            detail.put("previousPosition", r.response().position());
            detail.put("previousResponse", r.response().text());
            detail.put("previousEvidence", r.response().evidence());
            detail.put("previousAt", r.response().at().toString());
        }
        audit.recordAllowed(caller, r.response() == null ? ACTION_CONTEST_RESPONDED : ACTION_CONTEST_RESPONSE_AMENDED,
                OBJECT_PAIN_CONTEST, r.id(), r.ref(), r.painVersion(), detail);
        return requireContest(pain.getPublicId(), r.ref(), caller);
    }

    // =========================================================================
    // a second person decides (amendment 3)
    // =========================================================================

    /** Why this caller may not decide this contest as the second person; null when they may. */
    private String decideRefusal(Row r, CallerIdentity caller) {
        if (caller.actorType() != ActorType.HUMAN) {
            return "A contest is decided by a second person with authority over the pain's area, never an agent.";
        }
        if (!caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            return "Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_VALIDATE);
        }
        if (!authority.canValidate(caller, List.of(r.areaCode()))) {
            return "Function %s holds no confirming authority over %s.".formatted(caller.function(), r.areaCode());
        }
        if (r.response() != null && caller.subject().equals(r.response().by())) {
            return "You answered %s as its expert; a second person with authority over %s decides it."
                    .formatted(r.ref(), r.areaCode());
        }
        if (caller.subject().equals(r.raisedBy())) {
            return "You raised %s; a second person with authority over %s decides it. You may withdraw it."
                    .formatted(r.ref(), r.areaCode());
        }
        if (caller.subject().equals(r.proposedBy())
                || own.isOwn(caller, PainRegister.OBJECT_PAIN_VERSION, r.versionId(), r.proposedBy())) {
            return "Version %d of %s is your own proposal (yours, or your own agent's for you); a second person with "
                    .formatted(r.painVersion(), r.painRef()) + "authority over " + r.areaCode() + " decides "
                    + r.ref() + ".";
        }
        // Review-2 (goal §5.6): whoever ruled the pain core judged the very question a contest raises; another person
        // decides it.
        var ruling = rulingOf(r.painRef()).orElse(null);
        if (ruling != null && caller.subject().equals(ruling.ruledBy())) {
            return "You ruled %s core (%s); a person who did not rule on it decides %s."
                    .formatted(r.painRef(), ruling.ref(), r.ref());
        }
        return null;
    }

    /**
     * A second person decides a standing contest: UPHELD (the pain stands) or OVERTURNED (the contest wins; the pain
     * is changed only through the ordinary path), with the rationale. The person holds {@code edrak.validate} and
     * confirming authority over the pain's area and is none of the responder, the raiser or the contested version's
     * proposer (their own agent included), nor who ruled the pain core. The expert's response comes first, unless {@link #RESPONSE_WINDOW} passed
     * without one; then the decision is taken on the record and says the expert did not answer. Recorded as a decision
     * ({@code validation_record}, {@link #OBJECT_PAIN_CONTEST}; UPHELD as APPROVE, OVERTURNED as REJECT), so its
     * evidence is recorded after it commits.
     */
    @Transactional
    public Contest decide(String painRef, String contestRef, String outcome, String rationale,
                          CallerIdentity caller) {
        var pain = register.require(painRef, caller).getPain();
        var r = lockedStanding(pain.getPublicId(), contestRef);
        var to = outcome(outcome);
        var refusal = decideRefusal(r, caller);
        if (refusal != null) {
            var detail = new LinkedHashMap<String, Object>();
            detail.put("pain", pain.getPublicId());
            detail.put("outcome", to.name());
            detail.put("actorType", caller.actorType().name());
            detail.put("function", String.valueOf(caller.function()));
            detail.put("areaCode", r.areaCode());
            audit.recordDenied(caller, ACTION_CONTEST_DECIDED, OBJECT_PAIN_CONTEST, r.id(), r.ref(), r.painVersion(),
                    detail);
            throw new NotAuthorizedException(refusal);
        }
        var now = clock.instant();
        var withoutResponse = r.response() == null;
        if (withoutResponse && now.isBefore(r.respondBy())) {
            throw new RefusedException(RESPONSE_REQUIRED, 409,
                    "%s waits for its expert's response until %s; it is decided after the expert answers."
                            .formatted(r.ref(), r.respondBy()),
                    "Ask the expert (%s) to answer it; after %s you may decide it on the record without them."
                            .formatted(String.join(", ", expertsOf(r).people()), r.respondBy()));
        }
        requireText(rationale, "Deciding a contest needs the rationale, on the record.");
        jdbc.update("""
                        update pain_contest set state = ?, decided_by = ?, decided_by_function = ?, decided_at = ?,
                            rationale = ?, decided_without_response = ?,
                            resolved_by = ?, resolved_by_function = ?, resolved_at = ?, resolution = ?
                        where id = ? and state in ('OPEN', 'RESPONDED')""",
                to.name(), caller.subject(), caller.function(), Timestamp.from(now), rationale.strip(),
                withoutResponse, caller.subject(), caller.function(), Timestamp.from(now), rationale.strip(), r.id());
        validations.save(new ValidationRecord(r.id(), OBJECT_PAIN_CONTEST,
                to == State.UPHELD ? ValidationDecision.APPROVE : ValidationDecision.REJECT, rationale.strip(),
                caller.subject(), caller.function(), authority.authorityLevelOf(caller), now,
                CorrelationId.current()));
        var detail = new LinkedHashMap<String, Object>();
        detail.put("pain", pain.getPublicId());
        detail.put("outcome", to.name());
        detail.put("rationale", rationale.strip());
        detail.put("areaCode", r.areaCode());
        var raiser = new LinkedHashMap<String, Object>();
        raiser.put("source", r.source());
        raiser.put("raisedBy", r.raisedBy());
        raiser.put("reason", r.reason());
        raiser.put("evidence", r.evidence());
        if (r.enrichmentRef() != null) {
            raiser.put("enrichmentRef", r.enrichmentRef());
        }
        detail.put("contested", raiser);
        if (withoutResponse) {
            detail.put("expertDidNotAnswer", "no response within %d days of %s".formatted(RESPONSE_WINDOW.toDays(),
                    r.openedAt()));
        } else {
            var answer = new LinkedHashMap<String, Object>();
            answer.put("respondedBy", r.response().by());
            answer.put("position", r.response().position());
            answer.put("response", r.response().text());
            answer.put("evidence", r.response().evidence());
            detail.put("expert", answer);
        }
        if (to == State.OVERTURNED) {
            detail.put("painUnchanged", "the pain is changed only by a person rejecting or superseding it");
        }
        audit.recordAllowed(caller, ACTION_CONTEST_DECIDED, OBJECT_PAIN_CONTEST, r.id(), r.ref(), r.painVersion(),
                detail);
        return requireContest(pain.getPublicId(), r.ref(), caller);
    }

    private static State outcome(String outcome) {
        State to;
        try {
            to = outcome == null ? null : State.valueOf(outcome.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            to = null;
        }
        if (to != State.UPHELD && to != State.OVERTURNED) {
            throw new IllegalArgumentException("A contest is decided UPHELD (the pain stands) or OVERTURNED (the "
                    + "contest wins), not " + outcome + ".");
        }
        return to;
    }

    // =========================================================================
    // amendment 2's single act, behind the switch
    // =========================================================================

    /** Why this caller may not resolve the contest in amendment 2's single act; null when they may. */
    private String resolveRefusal(Row r, CallerIdentity caller) {
        if (caller.actorType() != ActorType.HUMAN) {
            return "A contest is answered by a person with authority over the pain's area, never an agent.";
        }
        if (!caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            return "Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_VALIDATE);
        }
        if (!authority.canValidate(caller, List.of(r.areaCode()))) {
            return "Function %s holds no confirming authority over %s.".formatted(caller.function(), r.areaCode());
        }
        if (caller.subject().equals(r.raisedBy())) {
            return "You raised %s; somebody else with authority over %s answers it. You may withdraw it."
                    .formatted(r.ref(), r.areaCode());
        }
        return null;
    }

    /**
     * Amendment 2's single act: a person with confirming authority over the pain's area answers an open contest they
     * did not raise, the answer and the decision in one. Only while {@code edrak.pain.contest.peer-required} is false;
     * otherwise refused with {@link #TWO_ACTS_REQUIRED}: the expert responds, then a second person decides.
     */
    @Transactional
    public Contest resolve(String painRef, String contestRef, String outcome, String resolution,
                           CallerIdentity caller) {
        var pain = register.require(painRef, caller).getPain();
        var r = lockedStanding(pain.getPublicId(), contestRef);
        var to = outcome(outcome);
        if (peerRequired) {
            audit.recordDenied(caller, ACTION_CONTEST_RESOLVED, OBJECT_PAIN_CONTEST, r.id(), r.ref(), r.painVersion(),
                    Map.of("pain", pain.getPublicId(), "outcome", to.name(), "reason", TWO_ACTS_REQUIRED));
            throw new RefusedException(TWO_ACTS_REQUIRED, 409,
                    "A contest is closed in two acts: the pain's expert responds, then a second person with authority "
                            + "over " + r.areaCode() + " decides (ADR-090 amendment 3).",
                    "The expert: POST /api/v1/pains/%s/contests/%s/respond {position: AGREE|DISAGREE, response, "
                            .formatted(pain.getPublicId(), r.ref())
                            + "evidence[]}. Then a second person: POST /api/v1/pains/%s/contests/%s/decide "
                            .formatted(pain.getPublicId(), r.ref())
                            + "{outcome: UPHELD|OVERTURNED, rationale}.");
        }
        var refusal = resolveRefusal(r, caller);
        if (refusal != null) {
            audit.recordDenied(caller, ACTION_CONTEST_RESOLVED, OBJECT_PAIN_CONTEST, r.id(), r.ref(),
                    r.painVersion(), Map.of("pain", pain.getPublicId(), "outcome", to.name(),
                            "actorType", caller.actorType().name(), "function", String.valueOf(caller.function()),
                            "areaCode", r.areaCode()));
            throw new NotAuthorizedException(refusal);
        }
        requireText(resolution, "Resolving a contest needs the answer to it, on the record.");
        close(r, to, resolution, caller);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("pain", pain.getPublicId());
        detail.put("outcome", to.name());
        detail.put("resolution", resolution.strip());
        detail.put("source", r.source());
        detail.put("raisedBy", r.raisedBy());
        if (r.enrichmentRef() != null) {
            detail.put("enrichmentRef", r.enrichmentRef());
        }
        detail.put("areaCode", r.areaCode());
        if (to == State.OVERTURNED) {
            detail.put("painUnchanged", "the pain is changed only by a person rejecting or superseding it");
        }
        audit.recordAllowed(caller, ACTION_CONTEST_RESOLVED, OBJECT_PAIN_CONTEST, null, r.ref(),
                r.painVersion(), detail);
        return requireContest(pain.getPublicId(), r.ref(), caller);
    }

    /** The person who raised a standing contest takes it back, saying why. */
    @Transactional
    public Contest withdraw(String painRef, String contestRef, String reason, CallerIdentity caller) {
        var pain = register.require(painRef, caller).getPain();
        var r = lockedStanding(pain.getPublicId(), contestRef);
        if (caller.actorType() != ActorType.HUMAN || !caller.subject().equals(r.raisedBy())) {
            audit.recordDenied(caller, ACTION_CONTEST_WITHDRAWN, OBJECT_PAIN_CONTEST, null, r.ref(),
                    r.painVersion(), Map.of("pain", pain.getPublicId(), "raisedBy", r.raisedBy()));
            throw new NotAuthorizedException("Only the person who raised %s may withdraw it.".formatted(r.ref()));
        }
        requireText(reason, "Withdrawing a contest needs a reason, on the record.");
        close(r, State.WITHDRAWN, reason, caller);
        audit.recordAllowed(caller, ACTION_CONTEST_WITHDRAWN, OBJECT_PAIN_CONTEST, null, r.ref(),
                r.painVersion(), Map.of("pain", pain.getPublicId(), "reason", reason.strip()));
        return requireContest(pain.getPublicId(), r.ref(), caller);
    }

    // =========================================================================
    // Helix's contest
    // =========================================================================

    /**
     * Opens a contest from Helix's latest weighing of the pain when it says the pain is not real or not core and the
     * pain stands CONFIRMED; idempotent. The reason is said from the weighing's own fields, Helix's reasoning quoted
     * as its words. Nothing is opened when the pain is not live or not confirmed, when it was never weighed, when the
     * weighing says real and core (or says neither), when a standing Helix contest is on the version already, or when
     * this weighing (ENR-) already raised one, whatever became of it — and nothing at all unless
     * {@code edrak.pain.contest-from-helix-weight} is on (ADR-103 part A, default off).
     *
     * @return the contest opened, or empty
     */
    @Transactional
    public Optional<Contest> openFromHelix(String painRef) {
        if (painRef == null || painRef.isBlank()) {
            return Optional.empty();
        }
        if (!helixWeightOpens) {
            // ADR-103 part A (audit A-1; goal §5.2): Helix advises. Its weighing stays on the pain as advice; a person
            // opens a contest. Contests already on the record are untouched.
            log.debug("{}: Helix's weighing opens no contest (edrak.pain.contest-from-helix-weight is off).", painRef);
            return Optional.empty();
        }
        var confirmed = jdbc.query("""
                        select p.id, p.public_id, v.version, v.id as version_id, v.area_code from pain p
                        join pain_version v on v.pain_id = p.id and v.state = 'CONFIRMED'
                        where p.public_id = ? and p.merged_into is null and p.archived_at is null""",
                (rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2), rs.getLong(3),
                        rs.getObject(4, UUID.class), rs.getString(5)}, painRef.strip());
        if (confirmed.isEmpty()) {
            return Optional.empty();
        }
        var row = confirmed.getFirst();
        var painId = (UUID) row[0];
        var ref = (String) row[1];
        var version = (long) row[2];
        var weighing = latestWeighing(ref);
        if (weighing == null) {
            return Optional.empty();
        }
        var real = weighing.weight().get("real");
        var core = weighing.weight().get("core");
        if (!Boolean.FALSE.equals(real) && !Boolean.FALSE.equals(core)) {
            return Optional.empty();
        }
        var evidence = new ArrayList<String>();
        evidence.add(weighing.enrichmentRef());
        // ADR-053 amendment 7: Helix's position cites the alternatives and challenges it offered, each a SUG-.
        for (var cite : cited(weighing)) {
            if (evidence.size() < MOST_EVIDENCE && !evidence.contains(cite)) {
                evidence.add(cite);
            }
        }
        var pct = nextRef("pain_contest_public_id_seq", "PCT");
        var reason = helixReason(weighing, version);
        var inserted = jdbc.update("""
                        insert into pain_contest (id, public_id, pain_id, pain_public_id, pain_version, source,
                            raised_by, enrichment_ref, reason, evidence, state, opened_at, correlation_id)
                        values (?, ?, ?, ?, ?, 'HELIX', ?, ?, ?, ?::jsonb, 'OPEN', ?, ?)
                        on conflict do nothing""",
                UUID.randomUUID(), pct, painId, ref, version, HELIX, weighing.enrichmentRef(), reason,
                write(evidence), Timestamp.from(clock.instant()), CorrelationId.current());
        if (inserted == 0) {
            return Optional.empty();
        }
        var detail = new LinkedHashMap<String, Object>();
        detail.put("contest", pct);
        detail.put("source", Source.HELIX.name());
        detail.put("enrichmentRef", weighing.enrichmentRef());
        detail.put("real", real);
        detail.put("core", core);
        detail.put("weighedVersion", weighing.version());
        detail.put("standing", PainHelixWeights.STANDING);
        audit.recordAllowed(CallerIdentity.system(OPENED_BY), ACTION_CONTEST_OPENED_BY_HELIX,
                PainRegister.OBJECT_PAIN_VERSION, (UUID) row[3], ref, version, detail);
        log.info("{}: Helix's weighing {} says it is {}; {} opened, for the expert to answer and a second person to "
                        + "decide.", ref, weighing.enrichmentRef(),
                Boolean.FALSE.equals(real) ? "not real" : "not core", pct);
        return Optional.of(requireContest(ref, pct, null));
    }

    /**
     * Opens Helix's contests over every confirmed, live pain from its latest weighing, as {@link #openFromHelix}
     * does after each weighing. An administrator's act, once, for the weighings recorded before contests existed;
     * idempotent.
     */
    @Transactional
    public Backfill backfill(CallerIdentity caller) {
        if (caller.isAgent() || !caller.hasScope(ConsoleAccounts.SCOPE_ADMIN)) {
            audit.recordDenied(caller, ACTION_CONTEST_BACKFILL, OBJECT_PAIN_CONTEST, null, null, null,
                    Map.of("reason", "not an administrator"));
            throw new NotAuthorizedException("Opening Helix's contests over the record is an administrator's act: a "
                    + "person holding " + ConsoleAccounts.SCOPE_ADMIN + ".");
        }
        var refs = jdbc.queryForList("""
                select distinct p.public_id from pain p
                join pain_version v on v.pain_id = p.id and v.state = 'CONFIRMED'
                join enrichment_suggestion s on s.object_kind = 'PAIN_WEIGHT' and s.object_ref = p.public_id
                where p.merged_into is null and p.archived_at is null order by p.public_id""", String.class);
        var opened = new ArrayList<String>();
        for (var ref : refs) {
            openFromHelix(ref).ifPresent(c -> opened.add(c.ref()));
        }
        audit.recordAllowed(caller, ACTION_CONTEST_BACKFILL, OBJECT_PAIN_CONTEST, null, null, null,
                Map.of("examined", refs.size(), "opened", opened));
        return new Backfill(refs.size(), opened.size(), opened);
    }

    /** Recorded when a challenge's memory check opened a contest (ADR-100 part A). */
    public static final String ACTION_CONTEST_OPENED_FROM_CHALLENGE = "PAIN_CONTEST_OPENED_FROM_CHALLENGE";

    /**
     * ADR-100 part A: opens a HELIX contest from one challenge whose memory check ({@code CHA-}, challenge_assessment)
     * found at least one confirmed record in an open recorded contradiction, when the pain stands CONFIRMED; citing
     * the weighing (ENR-), the challenge (SUG-), the check (CHA-) and the contradicting records. Idempotent with
     * {@link #openFromHelix}: one Helix contest per weighing and one standing per version, so nothing is opened when
     * either already is. The caller decides whether this runs ({@code edrak.pain.contest.from-challenge}).
     *
     * @return the contest opened, or empty
     */
    @Transactional
    @SuppressWarnings("unchecked")
    public Optional<Contest> openFromChallenge(String assessmentRef) {
        if (assessmentRef == null || assessmentRef.isBlank()) {
            return Optional.empty();
        }
        var assessed = jdbc.query("""
                        select a.suggestion_ref, a.suggestion_kind, a.enrichment_ref, a.pain_ref,
                               a.contradicting::text, s.text, a.pain_version from challenge_assessment a
                        join helix_suggestion s on s.id = a.suggestion_id where a.public_id = ?""",
                (rs, n) -> new String[]{rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), String.valueOf(rs.getLong(7))}, assessmentRef.strip());
        if (assessed.isEmpty() || !"CHALLENGE".equals(assessed.getFirst()[1]) || assessed.getFirst()[2] == null) {
            return Optional.empty();
        }
        var a = assessed.getFirst();
        var contradicting = new ArrayList<String[]>();
        var personValidated = new ArrayList<String>();
        var evidence = stances == null ? null : stances.getIfAvailable();
        if (evidence != null) {
            // ADR-102 part B: only validated stances toward the challenged version — the rule's open recorded
            // contradictions, and a model's or a person's CONTRADICTING a person with authority validated.
            var held = com.isc.edrak.challenge.EvidenceStances.effectiveOf(evidence.ofAssessments(
                    List.of(assessmentRef.strip())).getOrDefault(assessmentRef.strip(), List.of()));
            var toward = a[3] + "@" + a[6];
            for (var s : held) {
                if (!toward.equals(s.towardRef())
                        || s.stance() != com.isc.edrak.challenge.EvidenceStance.Stance.CONTRADICTING) {
                    continue;
                }
                if (s.basis() == com.isc.edrak.challenge.EvidenceStance.Basis.RULE
                        && s.provenance().get("relationships") instanceof List<?> rels && !rels.isEmpty()) {
                    rels.forEach(r -> contradicting.add(new String[]{s.itemRef(), String.valueOf(r)}));
                } else {
                    contradicting.add(new String[]{s.itemRef(), null});
                    if (s.basis() != com.isc.edrak.challenge.EvidenceStance.Basis.RULE) {
                        personValidated.add(s.itemRef());
                    }
                }
            }
        } else {
            try {
                for (var item : (List<Object>) json.readValue(a[4], List.class)) {
                    if (item instanceof Map<?, ?> m && m.get("ref") != null) {
                        contradicting.add(new String[]{String.valueOf(m.get("ref")),
                                m.get("relationship") == null ? null : String.valueOf(m.get("relationship"))});
                    }
                }
            } catch (RuntimeException unreadable) {
                return Optional.empty();
            }
        }
        if (contradicting.isEmpty()) {
            return Optional.empty();
        }
        var confirmed = jdbc.query("""
                        select p.id, p.public_id, v.version, v.id as version_id from pain p
                        join pain_version v on v.pain_id = p.id and v.state = 'CONFIRMED'
                        where p.public_id = ? and p.merged_into is null and p.archived_at is null""",
                (rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2), rs.getLong(3),
                        rs.getObject(4, UUID.class)}, a[3]);
        if (confirmed.isEmpty()) {
            return Optional.empty();
        }
        var row = confirmed.getFirst();
        var ref = (String) row[1];
        var version = (long) row[2];
        var cited = new ArrayList<String>(List.of(a[2], a[0], assessmentRef.strip()));
        var named = new ArrayList<String>();
        for (var c : contradicting) {
            if (cited.size() < MOST_EVIDENCE && !cited.contains(c[0])) {
                cited.add(c[0]);
            }
            if (c[1] != null && cited.size() < MOST_EVIDENCE && !cited.contains(c[1])) {
                cited.add(c[1]);
            }
            if (!personValidated.contains(c[0])) {
                named.add(c[0] + (c[1] == null ? "" : " (" + c[1] + ")"));
            }
        }
        var reason = "Helix's challenge " + a[0] + " from its weighing " + a[2] + " (" + PainHelixWeights.STANDING
                + ") to version " + version + " of the pain: " + com.isc.edrak.common.QuotedData.json(a[5], 400)
                + ". EdrakQi's memory check " + assessmentRef.strip()
                + (named.isEmpty() ? "" : " found confirmed records it holds in an open recorded contradiction on "
                + "that ground: " + String.join(", ", named.stream().distinct().toList()))
                + (personValidated.isEmpty() ? "" : (named.isEmpty() ? ":" : ";") + " a person with authority over the "
                + "area validated that " + String.join(", ", personValidated.stream().distinct().toList())
                + " contradict" + (personValidated.stream().distinct().count() == 1 ? "s" : "") + " it")
                + ". The pain's expert answers it; a second person decides.";
        var pct = nextRef("pain_contest_public_id_seq", "PCT");
        var inserted = jdbc.update("""
                        insert into pain_contest (id, public_id, pain_id, pain_public_id, pain_version, source,
                            raised_by, enrichment_ref, reason, evidence, state, opened_at, correlation_id)
                        values (?, ?, ?, ?, ?, 'HELIX', ?, ?, ?, ?::jsonb, 'OPEN', ?, ?)
                        on conflict do nothing""",
                UUID.randomUUID(), pct, row[0], ref, version, HELIX, a[2], reason, write(cited),
                Timestamp.from(clock.instant()), CorrelationId.current());
        if (inserted == 0) {
            return Optional.empty();
        }
        var detail = new LinkedHashMap<String, Object>();
        detail.put("contest", pct);
        detail.put("source", Source.HELIX.name());
        detail.put("enrichmentRef", a[2]);
        detail.put("suggestion", a[0]);
        detail.put("assessment", assessmentRef.strip());
        detail.put("contradicting", contradicting.stream().map(c -> c[0]).distinct().toList());
        detail.put("standing", PainHelixWeights.STANDING);
        audit.recordAllowed(CallerIdentity.system(OPENED_BY), ACTION_CONTEST_OPENED_FROM_CHALLENGE,
                PainRegister.OBJECT_PAIN_VERSION, (UUID) row[3], ref, version, detail);
        log.info("{}: Helix's challenge {} meets a contradiction in memory ({}); {} opened, for the expert to answer "
                + "and a second person to decide.", ref, a[0], assessmentRef, pct);
        return Optional.of(requireContest(ref, pct, null));
    }

    private record Weighing(String enrichmentRef, long version, Map<String, Object> weight) {
    }

    /** The pain's own latest PAIN_WEIGHT (not a merged pain's): which request, which version, what it said. */
    @SuppressWarnings("unchecked")
    private Weighing latestWeighing(String painRef) {
        var rows = jdbc.query("""
                        select r.public_id, s.object_version, s.weight::text from enrichment_suggestion s
                        join enrichment_request r on r.id = s.request_id
                        where s.object_kind = 'PAIN_WEIGHT' and s.object_ref = ?
                        order by s.created_at desc, s.position limit 1""",
                (rs, n) -> {
                    Map<String, Object> w;
                    try {
                        w = rs.getString(3) == null ? Map.of() : json.readValue(rs.getString(3), Map.class);
                    } catch (RuntimeException unreadable) {
                        w = Map.of();
                    }
                    return new Weighing(rs.getString(1), rs.getLong(2), w);
                }, painRef);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /**
     * The {@code SUG-} refs of the alternatives, then the challenges, Helix offered in the weighing (ADR-053
     * amendment 7): what its position in a contest rests on besides the weighing itself.
     */
    private static List<String> cited(Weighing w) {
        var out = new ArrayList<String>();
        for (var key : List.of("alternatives", "challenges")) {
            if (w.weight().get(key) instanceof List<?> items) {
                for (var item : items) {
                    if (item instanceof Map<?, ?> m && m.get("ref") instanceof String ref && !ref.isBlank()) {
                        out.add(ref);
                    }
                }
            }
        }
        return out;
    }

    /** How many of a weighing's {@code key} items it offered. */
    private static int offered(Weighing w, String key) {
        return w.weight().get(key) instanceof List<?> items ? items.size() : 0;
    }

    /** What Helix said, from its weighing's own fields; its reasoning in its own words. Nothing added. */
    static String helixReason(Weighing w, long confirmedVersion) {
        var said = new ArrayList<String>();
        if (Boolean.FALSE.equals(w.weight().get("real"))) {
            said.add("not real");
        }
        if (Boolean.FALSE.equals(w.weight().get("core"))) {
            said.add("not core");
        }
        var out = new StringBuilder("Helix's weighing ").append(w.enrichmentRef()).append(" (")
                .append(PainHelixWeights.STANDING).append(") judged version ").append(w.version())
                .append(" of the pain ").append(String.join(" and ", said));
        var fields = new ArrayList<String>();
        for (var key : List.of("importance", "severity", "frequency")) {
            if (w.weight().get(key) != null) {
                fields.add(key + " " + String.valueOf(w.weight().get(key)).toUpperCase(Locale.ROOT));
            }
        }
        if (!fields.isEmpty()) {
            out.append("; ").append(String.join(", ", fields));
        }
        out.append('.');
        if (w.version() != confirmedVersion) {
            out.append(" Version ").append(confirmedVersion).append(" is the one confirmed.");
        }
        if (w.weight().get("reasoning") instanceof String reasoning && !reasoning.isBlank()) {
            out.append(" Helix's reasoning: \"").append(reasoning.strip()).append("\"");
        }
        var alternatives = offered(w, "alternatives");
        var challenges = offered(w, "challenges");
        if (alternatives + challenges > 0) {
            out.append(" It offers ").append(alternatives).append(alternatives == 1 ? " alternative explanation" :
                    " alternative explanations").append(" and ").append(challenges)
                    .append(challenges == 1 ? " challenge" : " challenges").append(", cited as evidence.");
        }
        return out.toString();
    }

    // =========================================================================
    // a contest on a superseded version
    // =========================================================================

    /**
     * ADR-103 part A (audit B-11): closes, as SUPERSEDED, every standing contest of the pain on a version older than
     * the one now in force. A contest is about the version it contested; once a person confirmed a later one, that
     * version is no longer in force, and deciding "the pain stands" about it would decide nothing. It is not carried
     * to the new version: the new wording is a different claim, which nobody contested yet — whoever still holds the
     * objection raises it on the version in force (Helix's next weighing of it does, where its switch is on). The
     * closure is the system's, recorded with the version that superseded it; idempotent.
     *
     * @return the contests closed (PCT-), oldest first
     */
    @Transactional
    public List<String> closeSuperseded(String painRef) {
        if (painRef == null || painRef.isBlank()) {
            return List.of();
        }
        var inForce = jdbc.query("""
                        select v.version from pain p join pain_version v on v.pain_id = p.id and v.state = 'CONFIRMED'
                        where p.public_id = ? order by v.version desc limit 1""",
                (rs, n) -> rs.getLong(1), painRef.strip());
        if (inForce.isEmpty()) {
            return List.of();
        }
        var version = inForce.getFirst();
        var closed = new ArrayList<String>();
        var now = Timestamp.from(clock.instant());
        for (var r : jdbc.query("select " + CONTEST_COLUMNS + CONTEST_FROM + "where c.pain_public_id = ? "
                        + "and c.state in ('OPEN', 'RESPONDED') and c.pain_version < ? order by c.opened_at, c.public_id "
                        + "for update of c", (rs, n) -> row(rs), painRef.strip(), version)) {
            var resolution = ("SUPERSEDED: this contest is about version %d, and version %d is now in force (confirmed "
                    + "by a person). It is closed, not decided; raise it again on version %d if it still holds.")
                    .formatted(r.painVersion(), version, version);
            var updated = jdbc.update("""
                            update pain_contest set state = 'SUPERSEDED', resolved_by = ?, resolved_at = ?,
                                resolution = ?
                            where id = ? and state in ('OPEN', 'RESPONDED')""", OPENED_BY, now, resolution, r.id());
            if (updated == 0) {
                continue;
            }
            closed.add(r.ref());
            var detail = new LinkedHashMap<String, Object>();
            detail.put("pain", r.painRef());
            detail.put("contestedVersion", r.painVersion());
            detail.put("inForce", version);
            detail.put("was", r.state());
            audit.recordAllowed(CallerIdentity.system(OPENED_BY), ACTION_CONTEST_SUPERSEDED, OBJECT_PAIN_CONTEST, r.id(),
                    r.ref(), r.painVersion(), detail);
        }
        if (!closed.isEmpty()) {
            log.info("{}: version {} is in force; {} closed as SUPERSEDED.", painRef, version, closed);
        }
        return closed;
    }

    // =========================================================================
    // a person's core ruling
    // =========================================================================

    /**
     * A person with confirming authority over the pain's area rules it core, or not core, with a reason. It applies
     * at once and supersedes any live ruling on the pain, whoever made it. Never an agent.
     */
    @Transactional
    public CoreRuling rule(String painRef, boolean core, String reason, CallerIdentity caller) {
        var current = register.require(painRef, caller);
        var pain = current.getPain();
        // ADR-103 amendment 2, Q1/Q2: a domain expert named with RULE_CORE_PAIN in the area rules as such — a person, or
        // Nawaar within its authorized scope. Otherwise a person's area grant, as before.
        var named = domainAuthority == null ? java.util.Optional.<DomainAuthority.Authorization>empty()
                : domainAuthority.authorizes(caller, List.of(current.getAreaCode()), DomainAuthority.RULE_CORE_PAIN);
        var basis = named.isEmpty() ? ConfirmationBasis.PERSON_AREA_AUTHORITY
                : caller.isAgent() ? ConfirmationBasis.DOMAIN_EXPERT_AGENT : ConfirmationBasis.DOMAIN_EXPERT;
        String refusal = null;
        if (named.isPresent()) {
            // authorized by the registry, in this area, now
        } else if (caller.actorType() != ActorType.HUMAN) {
            refusal = "Which pain is core is a person's ruling (ADR-095 §1), or a domain actor's named for the area "
                    + "(ADR-103 amendment 2, Q2); this agent is not named for " + current.getAreaCode() + ".";
        } else if (!caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            refusal = "Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_VALIDATE);
        } else if (!authority.canValidate(caller, List.of(current.getAreaCode()))) {
            refusal = "Function %s holds no confirming authority over %s.".formatted(caller.function(),
                    current.getAreaCode());
        }
        if (refusal != null) {
            audit.recordDenied(caller, ACTION_CORE_RULED, PainRegister.OBJECT_PAIN_VERSION, current.getId(),
                    pain.getPublicId(), current.getVersion(), Map.of("core", core,
                            "actorType", caller.actorType().name(), "function", String.valueOf(caller.function()),
                            "areaCode", current.getAreaCode()));
            throw new NotAuthorizedException(refusal);
        }
        requireText(reason, "A core ruling needs a reason, on the record.");
        requireContestable(current);
        // ADR-103 part A (audit B-3; goal §5.6 "no self-confirmation"): the core pain is ruled by someone independent
        // of it — never the person who proposed the version in force, whose own agent filed it, or whose testimony it
        // records (ADR-097). Whatever the own-proposal switch says, as a contest's second person.
        if (caller.subject() != null && (caller.subject().equals(current.getProposedBy())
                || own.isOwn(caller, PainRegister.OBJECT_PAIN_VERSION, current.getId(), current.getProposedBy()))) {
            audit.recordDenied(caller, ACTION_CORE_RULED, PainRegister.OBJECT_PAIN_VERSION, current.getId(),
                    pain.getPublicId(), current.getVersion(), Map.of("core", core,
                            "code", CORE_RULING_NOT_INDEPENDENT, "areaCode", current.getAreaCode()));
            throw new RefusedException(CORE_RULING_NOT_INDEPENDENT, 403, ("%s version %d is your own: you proposed "
                    + "it, your own agent filed it, or it records your testimony. Which pain is core is ruled by "
                    + "someone independent of it (goal §5.6).").formatted(pain.getPublicId(), current.getVersion()),
                    "Another person with confirming authority over " + current.getAreaCode() + " rules on it.");
        }
        // One live ruling per pain: the pain's row is locked so two rulings at once are taken one after the other.
        jdbc.queryForList("select id from pain where id = ? for update", pain.getId());
        var ref = nextRef("pain_core_ruling_public_id_seq", "PCR");
        var now = Timestamp.from(clock.instant());
        var superseded = jdbc.queryForList("""
                update pain_core_ruling set superseded_at = ?, superseded_by = ?
                where pain_id = ? and superseded_at is null returning public_id""", String.class, now, ref,
                pain.getId());
        jdbc.update("""
                        insert into pain_core_ruling (id, public_id, pain_id, pain_public_id, pain_version, core, reason,
                            ruled_by, ruled_by_function, ruled_at, correlation_id)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                UUID.randomUUID(), ref, pain.getId(), pain.getPublicId(), current.getVersion(), core, reason.strip(),
                caller.subject(), named.isPresent() ? basis : caller.function(), now, CorrelationId.current());
        var detail = new LinkedHashMap<String, Object>();
        detail.put("ruling", ref);
        detail.put("core", core);
        detail.put("reason", reason.strip());
        detail.put("basis", basis);
        named.ifPresent(n -> detail.putAll(n.provenance()));
        detail.put("areaCode", current.getAreaCode());
        if (!superseded.isEmpty()) {
            detail.put("supersedes", superseded);
        }
        audit.recordAllowed(caller, ACTION_CORE_RULED, PainRegister.OBJECT_PAIN_VERSION, current.getId(),
                pain.getPublicId(), current.getVersion(), detail);
        ruled(pain.getPublicId(), current.getVersion(), core);
        return rulingOf(pain.getPublicId()).orElseThrow();
    }

    /**
     * The owner's ruling of 9 November 2026 (ADR-103 amendment 1): Helix's weighing, real and core, of a pain Labeeb
     * or Nawaar brought stands as its core ruling — no person of ISC rules on it. Recorded as a ruling in EdrakQi's
     * name with the function {@link PersistentPainRegister#HELIX_BASIS}, citing the weighing, so it reads as such
     * everywhere a ruling is read. Never over a ruling that binds the pain now, whoever made it: a person's ruling
     * stands, and a person may still rule after it, which supersedes it as any ruling does.
     *
     * @return the ruling recorded; empty when the pain is not CONFIRMED at {@code version}, was not brought from an
     *         agent conversation (Labeeb or Nawaar), or is already ruled
     */
    @Transactional
    public Optional<CoreRuling> ruleOnHelixWeight(String painRef, long version, String enrichmentRef) {
        var system = CallerIdentity.system(PersistentPainRegister.HELIX_CONFIRMER);
        var current = register.require(painRef, system);
        var pain = current.getPain();
        if (pain.isMerged() || pain.isArchived() || current.getState() != LifecycleState.CONFIRMED
                || current.getVersion() != version || (current.getOrigin() != PainOrigin.AGENT_CONVERSATION
                && current.getOrigin() != PainOrigin.AGENT_REPORT)) {
            return Optional.empty();
        }
        jdbc.queryForList("select id from pain where id = ? for update", pain.getId());
        if (rulingOf(pain.getPublicId()).isPresent()) {
            return Optional.empty();
        }
        var ref = nextRef("pain_core_ruling_public_id_seq", "PCR");
        var now = Timestamp.from(clock.instant());
        var superseded = jdbc.queryForList("""
                update pain_core_ruling set superseded_at = ?, superseded_by = ?
                where pain_id = ? and superseded_at is null returning public_id""", String.class, now, ref,
                pain.getId());
        var reason = "Helix weighed it core (" + enrichmentRef + "): its core ruling under the owner's ruling of "
                + "9 November 2026 (ADR-103 amendment 1): delegated to Helix's weighing, not a person's ruling.";
        jdbc.update("""
                        insert into pain_core_ruling (id, public_id, pain_id, pain_public_id, pain_version, core, reason,
                            ruled_by, ruled_by_function, ruled_at, correlation_id)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                UUID.randomUUID(), ref, pain.getId(), pain.getPublicId(), current.getVersion(), true, reason,
                PersistentPainRegister.HELIX_CONFIRMER, PersistentPainRegister.HELIX_BASIS, now,
                CorrelationId.current());
        var detail = new LinkedHashMap<String, Object>();
        detail.put("ruling", ref);
        detail.put("core", true);
        detail.put("basis", PersistentPainRegister.HELIX_BASIS);
        detail.put("enrichmentRef", String.valueOf(enrichmentRef));
        detail.put("ownerRuling", PersistentPainRegister.OWNER_RULING);
        detail.put("areaCode", current.getAreaCode());
        if (!superseded.isEmpty()) {
            detail.put("supersedes", superseded);
        }
        audit.recordAllowed(system, ACTION_CORE_RULED, PainRegister.OBJECT_PAIN_VERSION, current.getId(),
                pain.getPublicId(), current.getVersion(), detail);
        ruled(pain.getPublicId(), current.getVersion(), true);
        return rulingOf(pain.getPublicId());
    }

    // =========================================================================
    // helpers
    // =========================================================================

    /** Only a live, confirmed pain is contested or ruled on. */
    private static void requireContestable(PainVersion current) {
        var pain = current.getPain();
        if (pain.isMerged() || pain.isArchived()) {
            throw new IllegalStateException("%s is %s; act on a live pain.".formatted(pain.getPublicId(),
                    pain.isMerged() ? "merged into another pain" : "archived"));
        }
        if (current.getState() != LifecycleState.CONFIRMED) {
            throw new IllegalStateException("%s is %s, not CONFIRMED: a proposal is decided, not contested or ruled on."
                    .formatted(pain.getPublicId(), current.getState()));
        }
    }

    /** The contest, locked, while it still stands (OPEN or RESPONDED). */
    private Row lockedStanding(String painRef, String contestRef) {
        var rows = jdbc.query("select " + CONTEST_COLUMNS + CONTEST_FROM + "where c.pain_public_id = ? "
                        + "and c.public_id = ? for update of c", (rs, n) -> row(rs), painRef,
                contestRef == null ? "" : contestRef.strip());
        if (rows.isEmpty()) {
            throw new PainNotFoundException("%s has no contest %s.".formatted(painRef, contestRef), true);
        }
        var r = rows.getFirst();
        if (!r.standing()) {
            throw new IllegalStateException("%s is %s, no longer standing (OPEN or RESPONDED).".formatted(r.ref(),
                    r.state()));
        }
        return r;
    }

    private void close(Row r, State to, String resolution, CallerIdentity caller) {
        jdbc.update("""
                        update pain_contest set state = ?, resolved_by = ?, resolved_by_function = ?, resolved_at = ?,
                            resolution = ?
                        where id = ? and state in ('OPEN', 'RESPONDED')""", to.name(), caller.subject(),
                caller.function(), Timestamp.from(clock.instant()), resolution.strip(), r.id());
    }

    private Contest requireContest(String painRef, String ref, CallerIdentity caller) {
        var cache = new HashMap<String, List<ContestPeers.Candidate>>();
        return rowsOf(painRef).stream().filter(r -> r.ref().equals(ref)).findFirst()
                .map(r -> shown(r, caller, cache)).orElseThrow();
    }

    private String nextRef(String sequence, String prefix) {
        var n = jdbc.queryForObject("select nextval('" + sequence + "')", Long.class);
        return "%s-%08d".formatted(prefix, n);
    }

    private static void requireText(String text, String message) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException(message);
        }
    }

    private static List<String> refs(List<String> evidence) {
        var out = new LinkedHashSet<String>();
        if (evidence != null) {
            evidence.stream().filter(e -> e != null && !e.isBlank()).map(String::strip).forEach(out::add);
        }
        if (out.size() > MOST_EVIDENCE) {
            throw new IllegalArgumentException("A contest carries at most %d references.".formatted(MOST_EVIDENCE));
        }
        return List.copyOf(out);
    }

    private String write(List<String> refs) {
        return json.writeValueAsString(refs);
    }

    @SuppressWarnings("unchecked")
    private List<String> readRefs(String text) {
        if (text == null) {
            return List.of();
        }
        try {
            return ((List<Object>) json.readValue(text, List.class)).stream().map(String::valueOf).toList();
        } catch (RuntimeException unreadable) {
            return List.of();
        }
    }

    private static Instant instant(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        var at = rs.getTimestamp(column);
        return at == null ? null : at.toInstant();
    }

    private Row row(java.sql.ResultSet rs) throws java.sql.SQLException {
        Response response = null;
        if (rs.getString("responded_by") != null) {
            response = new Response(rs.getString("responded_by"), rs.getString("responded_by_function"),
                    instant(rs, "responded_at"), rs.getString("position"), rs.getString("response"),
                    readRefs(rs.getString("response_evidence")));
        }
        Decision decision = null;
        if (rs.getString("decided_by") != null) {
            decision = new Decision(rs.getString("decided_by"), rs.getString("decided_by_function"),
                    instant(rs, "decided_at"), rs.getString("state"), rs.getString("rationale"),
                    rs.getBoolean("decided_without_response"));
        }
        return new Row(rs.getObject("id", UUID.class), rs.getString("public_id"), rs.getString("pain_public_id"),
                rs.getLong("pain_version"), rs.getString("source"), rs.getString("raised_by"),
                rs.getString("raised_by_function"), rs.getString("enrichment_ref"), rs.getString("reason"),
                readRefs(rs.getString("evidence")), rs.getString("state"), rs.getString("resolved_by"),
                rs.getString("resolved_by_function"), instant(rs, "resolved_at"), rs.getString("resolution"),
                rs.getTimestamp("opened_at").toInstant(), response, decision, rs.getObject("version_id", UUID.class),
                rs.getString("area_code"), rs.getString("proposed_by"), rs.getString("validated_by"),
                rs.getString("classification"));
    }
}
