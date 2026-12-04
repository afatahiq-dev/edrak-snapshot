package com.isc.edrak.session.continuity;

import com.isc.edrak.channel.PersonChannelLinks;
import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.security.ActorType;
import com.isc.edrak.review.ExperienceJourneyService;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.AgentSession;
import com.isc.edrak.session.continuity.Initiation.NextStep;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * What a person started and left open, across every channel they reach EdrakQi by (ADR-091; owner, 28 October 2026:
 * <em>"I want to resume what I have started on the Console on the whatsapp channel"</em>).
 *
 * <p>The person is their {@code sub} (ADR-049 amendment 2, decision 1). Their conversations are the console chats they
 * held ({@code console/…}, acting for them) and every session where a HUMAN turn is attributed to them — relayed by
 * Labeeb or Nawaar through a link. What they put on the record there, or proposed themselves, is theirs:
 * <ul>
 *   <li>a <b>pain</b> they were observed with ({@code pain_observation.person_key} is {@code speaker:}/{@code human:}
 *       their sub), one filed from a conversation that is theirs alone ({@code origin_ref}: the {@code SES-} or the
 *       console's {@code chat-…}), or one they proposed;</li>
 *   <li>an <b>experience</b> proposed from a conversation of theirs alone, one they created, or one their own pain
 *       observation placed itself in;</li>
 *   <li>a <b>solution</b> proposed from a conversation of theirs alone or by them, or against their pain in a
 *       conversation they spoke in;</li>
 *   <li>a <b>transaction pattern</b> proposed from a conversation of theirs alone or by them;</li>
 *   <li>an <b>opportunity</b> EdrakQi made of an experience of theirs.</li>
 * </ul>
 * A conversation is theirs alone when it is their console chat or every HUMAN turn in it names them; in a shared one
 * only what is tied to their own observed words counts. Each item is read as it stands now — its confirmed version, or
 * its proposal — with what comes next on its line ({@link NextStep}); an item withdrawn, rejected, archived or merged
 * away, or from a test run, is not open, and an item with nothing left to do is not either. A conversation they spoke
 * in where nothing is filed is listed by its opening date and their turn count, and at most the start of their own
 * first words.
 *
 * <p><strong>What never crosses.</strong> Nothing above the ceiling it is told under — the told session's clearance,
 * and never above the clearance the person's link carries: an item classified above it is left out, a pain or
 * experience it names is named only when that one is within it too, and a conversation held under a higher clearance
 * gives no words. Never another person's words
 * — an item's title only when the person brought it themselves, a quote only from a turn attributed to them and not
 * composed for them — never who else spoke, who reviewed, or which expert. And nothing here goes to Helix: Article 11
 * is about outside advisors, and this is the person's own record, told to the agent they are talking to.
 *
 * <p><strong>When it is told.</strong> Only on a sync, once a HUMAN turn attributed to the person is on the record in
 * the conversation told — never on an agent's bare claim of who it opens for. Every telling is audited before it is
 * served ({@link #disclose}), as a person's reading of their own conversations is (ADR-049 amendment 1): the person,
 * the agent, the conversation, and the refs told — never their words.
 *
 * <p>A sync is a hot path: what is read is held per conversation for {@code refresh}, and read off the sync's thread
 * (the next move's worker). Nothing here fails a sync.
 */
@Component
public class OpenInitiations {

    private static final Logger log = LoggerFactory.getLogger(OpenInitiations.class);

    public static final String PAIN = "PAIN";
    public static final String EXPERIENCE = "EXPERIENCE";
    public static final String SOLUTION = "SOLUTION";
    public static final String TRANSACTION_PATTERN = "TRANSACTION_PATTERN";
    public static final String OPPORTUNITY = "OPPORTUNITY";
    public static final String CONVERSATION = "CONVERSATION";

    public static final String AWAIT_CONFIRMATION = "AWAIT_CONFIRMATION";
    public static final String PROPOSE_EXPERIENCE = "PROPOSE_EXPERIENCE";
    public static final String PROPOSE_SOLUTION = "PROPOSE_SOLUTION";
    public static final String PROPOSE_TRANSACTION_PATTERN = "PROPOSE_TRANSACTION_PATTERN";
    public static final String FILL_FACET = "FILL_FACET";
    public static final String AWAIT_QUALIFICATION = "AWAIT_QUALIFICATION";
    public static final String AWAIT_OFFER = "AWAIT_OFFER";
    public static final String ANSWER_OFFER = "ANSWER_OFFER";
    public static final String AWAIT_BUILD = "AWAIT_BUILD";
    public static final String RESUME_CONVERSATION = "RESUME_CONVERSATION";

    /** Where a console chat was held. */
    public static final String VIA_CONSOLE = "CONSOLE";

    /** The audit of a telling: what was told to which agent, in which conversation, of whose record. */
    public static final String ACTION_TOLD = "INITIATIONS_TOLD";
    public static final String OBJECT_AGENT_SESSION = "AGENT_SESSION";

    /**
     * The facets a transaction pattern carries (ADR-087, ADR-088): asked as {@code edrak.propose_transaction_pattern},
     * as {@code SyncNextMove.TXP_FIELDS} hands them back.
     */
    public static final Set<String> PATTERN_FACETS = Set.of("business-model", "money-flow", "trust", "dispute",
            "cost-owners");

    /** The most of a person's conversations one read looks at, most recently active first. */
    static final int MOST_SESSIONS = 100;
    /** The most items of one kind one read looks at. */
    static final int MOST_ITEMS = 40;

    private static final String LIVE = "('PROPOSED', 'CONFIRMED')";
    /** The prefix of a console chat's own reference, as a pain filed in one names it (origin CONVERSATION). */
    static final String CHAT_PREFIX = "chat-";
    /** A session that is a test run or was discarded: nothing from it is anyone's initiation. */
    private static final String TESTED = "exists (select 1 from agent_session ts where ts.public_id = %s "
            + "and (ts.test_run_at is not null or ts.discarded_at is not null))";

    private final JdbcTemplate jdbc;
    private final ObjectProvider<ExperienceJourneyService> journeys;
    private final ObjectProvider<PersonChannelLinks> links;
    private final ContinuityProperties properties;
    private final Clock clock;
    private final AuditService audit;

    /** Per conversation told: whose initiations were read, when, and what they were. */
    private record Memo(String sub, Instant readAt, List<Initiation> initiations) {
    }

    /** The person speaking in a conversation, and the ceiling of what they may be told there. */
    record Speaking(String sub, Classification ceiling) {
    }

    private final Map<String, Memo> memo = new ConcurrentHashMap<>();

    /** The person's console chats, through the port the console implements; absent, none. */
    private final ObjectProvider<PersonsChats> chatsOf;

    public OpenInitiations(JdbcTemplate jdbc, ObjectProvider<ExperienceJourneyService> journeys,
                           ObjectProvider<PersonChannelLinks> links, ObjectProvider<PersonsChats> chatsOf,
                           ContinuityProperties properties, Clock clock, AuditService audit) {
        this.chatsOf = chatsOf;
        this.audit = audit;
        this.jdbc = jdbc;
        this.journeys = journeys;
        this.links = links;
        this.properties = properties;
        this.clock = clock;
    }

    public boolean enabled() {
        var channel = links.getIfAvailable();
        return properties.enabled() && channel != null && channel.enabled();
    }

    // ── who is speaking ───────────────────────────────────────────────────

    /**
     * The linked person speaking in a relayed conversation: the speaker of its latest HUMAN turn, when that is a
     * person's {@code sub} with a live link through this session's agent. A latest turn that names nobody, a
     * pseudonym, or a removed link: empty, and the conversation is told nothing.
     */
    public Optional<String> personOf(AgentSession session) {
        return speaking(session).map(Speaking::sub);
    }

    /** The same, with the ceiling the person may be told under: the session's clearance and their link's, the lower. */
    Optional<Speaking> speaking(AgentSession session) {
        if (!enabled() || session == null) {
            return Optional.empty();
        }
        var latest = jdbc.queryForList("""
                select speaker_principal_ref from agent_session_turn
                where session_id = ? and role = 'HUMAN'
                order by sequence desc limit 1""", String.class, session.getId());
        if (latest.isEmpty() || latest.getFirst() == null || latest.getFirst().isBlank()) {
            return Optional.empty();
        }
        var sub = latest.getFirst();
        var clearance = session.getClearance() == null ? Classification.INTERNAL : session.getClearance();
        return linkCeiling(sub, session.getAgentId()).map(link -> new Speaking(sub, lower(clearance, link)));
    }

    /**
     * The clearance the person's live links through this agent carry, the lowest of them; empty when there is no live
     * link. A link that records none is held at INTERNAL; one that records what is not a level, at PUBLIC.
     */
    private Optional<Classification> linkCeiling(String sub, String agentId) {
        var rows = jdbc.queryForList("""
                select coalesce(clearance, '') from person_channel_link where person_sub = ? and revoked_at is null
                and agent_id = lower(btrim(?))""", String.class, sub, agentId == null ? "" : agentId);
        Classification lowest = null;
        for (var row : rows) {
            var c = row == null || row.isBlank() ? Classification.INTERNAL : level(row);
            lowest = lowest == null ? c : lower(lowest, c);
        }
        return Optional.ofNullable(lowest);
    }

    private static Classification level(String name) {
        try {
            return Classification.valueOf(name.strip());
        } catch (IllegalArgumentException unknown) {
            // Unknown is never above anything.
            return Classification.PUBLIC;
        }
    }

    static Classification lower(Classification a, Classification b) {
        return a.isAtLeastAsSensitiveAs(b) ? b : a;
    }

    // ── what they left open ───────────────────────────────────────────────

    /**
     * The initiations a sync of {@code session} carries: its linked speaker's, newest first, bounded, none of this
     * session's own, within the ceiling ({@link #speaking}). Held for {@code refresh}; empty when the latest HUMAN turn
     * is not a linked person's, or on any failure. Not told yet: {@link #disclose} tells them.
     */
    public List<Initiation> forSession(AgentSession session) {
        try {
            var speaking = speaking(session).orElse(null);
            if (speaking == null) {
                memo.remove(session.getPublicId());
                return List.of();
            }
            var now = clock.instant();
            var known = memo.get(session.getPublicId());
            if (known != null && known.sub().equals(speaking.sub())
                    && known.readAt().plus(properties.refresh()).isAfter(now)) {
                return known.initiations();
            }
            var read = of(speaking.sub(), speaking.ceiling(), session.getPublicId());
            memo.put(session.getPublicId(), new Memo(speaking.sub(), now, read));
            return read;
        } catch (RuntimeException unread) {
            log.debug("{}: the speaker's open initiations were not read: {}", session.getPublicId(),
                    unread.getMessage());
            return List.of();
        }
    }

    /**
     * Records, before they are served, that {@code told} are being told to the session's agent: whose record, which
     * agent, which conversation, and the refs — never words. False when the telling could not be recorded, or the
     * person is no longer the one speaking: then nothing may be told.
     */
    public boolean disclose(AgentSession session, List<Initiation> told) {
        if (told == null || told.isEmpty()) {
            return true;
        }
        try {
            var known = memo.get(session.getPublicId());
            var sub = known != null ? known.sub() : personOf(session).orElse(null);
            if (sub == null) {
                return false;
            }
            var agent = new CallerIdentity(session.getSubject() == null ? session.getAgentId() : session.getSubject(),
                    ActorType.AGENT, session.getAgentId(), session.getFunction(),
                    session.getClearance() == null ? Classification.INTERNAL : session.getClearance(),
                    session.getScopes() == null ? Set.of() : Set.copyOf(session.getScopes()));
            var detail = new LinkedHashMap<String, Object>();
            detail.put("person", sub);
            detail.put("agent", session.getAgentId());
            detail.put("session", session.getPublicId());
            detail.put("refs", told.stream().map(Initiation::ref).toList());
            detail.put("kinds", told.stream().map(Initiation::kind).toList());
            audit.recordRead(agent, ACTION_TOLD, OBJECT_AGENT_SESSION, session.getId(), session.getPublicId(), null,
                    detail);
            return true;
        } catch (RuntimeException unrecorded) {
            log.warn("{}: the telling of the speaker's open initiations was not audited, so they are not told: {}",
                    session.getPublicId(), unrecorded.getMessage());
            return false;
        }
    }

    /** One of the person's conversations. */
    record Held(String publicId, String via, Classification clearance, boolean own, boolean closed, Instant openedAt,
                Instant lastActivityAt, int mine) {
    }

    /** One item before it is told: where it came from, whether the person brought it, and how it stands. */
    private record Item(String kind, String ref, boolean own, boolean here, String sessionRef, Instant at,
                        String state, String area, String title, Classification classification, String painRef,
                        String experienceRef, Map<String, Object> extra) {
    }

    /**
     * The person's open initiations, newest first, at most {@code most}: within {@code ceiling}, and none from the
     * session {@code except} (the one being told, which already holds them).
     */
    public List<Initiation> of(String sub, Classification ceiling, String except) {
        if (sub == null || sub.isBlank()) {
            return List.of();
        }
        var limit = ceiling == null ? Classification.INTERNAL : ceiling;
        var here = except == null ? "" : except;
        var held = sessionsOf(sub);
        var bySession = new HashMap<String, Held>();
        held.forEach(h -> bySession.put(h.publicId(), h));
        var own = held.stream().filter(Held::own).map(Held::publicId).toList();
        var spoke = held.stream().map(Held::publicId).toArray(String[]::new);
        // The console's own references for the person's chats: a pain filed in one names it (origin CONVERSATION).
        var console = chatsOf.getIfAvailable();
        var chats = console == null ? Map.<String, String>of() : console.chatsOf(sub);
        var ownRefs = new LinkedHashSet<>(own);
        ownRefs.addAll(chats.keySet());
        var keys = new String[]{"speaker:" + sub, "human:" + sub};

        var items = new ArrayList<Item>();
        var pains = pains(sub, keys, ownRefs.toArray(String[]::new), chats, here);
        items.addAll(pains);
        var painRefs = pains.stream().map(Item::ref).toArray(String[]::new);
        var experiences = experiences(sub, keys, own.toArray(String[]::new), here);
        items.addAll(experiences);
        items.addAll(solutions(sub, own.toArray(String[]::new), spoke, painRefs, here));
        items.addAll(patterns(sub, own.toArray(String[]::new), here));
        items.addAll(opportunities(experiences));

        // A conversation with anything live filed from it is not one where "nothing is filed".
        var filed = new java.util.HashSet<String>();
        items.forEach(i -> filed.add(i.sessionRef()));

        // Newest first; a next step is worked out only as far as it takes to find the most told.
        var candidates = new ArrayList<Candidate>();
        var shown = new ArrayList<Item>();
        for (var item : items) {
            if (!item.here() && within(item.classification(), limit)) {
                shown.add(item);
            }
        }
        // A pain or experience an item names is named only when it, too, is within the ceiling.
        var named = new LinkedHashSet<String>();
        shown.forEach(i -> {
            if (i.painRef() != null) {
                named.add(i.painRef());
            }
            if (i.experienceRef() != null) {
                named.add(i.experienceRef());
            }
        });
        var visible = visible(named, limit);
        for (var item : shown) {
            candidates.add(new Candidate(item.at(), item.ref(), () -> {
                var step = nextStep(item);
                if (step == null) {
                    return null;
                }
                var from = item.sessionRef() == null ? null : bySession.get(item.sessionRef());
                return new Initiation(item.kind(), item.ref(), item.state(), item.area(),
                        item.own() ? clip(item.title(), 200) : null, from == null ? null : item.sessionRef(),
                        from == null ? null : from.via(), item.at(), step,
                        visible.contains(item.painRef()) ? item.painRef() : null,
                        visible.contains(item.experienceRef()) ? item.experienceRef() : null, null, null);
            }));
        }
        for (var h : held) {
            if (h.publicId().equals(here) || h.mine() == 0 || filed.contains(h.publicId())) {
                continue;
            }
            candidates.add(new Candidate(h.openedAt(), h.publicId(), () -> new Initiation(CONVERSATION, h.publicId(),
                    h.closed() ? "CLOSED" : "OPEN", null, null, h.publicId(), h.via(), h.openedAt(),
                    new NextStep(RESUME_CONVERSATION, null, "They talked this through on "
                            + (VIA_CONSOLE.equals(h.via()) ? "the console" : "another channel")
                            + " and nothing from it is on the record yet: ask whether they want to pick it up, and "
                            + "propose what they say now, in their words, from this conversation."),
                    null, null, h.mine(), within(h.clearance(), limit) ? firstWords(h.publicId(), sub) : null)));
        }
        candidates.sort(Comparator.comparing(Candidate::at, Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(Candidate::ref));
        var out = new ArrayList<Initiation>();
        for (var candidate : candidates) {
            if (out.size() >= properties.most()) {
                break;
            }
            var told = candidate.told().get();
            if (told != null) {
                out.add(told);
            }
        }
        return List.copyOf(out);
    }

    /** One initiation before it is told: when it last moved, and how it is told once it is among the most. */
    private record Candidate(Instant at, String ref, Supplier<Initiation> told) {
    }

    /**
     * Which of {@code refs} — pains and experiences other items name — are within {@code ceiling}, as their confirmed
     * version, else their proposal, is classified. One with no live version, or not found, is not.
     */
    private Set<String> visible(Set<String> refs, Classification ceiling) {
        var out = new java.util.HashSet<String>();
        if (refs.isEmpty()) {
            return out;
        }
        var array = refs.toArray(String[]::new);
        jdbc.query("""
                        select p.public_id, (select v.classification from pain_version v where v.pain_id = p.id
                                             and v.state in %s order by (v.state = 'CONFIRMED') desc, v.version desc
                                             limit 1) as classification
                        from pain p where p.public_id = any(?) and p.merged_into is null and p.archived_at is null
                        union all
                        select e.public_id, (select v.classification from experience_version v
                                             where v.experience_id = e.id and v.state in %s
                                             order by (v.state = 'CONFIRMED') desc, v.version desc limit 1)
                        from experience e where e.public_id = any(?)""".formatted(LIVE, LIVE),
                (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
                    var c = rs.getString("classification");
                    if (c != null && within(classification(c), ceiling)) {
                        out.add(rs.getString("public_id"));
                    }
                },
                array, array);
        return out;
    }

    /** The person's conversations, most recently active first: their console chats and those their turns are in. */
    List<Held> sessionsOf(String sub) {
        return jdbc.query("""
                        select s.public_id, s.agent_id, s.clearance, s.state, s.opened_at, s.last_activity_at,
                               coalesce(s.agent_version like 'console/%%', false) as console,
                               (select count(*) from agent_session_turn t where t.session_id = s.id
                                  and t.role = 'HUMAN' and t.speaker_principal_ref = ?) as mine,
                               not exists (select 1 from agent_session_turn t where t.session_id = s.id
                                  and t.role = 'HUMAN' and t.speaker_principal_ref is distinct from ?) as alone
                        from agent_session s
                        where s.test_run_at is null and s.discarded_at is null
                          and ((s.agent_version like 'console/%%' and (s.acting_for_id = ? or s.subject = ?))
                               or exists (select 1 from agent_session_turn t where t.session_id = s.id
                                          and t.role = 'HUMAN' and t.speaker_principal_ref = ?))
                        order by s.last_activity_at desc limit %d""".formatted(MOST_SESSIONS),
                (rs, n) -> {
                    var console = rs.getBoolean("console");
                    var state = rs.getString("state");
                    return new Held(rs.getString("public_id"), console ? VIA_CONSOLE : rs.getString("agent_id"),
                            classification(rs.getString("clearance")), console || rs.getBoolean("alone"),
                            state != null && (state.startsWith("CLOS") || state.equals("SEALED")),
                            instant(rs, "opened_at"), instant(rs, "last_activity_at"), rs.getInt("mine"));
                },
                sub, sub, sub, sub, sub);
    }

    /** The pains the person was observed with, filed from a conversation of theirs alone, or proposed. */
    private List<Item> pains(String sub, String[] keys, String[] ownRefs, Map<String, String> chats, String here) {
        return jdbc.query("""
                        with mine as (
                            select o.pain_id, o.session_public_id as session, o.observed_at as at, false as own
                            from pain_observation o
                            where o.person_key = any(?) and not %s
                            union all
                            select v.pain_id, v.origin_ref, v.proposed_at, true
                            from pain_version v
                            where (v.origin_ref = any(?) or v.proposed_by = ?) and v.origin is distinct from 'EXTERNAL_AGENT'
                              and not %s
                              and (v.origin_ref is null or v.origin_ref not like '%s%%' or v.origin_ref = any(?))
                        ), held as (
                            select m.pain_id, max(m.at) as at,
                                   (array_agg(m.session order by m.session is null, m.at desc))[1] as session
                            from mine m group by m.pain_id
                        )
                        select p.public_id, lv.mine as own, h.at, h.session, lv.state, lv.area_code, lv.statement,
                               lv.classification, lv.changed,
                               exists (select 1 from pain_observation o where o.pain_id = p.id
                                       and o.session_public_id = ?)
                                 or exists (select 1 from pain_version v where v.pain_id = p.id and v.origin_ref = ?)
                                 as here,
                               coalesce((select max(o.experience_ref) from pain_observation o where o.pain_id = p.id),
                                        (select max(s.experience_ref) from solution_version s
                                          where s.pain_ref = p.public_id and s.state in %s)) as experience,
                               exists (select 1 from solution_version s join solution so on so.id = s.solution_id
                                       where s.pain_ref = p.public_id and s.state in %s and so.archived_at is null)
                                 as solved
                        from held h join pain p on p.id = h.pain_id
                        join lateral (select v.state, v.area_code, v.statement, v.classification,
                                             coalesce(v.validated_at, v.proposed_at) as changed,
                                             coalesce(v.origin_ref = any(?) or v.proposed_by = ?, false) as mine
                                      from pain_version v where v.pain_id = p.id and v.state in %s
                                      order by (v.state = 'CONFIRMED') desc, v.version desc limit 1) lv on true
                        where p.merged_into is null and p.archived_at is null
                        order by greatest(h.at, lv.changed) desc nulls last limit %d"""
                        .formatted(TESTED.formatted("o.session_public_id"), TESTED.formatted("v.origin_ref"), CHAT_PREFIX,
                                LIVE, LIVE, LIVE, MOST_ITEMS),
                (rs, n) -> {
                    var session = rs.getString("session");
                    // A console chat's reference is the chat's; the person knows it by its conversation.
                    session = chats.getOrDefault(session, session);
                    var extra = new LinkedHashMap<String, Object>();
                    extra.put("solved", rs.getBoolean("solved"));
                    return new Item(PAIN, rs.getString("public_id"), rs.getBoolean("own"), rs.getBoolean("here"),
                            session != null && session.startsWith("SES-") ? session : null,
                            latest(instant(rs, "at"), instant(rs, "changed")), rs.getString("state"),
                            rs.getString("area_code"), rs.getString("statement"),
                            classification(rs.getString("classification")), null, rs.getString("experience"), extra);
                },
                keys, ownRefs, sub, chats.keySet().toArray(String[]::new), here, here, ownRefs, sub);
    }

    /** The experiences proposed from a conversation of theirs alone, created by them, or their pain placed itself in. */
    private List<Item> experiences(String sub, String[] keys, String[] own, String here) {
        return jdbc.query("""
                        with mine as (
                            select e.id, ti.session_public_id as session, ti.invoked_at as at, true as own
                            from tool_invocation ti join experience e on e.public_id = ti.result_public_id
                            where ti.tool_name = 'edrak.propose_experience' and ti.session_public_id = any(?)
                            union all
                            select v.experience_id, null, v.created_at, true from experience_version v
                            where v.created_by = ? and v.origin is null
                            union all
                            select e.id, o.session_public_id, o.observed_at, false
                            from pain_observation o join experience e on e.public_id = o.experience_ref
                            where o.person_key = any(?) and not %s
                        ), held as (
                            select m.id, max(m.at) as at,
                                   (array_agg(m.session order by m.session is null, m.at desc))[1] as session
                            from mine m group by m.id
                        )
                        select e.public_id, e.code, lv.mine as own, h.at, h.session, lv.state, lv.name,
                               lv.domain_codes[1] as area,
                               lv.classification, lv.changed,
                               exists (select 1 from tool_invocation ti where ti.result_public_id = e.public_id
                                       and ti.session_public_id = ?)
                                 or exists (select 1 from pain_observation o where o.experience_ref = e.public_id
                                            and o.session_public_id = ?) as here
                        from held h join experience e on e.id = h.id
                        join lateral (select v.state, v.name, v.domain_codes, v.classification,
                                             coalesce(v.validated_at, v.created_at) as changed,
                                             coalesce(v.created_by = ? and v.origin is null, false)
                                               or exists (select 1 from tool_invocation ti
                                                          where ti.tool_name = 'edrak.propose_experience'
                                                            and ti.result_public_id = e.public_id
                                                            and ti.result_version = v.version
                                                            and ti.session_public_id = any(?)) as mine
                                      from experience_version v where v.experience_id = e.id and v.state in %s
                                      order by (v.state = 'CONFIRMED') desc, v.version desc limit 1) lv on true
                        order by greatest(h.at, lv.changed) desc nulls last limit %d"""
                        .formatted(TESTED.formatted("o.session_public_id"), LIVE, MOST_ITEMS),
                (rs, n) -> {
                    var extra = new LinkedHashMap<String, Object>();
                    extra.put("code", rs.getString("code"));
                    return new Item(EXPERIENCE, rs.getString("public_id"), rs.getBoolean("own"),
                            rs.getBoolean("here"), rs.getString("session"),
                            latest(instant(rs, "at"), instant(rs, "changed")), rs.getString("state"),
                            rs.getString("area"), rs.getString("name"), classification(rs.getString("classification")),
                            null, null, extra);
                },
                own, sub, keys, here, here, sub, own);
    }

    /** The solutions from a conversation of theirs alone or by them, or against their pain where they spoke. */
    private List<Item> solutions(String sub, String[] own, String[] spoke, String[] painRefs, String here) {
        return jdbc.query("""
                        with held as (
                            select v.solution_id, max(v.proposed_at) as at, max(v.session_ref) as session,
                                   bool_or(v.session_ref = ?) as here
                            from solution_version v
                            where (v.session_ref = any(?) or v.proposed_by = ?
                                   or (v.pain_ref = any(?) and v.session_ref = any(?)))
                              and v.origin is distinct from 'EXTERNAL_AGENT' and not %s
                            group by v.solution_id
                        )
                        select s.public_id, lv.mine as own, h.at, h.session, h.here, lv.state, lv.title, lv.domain_code,
                               lv.classification, lv.changed, lv.pain_ref, lv.experience_ref, lv.kind
                        from held h join solution s on s.id = h.solution_id
                        join lateral (select v.state, v.title, v.domain_code, v.classification, v.pain_ref,
                                             v.experience_ref, v.kind, coalesce(v.validated_at, v.proposed_at) as changed,
                                             coalesce(v.session_ref = any(?) or v.proposed_by = ?, false) as mine
                                      from solution_version v where v.solution_id = s.id and v.state in %s
                                      order by (v.state = 'CONFIRMED') desc, v.version desc limit 1) lv on true
                        where s.archived_at is null
                        order by greatest(h.at, lv.changed) desc nulls last limit %d"""
                        .formatted(TESTED.formatted("v.session_ref"), LIVE, MOST_ITEMS),
                (rs, n) -> {
                    var extra = new LinkedHashMap<String, Object>();
                    extra.put("kind", rs.getString("kind"));
                    return new Item(SOLUTION, rs.getString("public_id"), rs.getBoolean("own"), rs.getBoolean("here"),
                            rs.getString("session"), latest(instant(rs, "at"), instant(rs, "changed")),
                            rs.getString("state"), rs.getString("domain_code"), rs.getString("title"),
                            classification(rs.getString("classification")), rs.getString("pain_ref"),
                            rs.getString("experience_ref"), extra);
                },
                here, own, sub, painRefs, spoke, own, sub);
    }

    /** The transaction patterns proposed from a conversation of theirs alone, or by them. */
    private List<Item> patterns(String sub, String[] own, String here) {
        return jdbc.query("""
                        with mine as (
                            select p.id, ti.session_public_id as session, ti.invoked_at as at
                            from tool_invocation ti join transaction_pattern p on p.public_id = ti.result_public_id
                            where ti.tool_name = 'edrak.propose_transaction_pattern' and ti.session_public_id = any(?)
                            union all
                            select v.pattern_id, v.origin_ref, v.proposed_at from transaction_pattern_version v
                            where (v.proposed_by = ? or v.origin_ref = any(?)) and v.origin is distinct from 'EXTERNAL_AGENT'
                        ), held as (
                            select m.id, max(m.at) as at, (array_agg(m.session order by m.at desc))[1] as session
                            from mine m group by m.id
                        )
                        select p.public_id, lv.mine as own, h.at, h.session, lv.state, lv.name,
                               lv.domain_codes[1] as area,
                               lv.classification, lv.changed, lv.experience_refs[1] as experience,
                               jsonb_array_length(coalesce(lv.exchanges, '[]'::jsonb)) > 0 as exchanges,
                               coalesce(btrim(lv.money_flow), '') <> '' or coalesce(btrim(lv.settlement), '') <> ''
                                 as money,
                               coalesce(cardinality(lv.trust_rules), 0) > 0 as trust,
                               coalesce(cardinality(lv.dispute_rules), 0) > 0 as dispute,
                               jsonb_array_length(coalesce(lv.risk_carriers, '[]'::jsonb)) > 0 as risk,
                               exists (select 1 from tool_invocation ti where ti.result_public_id = p.public_id
                                       and ti.session_public_id = ?) as here
                        from held h join transaction_pattern p on p.id = h.id
                        join lateral (select v.*, coalesce(v.validated_at, v.proposed_at) as changed,
                                             coalesce(v.proposed_by = ? or v.origin_ref = any(?), false)
                                               or exists (select 1 from tool_invocation ti
                                                          where ti.tool_name = 'edrak.propose_transaction_pattern'
                                                            and ti.result_public_id = p.public_id
                                                            and ti.result_version = v.version
                                                            and ti.session_public_id = any(?)) as mine
                                      from transaction_pattern_version v where v.pattern_id = p.id and v.state in %s
                                      order by (v.state = 'CONFIRMED') desc, v.version desc limit 1) lv on true
                        where p.archived_at is null and (h.session is null or not %s)
                        order by greatest(h.at, lv.changed) desc nulls last limit %d"""
                        .formatted(LIVE, TESTED.formatted("h.session"), MOST_ITEMS),
                (rs, n) -> {
                    var missing = new ArrayList<String>();
                    if (!rs.getBoolean("exchanges")) {
                        missing.add("business-model");
                    }
                    if (!rs.getBoolean("money")) {
                        missing.add("money-flow");
                    }
                    if (!rs.getBoolean("trust")) {
                        missing.add("trust");
                    }
                    if (!rs.getBoolean("dispute")) {
                        missing.add("dispute");
                    }
                    if (!rs.getBoolean("risk")) {
                        missing.add("cost-owners");
                    }
                    var extra = new LinkedHashMap<String, Object>();
                    extra.put("missing", missing);
                    var session = rs.getString("session");
                    return new Item(TRANSACTION_PATTERN, rs.getString("public_id"), rs.getBoolean("own"),
                            rs.getBoolean("here"),
                            session != null && session.startsWith("SES-") ? session : null,
                            latest(instant(rs, "at"), instant(rs, "changed")), rs.getString("state"),
                            rs.getString("area"), rs.getString("name"), classification(rs.getString("classification")),
                            null, rs.getString("experience"), extra);
                },
                own, sub, own, here, sub, own, own);
    }

    /** The opportunities EdrakQi made of the person's experiences, still open; they inherit the experience's standing. */
    private List<Item> opportunities(List<Item> experiences) {
        if (experiences.isEmpty()) {
            return List.of();
        }
        var of = new HashMap<String, Item>();
        experiences.forEach(e -> of.put(e.ref(), e));
        return jdbc.query("""
                        select public_id, state, experience_public_id, domain_code, updated_at from opportunity
                        where experience_public_id = any(?) and state not in ('DECLINED', 'WITHDRAWN', 'BUILT')
                        order by updated_at desc limit %d""".formatted(MOST_ITEMS),
                (rs, n) -> {
                    var experience = of.get(rs.getString("experience_public_id"));
                    return new Item(OPPORTUNITY, rs.getString("public_id"), experience.own(), experience.here(),
                            experience.sessionRef(), instant(rs, "updated_at"), rs.getString("state"),
                            rs.getString("domain_code") == null ? experience.area() : rs.getString("domain_code"), null,
                            experience.classification(), null, experience.ref(), Map.of());
                },
                (Object) of.keySet().toArray(String[]::new));
    }

    // ── what comes next on its line ───────────────────────────────────────

    /** The next step of an item, or null when nothing is left to do on it. */
    @SuppressWarnings("unchecked")
    NextStep nextStep(Item item) {
        var confirmed = "CONFIRMED".equals(item.state());
        return switch (item.kind()) {
            case PAIN -> !confirmed ? awaiting(item)
                    : item.experienceRef() == null ? new NextStep(PROPOSE_EXPERIENCE, null, "The pain " + item.ref()
                    + " is confirmed and no experience answers it yet: ask what should happen for them instead, and "
                    + "propose it with edrak.propose_experience in their words.")
                    : !Boolean.TRUE.equals(item.extra().get("solved")) ? new NextStep(PROPOSE_SOLUTION, null,
                    "The pain " + item.ref() + " is confirmed and nothing they said removes it yet: ask what would, "
                            + "and propose it with edrak.propose_solution against " + item.ref() + ".")
                    : null;
            case EXPERIENCE -> !confirmed ? awaiting(item) : experienceStep(item);
            case SOLUTION -> !confirmed ? awaiting(item)
                    : item.experienceRef() == null && "NEW_EXPERIENCE".equals(item.extra().get("kind"))
                    ? new NextStep(PROPOSE_EXPERIENCE, null, "The solution " + item.ref() + " is confirmed as a new "
                    + "experience and none is proposed for it yet: ask how it goes for them, and propose it with "
                    + "edrak.propose_experience in their words.")
                    : null;
            case TRANSACTION_PATTERN -> {
                if (!confirmed) {
                    yield awaiting(item);
                }
                var missing = (List<String>) item.extra().getOrDefault("missing", List.of());
                yield missing.isEmpty() ? null : new NextStep(PROPOSE_TRANSACTION_PATTERN, missing.getFirst(),
                        "The transaction pattern " + item.ref() + " does not yet say its " + missing.getFirst()
                                + ": ask them, and propose a new version of it with "
                                + "edrak.propose_transaction_pattern (supersedes " + item.ref() + ") in their words.");
            }
            case OPPORTUNITY -> switch (item.state() == null ? "" : item.state()) {
                case "CANDIDATE" -> new NextStep(AWAIT_QUALIFICATION, null, "EdrakQi made an opportunity of "
                        + item.experienceRef() + "; a person with authority qualifies it. Nothing to ask; promise no "
                        + "date.");
                case "QUALIFIED" -> new NextStep(AWAIT_OFFER, null, "The opportunity " + item.ref() + " is qualified "
                        + "and waits to be offered. Nothing to ask; promise no date.");
                case "OFFERED" -> new NextStep(ANSWER_OFFER, null, "The opportunity " + item.ref() + " was offered "
                        + "and waits on its answer: read it from your session's events and answer it there.");
                case "TAKEN_UP", "BUILD_REQUESTED" -> new NextStep(AWAIT_BUILD, null, "The opportunity " + item.ref()
                        + " was taken up and waits to be built. Tell them it is under way; promise no date.");
                default -> null;
            };
            default -> null;
        };
    }

    private static NextStep awaiting(Item item) {
        return new NextStep(AWAIT_CONFIRMATION, null, "The " + item.kind().toLowerCase(java.util.Locale.ROOT)
                .replace('_', ' ') + " " + item.ref() + " is proposed and waits for a person with authority to "
                + "confirm it: tell them it is under review, never that it is accepted, and go on from it.");
    }

    /**
     * A confirmed experience's next step, from its readiness as recorded (the facets with nothing behind them, in
     * ECD-001's order): the first missing one — a money, trust, dispute, cost or business-model facet as a
     * transaction pattern. Without a readable readiness, a pattern when none of it is proposed or confirmed.
     */
    private NextStep experienceStep(Item item) {
        String facet = null;
        var reader = journeys.getIfAvailable();
        var read = false;
        if (reader != null) {
            try {
                var journey = reader.journeyAsRecorded(item.ref(), CallerIdentity.system("edrakqi-continuity"));
                if (journey != null && journey.readiness() != null) {
                    read = true;
                    facet = journey.readiness().facets().stream().filter(f -> "MISSING".equals(f.status()))
                            .map(ExperienceJourneyService.FacetCoverage::code).findFirst().orElse(null);
                }
            } catch (RuntimeException unread) {
                log.debug("The readiness of {} was not read for its continuity: {}", item.ref(), unread.getMessage());
            }
        }
        if (!read && !Boolean.TRUE.equals(jdbc.queryForObject("""
                select exists (select 1 from transaction_pattern_version v join transaction_pattern p
                               on p.id = v.pattern_id where v.experience_refs @> array[?]::text[]
                               and v.state in ('PROPOSED', 'CONFIRMED') and p.archived_at is null)""",
                Boolean.class, item.ref()))) {
            facet = "business-model";
        }
        if (facet == null) {
            return null;
        }
        if (PATTERN_FACETS.contains(facet)) {
            return new NextStep(PROPOSE_TRANSACTION_PATTERN, facet, "The experience " + item.ref() + " is confirmed "
                    + "and still lacks " + facet + ": ask how value changes hands in it — who gives what to whom, "
                    + "when money moves, who carries the risk — and propose it with edrak.propose_transaction_pattern "
                    + "naming " + item.ref() + " in experienceRefs.");
        }
        return new NextStep(FILL_FACET, facet, "The experience " + item.ref() + " is confirmed and still lacks its "
                + facet + " facet: ask them, and propose what they say in their words, naming " + item.ref() + ".");
    }

    // ── internals ─────────────────────────────────────────────────────────

    /** The start of the person's own first words in a conversation: a turn attributed to them, not composed for them. */
    private String firstWords(String sessionPublicId, String sub) {
        var words = jdbc.queryForList("""
                select t.text from agent_session_turn t join agent_session s on s.id = t.session_id
                where s.public_id = ? and t.role = 'HUMAN' and t.speaker_principal_ref = ? and t.composed_by is null
                order by t.sequence limit 1""", String.class, sessionPublicId, sub);
        return words.isEmpty() || words.getFirst() == null ? null : clip(words.getFirst(), properties.quoteChars());
    }

    static boolean within(Classification c, Classification ceiling) {
        return ceiling.isAtLeastAsSensitiveAs(c == null ? Classification.INTERNAL : c);
    }

    private static Classification classification(String name) {
        if (name == null || name.isBlank()) {
            return Classification.INTERNAL;
        }
        try {
            return Classification.valueOf(name.strip());
        } catch (IllegalArgumentException unknown) {
            // Unknown is never below the ceiling.
            return Classification.RESTRICTED;
        }
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp at = rs.getTimestamp(column);
        return at == null ? null : at.toInstant();
    }

    private static Instant latest(Instant a, Instant b) {
        return a == null ? b : b == null ? a : a.isAfter(b) ? a : b;
    }

    static String clip(String s, int most) {
        if (s == null) {
            return null;
        }
        var flat = s.strip().replaceAll("\\s+", " ");
        if (flat.length() <= most) {
            return flat;
        }
        var end = Character.isHighSurrogate(flat.charAt(most - 2)) ? most - 2 : most - 1;
        return flat.substring(0, end) + "…";
    }
}
