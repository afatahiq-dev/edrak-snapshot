package com.isc.edrak.session.nextmove;

import com.isc.edrak.acquisition.AcquisitionRequestRepository;
import com.isc.edrak.acquisition.AcquisitionState;
import com.isc.edrak.acquisition.FacetInsistence;
import com.isc.edrak.acquisition.VisionAsks;
import com.isc.edrak.common.Classification;
import com.isc.edrak.pain.PainObservations;
import com.isc.edrak.review.ExperienceJourneyService;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.AgentSession;
import com.isc.edrak.session.AgentSessionRepository;
import com.isc.edrak.session.topic.ConversationTopicShifted;
import com.isc.edrak.session.topic.ConversationTopics;
import com.isc.edrak.session.topic.Topic;
import com.isc.edrak.suggestion.HelixSuggestionAnswered;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * What the sync's next move stands on that is too heavy for the sync itself, read off its thread and landing on a
 * later sync: the confirmed experiences the agent recalled in this conversation (their answers are on the wire), the
 * facets the experience in focus still lacks (its readiness, as recorded), and which of the vision statements asked
 * here nothing confirmed addresses yet (the constitutional gate's own query) — and what Helix suggested for this
 * conversation in its background (ADR-053 amendment 3) that the agent has not yet put to the person.
 *
 * <p>Read at most once per {@code refresh} per conversation, one read at a time; nothing here fails a sync. What it
 * reads is held in memory only: lost on a restart, read again on the next sync, and forgotten when the conversation
 * moves to another topic.
 *
 * <p><strong>Helix follows the topic</strong> (ADR-079 part 4). In SES-00000995 Helix's suggestions were selected by
 * the conversation alone, so ten about making games (SUG-825…834, from ENR-00000234) were offered for 20 minutes of
 * surplus design. Once the conversation has moved, only what was asked under the topic it is on now is offered: its
 * own background requests that name the current topic version (or, from before V119, were asked after the shift), and
 * suggestions about an experience in focus since the shift that were asked after it. On the opening topic nothing
 * changes.
 *
 * <p><strong>An answer to Helix lands at once</strong> (24 October 2026). A suggestion the person declined — in this
 * conversation, or in any other (the same person, as {@link PainObservations#personOf} names them) — is not offered
 * again; and an outcome recorded from this conversation takes the suggestion out of what was read now, not on the
 * read after the next {@code refresh}. In SES-00001000 a DECLINED from Nawaar was not recorded, because the person had
 * declined it in another session, and the move stood.
 */
@Component
public class NextMoveGround {

    private static final Logger log = LoggerFactory.getLogger(NextMoveGround.class);

    /** The tools whose answers name experiences that serve what the conversation is about. */
    static final List<String> RECALLS = List.of("edrak.recall_experience", "edrak.find_similar_experiences");
    /** The most recall answers one read looks at, newest first. */
    private static final int MOST_RECALLS = 20;
    private static final int BODY_CHARS = 262_144;

    /**
     * One conversation's ground.
     *
     * @param recalled    confirmed experiences its agent's recalls returned, newest first, within its clearance
     * @param facets      per experience in focus, the facets with nothing on the record behind them, in ECD-001's order
     * @param unaddressed per experience a vision statement was asked about here, the statement codes still unaddressed
     * @param helix       Helix's suggestions for this conversation — asked in its background, or about an experience in
     *                    focus here — with no outcome recorded from it yet, facets first, within its clearance
     * @param drafted     per experience in focus, its latest version as the clearance may read it, whatever its state:
     *                    what a FILL_FACET for a structural facet pre-fills, and whether a version carrying the facet
     *                    was already proposed
     */
    public record Ground(Instant readAt, List<Recalled> recalled, Map<String, List<Facet>> facets,
                         Map<String, Set<String>> unaddressed, List<HelixSaid> helix, Map<String, Drafted> drafted) {

        public Ground {
            helix = helix == null ? List.of() : List.copyOf(helix);
            drafted = drafted == null ? Map.of() : Map.copyOf(drafted);
        }

        public Ground(Instant readAt, List<Recalled> recalled, Map<String, List<Facet>> facets,
                      Map<String, Set<String>> unaddressed, List<HelixSaid> helix) {
            this(readAt, recalled, facets, unaddressed, helix, Map.of());
        }

        public Ground(Instant readAt, List<Recalled> recalled, Map<String, List<Facet>> facets,
                      Map<String, Set<String>> unaddressed) {
            this(readAt, recalled, facets, unaddressed, List.of());
        }

        /** The same ground without one suggestion, and due to be read again. */
        Ground without(String suggestionRef) {
            return new Ground(Instant.EPOCH, recalled, facets, unaddressed,
                    helix.stream().filter(h -> !h.ref().equals(suggestionRef)).toList(), drafted);
        }
    }

    /**
     * An experience's latest version, as {@code edrak.propose_experience} takes it: what a hand-back for a structural
     * facet pre-fills, so the agent adds only the facet. The readiness reads the latest confirmed version; this is the
     * latest of any state, so a version proposed with the facet counts as delivered.
     *
     * @param fields the version's fields by the tool's parameter names; empty ones left out
     */
    public record Drafted(String code, long version, String state, Map<String, Object> fields) {

        public Drafted {
            fields = fields == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(fields));
        }
    }

    /**
     * One of Helix's suggestions the conversation's next move may rest on: its words, and for a facet, which facet
     * and the question to ask. Never anyone's words, never ISC's knowledge.
     *
     * @param facetCode null unless Helix answered about a missing facet (FACETS)
     * @param question  the question to ask a person for that facet; null otherwise
     */
    public record HelixSaid(String ref, String kind, String text, String facetCode, String question,
                            String experienceRef, String enrichmentRef) {
    }

    /** A confirmed experience a recall in this conversation returned, and when. */
    public record Recalled(String ref, String name, Instant at) {
    }

    /** One facet with nothing behind it, its question, and the open request that asks for it, if one stands. */
    public record Facet(String code, String title, String question, String requestRef) {
    }

    private final AgentSessionRepository sessions;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final ObjectProvider<ExperienceJourneyService> journeys;
    private final ObjectProvider<AcquisitionRequestRepository> requests;
    private final ObjectProvider<VisionAsks> vision;
    private final NextMoveProperties properties;
    private final Clock clock;

    private final Map<String, Ground> grounds = new ConcurrentHashMap<>();
    /** What each conversation is about now (ADR-079); none in a test that builds the ground by hand. */
    private ObjectProvider<ConversationTopics> topics;
    /** Who the person is across conversations, for a decline anywhere; none in a test that builds the ground by hand. */
    private ObjectProvider<PainObservations> people;
    /** EdrakQi's insistence on an experience in play here (ADR-088); none in a test that builds the ground by hand. */
    private ObjectProvider<FacetInsistence> insistence;
    /** Per conversation and experience, insisted on in play already (or found insisted on): never asked twice. */
    private final Set<String> insisted = ConcurrentHashMap.newKeySet();
    private final Set<String> reading = ConcurrentHashMap.newKeySet();
    /** Readiness and the gate's query can take a while; never on a sync's thread. */
    private final ExecutorService readers = Executors.newFixedThreadPool(2, runnable -> {
        var thread = new Thread(runnable, "edrak-next-move-ground");
        thread.setDaemon(true);
        return thread;
    });

    public NextMoveGround(AgentSessionRepository sessions, JdbcTemplate jdbc, ObjectMapper json,
                          ObjectProvider<ExperienceJourneyService> journeys,
                          ObjectProvider<AcquisitionRequestRepository> requests, ObjectProvider<VisionAsks> vision,
                          NextMoveProperties properties, Clock clock) {
        this.sessions = sessions;
        this.jdbc = jdbc;
        this.json = json;
        this.journeys = journeys;
        this.requests = requests;
        this.vision = vision;
        this.properties = properties;
        this.clock = clock;
    }

    @Autowired(required = false)
    public void setTopics(ObjectProvider<ConversationTopics> topics) {
        this.topics = topics;
    }

    @Autowired(required = false)
    public void setPeople(ObjectProvider<PainObservations> people) {
        this.people = people;
    }

    @Autowired(required = false)
    public void setInsistence(ObjectProvider<FacetInsistence> insistence) {
        this.insistence = insistence;
    }

    /**
     * An outcome on a Helix suggestion was recorded from a conversation: the suggestion leaves what was read for it
     * now, and the ground is read again on the next sync, so the move does not stand for another {@code refresh}.
     * After the outcome's commit; it may publish with no transaction open.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onSuggestionAnswered(HelixSuggestionAnswered answered) {
        if (answered == null || answered.sessionPublicId() == null) {
            return;
        }
        grounds.computeIfPresent(answered.sessionPublicId(), (k, g) -> g.without(answered.suggestionRef()));
    }

    @PreDestroy
    void stop() {
        readers.shutdownNow();
    }

    /**
     * The conversation moved to another topic: what was read of it is the old topic's, so it is forgotten and the next
     * sync reads it again. Published after the shift has committed, outside any transaction.
     */
    @EventListener
    public void onTopicShifted(ConversationTopicShifted shifted) {
        if (shifted.sessionPublicId() != null) {
            grounds.remove(shifted.sessionPublicId());
        }
    }

    /** The conversation's current topic; null when topics are not followed here (the opening topic's behaviour). */
    private Topic topicOf(AgentSession session) {
        var follower = topics == null ? null : topics.getIfAvailable();
        if (follower == null) {
            return null;
        }
        try {
            return follower.current(session);
        } catch (RuntimeException unread) {
            log.debug("{}: the topic was not read: {}", session.getPublicId(), unread.getMessage());
            return null;
        }
    }

    /** What was last read for the conversation, or null before the first read lands. */
    public Ground of(String sessionPublicId) {
        return grounds.get(sessionPublicId);
    }

    /** Reads the conversation again off the caller's thread, unless it was read within {@code refresh}. */
    public void refreshIfDue(String sessionPublicId) {
        var last = grounds.get(sessionPublicId);
        if (last != null && last.readAt().plus(properties.refresh()).isAfter(clock.instant())) {
            return;
        }
        if (!reading.add(sessionPublicId)) {
            return;
        }
        try {
            readers.submit(() -> {
                try {
                    readNow(sessionPublicId);
                } catch (RuntimeException failure) {
                    log.warn("{}: what the next move stands on was not read: {}", sessionPublicId, failure.getMessage());
                } finally {
                    reading.remove(sessionPublicId);
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException stopping) {
            reading.remove(sessionPublicId);
        }
    }

    /** Reads the conversation now, on the caller's thread, and keeps what it read. */
    public Ground readNow(String sessionPublicId) {
        var session = sessions.findByPublicId(sessionPublicId).orElse(null);
        if (session == null) {
            return null;
        }
        var recalled = recalled(session);
        insistOnWhatIsInPlay(session, recalled);
        var facets = facets(session);
        var topic = topicOf(session);
        var inFocus = new LinkedHashSet<String>();
        if (topic == null || topic.opening() || topic.shiftedAt() == null) {
            inFocus.addAll(facets.keySet());
            recalled.forEach(r -> inFocus.add(r.ref()));
        } else {
            // After a shift, only experiences that came up on the new topic bring their suggestions.
            inFocus.addAll(pressedSince(session, topic.shiftedAt()));
            recalled.stream().filter(r -> !r.at().isBefore(topic.shiftedAt())).forEach(r -> inFocus.add(r.ref()));
        }
        var ground = new Ground(clock.instant(), recalled, facets, unaddressed(session),
                helix(session, inFocus, topic), drafted(session, pressed(session, facets.keySet())));
        grounds.put(sessionPublicId, ground);
        return ground;
    }

    // ── an experience in play is insisted on (ADR-088) ────────────────────

    /**
     * The experiences in play in this conversation that no pain or solution named, so EdrakQi never insisted on their
     * facets here: one proposed from it ({@code edrak.propose_experience}), a confirmed one its agent recalled and then
     * named to the person, and one negotiated with this agent in it — the negotiation's experience, or the one its
     * agreed draft became. Until 26 October insistence began only when a pain or a solution named an experience, so
     * an experience an agent proposed, or a draft composed from a pain alone, got no facet moves at all. And, first,
     * the experiences the conversation was opened to continue (ADR-104).
     */
    List<String> inPlay(AgentSession session, List<Recalled> recalled) {
        var id = session.getPublicId();
        // What the conversation was opened to continue (ADR-104) is in play from its first sync.
        var out = new LinkedHashSet<String>(com.isc.edrak.session.continuity.Continuation.experiencesOf(
                session.getContext()));
        out.addAll(jdbc.queryForList("""
                select distinct result_public_id from tool_invocation
                where session_public_id = ? and tool_name = 'edrak.propose_experience'
                  and result_public_id like 'EXP-%'""", String.class, id));
        out.addAll(jdbc.queryForList("""
                select distinct coalesce(n.proposed_experience_ref, n.experience_ref) from negotiation n
                where exists (select 1 from negotiation_notice nn where nn.negotiation_id = n.id
                              and nn.session_public_id = ?)
                  and coalesce(n.proposed_experience_ref, n.experience_ref) is not null""", String.class, id));
        if (!recalled.isEmpty()) {
            var said = jdbc.queryForList("select text from agent_session_turn where session_id = ? and role = 'AGENT' "
                    + "order by sequence desc limit 60", String.class, session.getId()).stream()
                    .filter(t -> t != null).map(NextMoveCues::folded).toList();
            recalled.stream().filter(r -> SyncNextMove.named(said, r.ref(), r.name())).forEach(r -> out.add(r.ref()));
        }
        out.removeIf(r -> r == null || r.isBlank());
        return List.copyOf(out);
    }

    /** Insists, once per conversation and experience, on each experience in play not yet insisted on here. */
    private void insistOnWhatIsInPlay(AgentSession session, List<Recalled> recalled) {
        var relay = insistence == null ? null : insistence.getIfAvailable();
        if (relay == null) {
            return;
        }
        List<String> refs;
        try {
            refs = inPlay(session, recalled);
        } catch (RuntimeException unread) {
            log.debug("{}: the experiences in play were not read: {}", session.getPublicId(), unread.getMessage());
            return;
        }
        if (refs.isEmpty()) {
            return;
        }
        var already = new LinkedHashSet<>(pressedSince(session, Instant.EPOCH));
        var clearance = session.getClearance() == null ? Classification.INTERNAL : session.getClearance();
        // Read as the conversation may: an experience above its clearance is not insisted on into it.
        var caller = new CallerIdentity("edrakqi-next-move", com.isc.edrak.security.ActorType.SYSTEM, null,
                "PLATFORM", clearance, Set.of(CallerIdentity.SCOPE_READ, CallerIdentity.SCOPE_PROPOSE));
        for (var ref : refs) {
            if (already.contains(ref) || !insisted.add(session.getPublicId() + "|" + ref)) {
                continue;
            }
            try {
                relay.insistInPlay(session.getPublicId(), ref, caller);
            } catch (RuntimeException failure) {
                log.debug("{}: the facets of {} in play were not insisted on: {}", session.getPublicId(), ref,
                        failure.getMessage());
            }
        }
    }

    // ── what the agent recalled ───────────────────────────────────────────

    /**
     * The confirmed experiences the agent's recalls in this conversation returned: the calls tagged with the session,
     * and those that named no session on an MCP channel this session was bound to at the time (the wire's own rule,
     * {@code WireDialogue}). Each within the session's clearance and still confirmed.
     */
    @SuppressWarnings("unchecked")
    List<Recalled> recalled(AgentSession session) {
        var id = session.getPublicId();
        var channels = jdbc.queryForList("select distinct mcp_session_id from mcp_exchange "
                + "where session_public_id = ? and mcp_session_id is not null", String.class, id);
        var began = new LinkedHashMap<String, List<Map.Entry<Instant, String>>>();
        if (!channels.isEmpty()) {
            jdbc.query("""
                            select mcp_session_id, session_public_id, min(occurred_at) as began from mcp_exchange
                            where mcp_session_id = any(?) and session_public_id is not null
                            group by mcp_session_id, session_public_id""",
                    (org.springframework.jdbc.core.RowCallbackHandler) rs -> began
                            .computeIfAbsent(rs.getString("mcp_session_id"), k -> new ArrayList<>())
                            .add(Map.entry(rs.getTimestamp("began").toInstant(), rs.getString("session_public_id"))),
                    (Object) channels.toArray(String[]::new));
            began.values().forEach(l -> l.sort(Map.Entry.comparingByKey()));
        }
        var rows = jdbc.query("select occurred_at, session_public_id, mcp_session_id, left(response_body, "
                        + BODY_CHARS + ") as response from mcp_exchange where direction = 'INBOUND' "
                        + "and outcome = 'ANSWERED' and tool_name = any(?) and (session_public_id = ? "
                        + "or (session_public_id is null and mcp_session_id = any(?))) "
                        + "order by occurred_at desc limit " + MOST_RECALLS,
                (rs, n) -> new Object[]{rs.getTimestamp("occurred_at").toInstant(), rs.getString("session_public_id"),
                        rs.getString("mcp_session_id"), rs.getString("response")},
                RECALLS.toArray(String[]::new), id, channels.toArray(String[]::new));
        var out = new ArrayList<Recalled>();
        var seen = new LinkedHashSet<String>();
        var clearance = session.getClearance() == null ? Classification.INTERNAL : session.getClearance();
        for (var row : rows) {
            var at = (Instant) row[0];
            if (row[1] == null && !id.equals(owner(began.getOrDefault((String) row[2], List.of()), at))) {
                continue;
            }
            Object body;
            try {
                body = row[3] == null ? null : json.readValue((String) row[3], Object.class);
            } catch (RuntimeException unreadable) {
                continue;
            }
            if (!(body instanceof Map<?, ?> answer) || !(answer.get("experiences") instanceof List<?> experiences)) {
                continue;
            }
            for (var item : experiences) {
                if (!(item instanceof Map<?, ?> e)) {
                    continue;
                }
                var ref = e.get("canonicalPublicId") instanceof String s ? s : null;
                if (ref == null || !"CONFIRMED".equals(e.get("state")) || !seen.add(ref)) {
                    continue;
                }
                var confirmed = confirmedName(ref, clearance);
                if (confirmed != null) {
                    out.add(new Recalled(ref, confirmed, at));
                }
            }
        }
        return List.copyOf(out);
    }

    /** The session a channel was bound to at {@code at}: the latest to begin on it before then, or the first. */
    static String owner(List<Map.Entry<Instant, String>> began, Instant at) {
        String found = began.isEmpty() ? null : began.getFirst().getValue();
        for (var b : began) {
            if (!b.getKey().isAfter(at)) {
                found = b.getValue();
            }
        }
        return found;
    }

    /** The name of the experience's latest confirmed version, when the clearance may read it; else null. */
    String confirmedName(String ref, Classification clearance) {
        var rows = jdbc.queryForList("""
                select v.name, v.classification from experience e join experience_version v on v.experience_id = e.id
                where e.public_id = ? and v.state = 'CONFIRMED' order by v.version desc limit 1""", ref);
        if (rows.isEmpty()) {
            return null;
        }
        var row = rows.getFirst();
        try {
            return clearance.isAtLeastAsSensitiveAs(Classification.valueOf(String.valueOf(row.get("classification"))))
                    ? String.valueOf(row.get("name")) : null;
        } catch (IllegalArgumentException unknown) {
            return null;
        }
    }

    // ── the experience in focus, and what the vision asks of it ───────────

    /** The experiences EdrakQi insisted on in this session (ACQUISITION_REQUEST, standing MISSING_FACETS v<n>). */
    private Map<String, List<Facet>> facets(AgentSession session) {
        var reader = journeys.getIfAvailable();
        var register = requests.getIfAvailable();
        var out = new LinkedHashMap<String, List<Facet>>();
        if (reader == null) {
            return out;
        }
        var refs = jdbc.queryForList("""
                select distinct payload -> 'institutionalContext' -> 'provenanceRefs' ->> 0 from agent_session_event
                where session_id = ? and event_type = 'INTERVENTION' and payload ->> 'type' = 'ACQUISITION_REQUEST'
                  and payload -> 'institutionalContext' ->> 'standing' like 'MISSING_FACETS%'""",
                String.class, session.getId());
        for (var ref : refs) {
            if (ref == null || ref.isBlank()) {
                continue;
            }
            try {
                var journey = reader.journeyAsRecorded(ref, CallerIdentity.system("edrakqi-next-move"));
                if (journey == null || journey.readiness() == null) {
                    continue;
                }
                var open = new LinkedHashMap<String, String>();
                if (register != null) {
                    for (var request : register.findByForCycleOrderByOpenedAtDesc(journey.publicId())) {
                        if (request.getState() == AcquisitionState.OPEN) {
                            open.putIfAbsent(request.getFacetCode(), request.getPublicId());
                        }
                    }
                }
                out.put(ref, journey.readiness().facets().stream().filter(f -> "MISSING".equals(f.status()))
                        .map(f -> new Facet(f.code(), f.title(), f.question(), open.get(f.code()))).toList());
            } catch (RuntimeException unread) {
                log.debug("{}: the readiness of {} was not read: {}", session.getPublicId(), ref, unread.getMessage());
            }
        }
        return out;
    }

    /** How many of Helix's suggestions one read keeps for the moves. */
    private static final int MOST_HELIX = 10;

    /** The experiences EdrakQi insisted on here (MISSING_FACETS) since {@code since}. */
    private List<String> pressedSince(AgentSession session, Instant since) {
        return jdbc.queryForList("""
                select distinct payload -> 'institutionalContext' -> 'provenanceRefs' ->> 0 from agent_session_event
                where session_id = ? and event_type = 'INTERVENTION' and payload ->> 'type' = 'ACQUISITION_REQUEST'
                  and payload -> 'institutionalContext' ->> 'standing' like 'MISSING_FACETS%' and created_at >= ?""",
                String.class, session.getId(), java.sql.Timestamp.from(since)).stream()
                .filter(r -> r != null && !r.isBlank()).toList();
    }

    /**
     * Helix's suggestions for this conversation (ADR-053 amendment 3): those its background requests brought, and
     * those about an experience in focus here, that no outcome recorded from this conversation answers yet — the
     * agent put it to the person, or the person's words citing it were proposed. Facets first, oldest first, and only
     * within the conversation's clearance.
     *
     * <p>After a shift ({@code topic} past its opening version), only those asked under the current topic: the
     * conversation's own requests naming its version (or, unnamed, asked after the shift), and requests from elsewhere
     * about an experience in focus that were asked after the shift (ADR-079 part 4).
     */
    @SuppressWarnings("unchecked")
    List<HelixSaid> helix(AgentSession session, Set<String> inFocus, Topic topic) {
        var clearance = session.getClearance() == null ? Classification.INTERNAL : session.getClearance();
        var moved = topic != null && !topic.opening() && topic.shiftedAt() != null;
        var which = moved
                ? "((r.input ->> 'sessionRef' = ? and " + com.isc.edrak.enrichment.TopicAsks.condition("r") + ") "
                        + "or (s.experience_ref = any(?) and r.input ->> 'sessionRef' is distinct from ? "
                        + "and r.requested_at >= ?))"
                : "(r.input ->> 'sessionRef' = ? or s.experience_ref = any(?))";
        var args = new ArrayList<Object>();
        args.add(session.getPublicId());
        if (moved) {
            args.addAll(com.isc.edrak.enrichment.TopicAsks.args(topic));
        }
        args.add(inFocus.toArray(String[]::new));
        if (moved) {
            args.add(session.getPublicId());
            args.add(java.sql.Timestamp.from(topic.shiftedAt()));
        }
        // Asked about the conversation in an area EdrakQi then told it does not cover it: chosen for that area, not
        // for this conversation (SES-00001265). What was asked about an experience in focus stays.
        args.add(com.isc.edrak.session.area.AreaMisfits.told(jdbc, session.getPublicId()).keySet()
                .toArray(String[]::new));
        args.add(session.getPublicId());
        // Declined by this person anywhere: they were asked, and said it is not how it is for them.
        args.add(personKeys(session).toArray(String[]::new));
        var rows = jdbc.query("""
                        select s.public_id, s.kind, s.text, s.detail::text as detail, s.experience_ref, s.enrichment_ref,
                               s.classification
                        from helix_suggestion s join enrichment_request r on r.public_id = s.enrichment_ref
                        where r.trigger = 'AUTOMATIC'
                          and %s
                          and not (r.experience_id is null and r.kind in ('SIMILAR_EXPERIENCES', 'KNOWLEDGE',
                                   'TRANSACTION_PATTERNS') and r.area_code = any(?))
                          and not exists (select 1 from helix_suggestion_outcome o
                                          where o.suggestion_id = s.id and (o.session_public_id = ?
                                                or (o.outcome = 'DECLINED' and o.person_key = any(?))))
                        order by case when r.kind = 'FACETS' then 0 else 1 end, s.created_at, s.public_id
                        limit 40""".formatted(which),
                (rs, n) -> new Object[]{rs.getString("public_id"), rs.getString("kind"), rs.getString("text"),
                        rs.getString("detail"), rs.getString("experience_ref"), rs.getString("enrichment_ref"),
                        rs.getString("classification")},
                args.toArray());
        var out = new ArrayList<HelixSaid>();
        for (var row : rows) {
            try {
                if (!clearance.isAtLeastAsSensitiveAs(Classification.valueOf((String) row[6]))) {
                    continue;
                }
            } catch (IllegalArgumentException unknown) {
                continue;
            }
            Map<String, Object> detail;
            try {
                detail = row[3] == null ? Map.of() : (Map<String, Object>) json.readValue((String) row[3], Map.class);
            } catch (RuntimeException unreadable) {
                detail = Map.of();
            }
            out.add(new HelixSaid((String) row[0], (String) row[1], (String) row[2],
                    detail.get("facetCode") instanceof String f ? f : null,
                    detail.get("question") instanceof String q ? q : null, (String) row[4], (String) row[5]));
            if (out.size() >= MOST_HELIX) {
                break;
            }
        }
        return List.copyOf(out);
    }

    /**
     * Who the person of this conversation is, as an outcome on a suggestion keys them ({@link PainObservations#personOf}
     * of the whole conversation): empty when that cannot be told here.
     */
    private List<String> personKeys(AgentSession session) {
        var source = people == null ? null : people.getIfAvailable();
        if (source == null) {
            return List.of();
        }
        try {
            return List.of(source.personOf(session, "").key());
        } catch (RuntimeException unread) {
            log.debug("{}: the person was not named for Helix's suggestions: {}", session.getPublicId(),
                    unread.getMessage());
            return List.of();
        }
    }

    // ── what a structural facet's hand-back pre-fills ─────────────────────

    /** The experiences EdrakQi insisted on here, whether or not their readiness could be read, and those it read. */
    private Set<String> pressed(AgentSession session, Set<String> read) {
        var out = new LinkedHashSet<>(read);
        out.addAll(pressedSince(session, Instant.EPOCH));
        return out;
    }

    /**
     * Each experience's latest version, by the tool's parameter names, within the session's clearance. Never a version
     * withdrawn on the person's word (ADR-081 decision 5): a hand-back pre-filled from it would put back the words the
     * person took back, and its fields would count as delivered. The latest version still standing is read instead.
     */
    Map<String, Drafted> drafted(AgentSession session, Set<String> refs) {
        var clearance = session.getClearance() == null ? Classification.INTERNAL : session.getClearance();
        var out = new LinkedHashMap<String, Drafted>();
        for (var ref : refs) {
            try {
                jdbc.query("""
                                select e.code, v.version, v.state, v.classification, v.name, v.intent,
                                       v.desired_human_outcome, v.desired_business_outcome, v.persona_codes,
                                       v.domain_codes, v.trigger_description, v.preconditions, v.principle_codes,
                                       v.interaction_budget, v.capability_refs, v.pattern_codes, v.knowledge_refs
                                from experience e join experience_version v on v.experience_id = e.id
                                where e.public_id = ? and v.state <> 'WITHDRAWN'
                                order by v.version desc limit 1""",
                        (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
                            var classification = Classification.valueOf(rs.getString("classification"));
                            if (!clearance.isAtLeastAsSensitiveAs(classification)) {
                                return;
                            }
                            var fields = new LinkedHashMap<String, Object>();
                            text(fields, "name", rs.getString("name"));
                            text(fields, "intent", rs.getString("intent"));
                            text(fields, "desiredHumanOutcome", rs.getString("desired_human_outcome"));
                            text(fields, "desiredBusinessOutcome", rs.getString("desired_business_outcome"));
                            list(fields, "personaCodes", rs.getArray("persona_codes"));
                            list(fields, "domainCodes", rs.getArray("domain_codes"));
                            text(fields, "trigger", rs.getString("trigger_description"));
                            list(fields, "preconditions", rs.getArray("preconditions"));
                            list(fields, "principleCodes", rs.getArray("principle_codes"));
                            if (rs.getObject("interaction_budget") instanceof Number budget) {
                                fields.put("interactionBudget", budget.intValue());
                            }
                            list(fields, "capabilityRefs", rs.getArray("capability_refs"));
                            list(fields, "patternCodes", rs.getArray("pattern_codes"));
                            list(fields, "knowledgeRefs", rs.getArray("knowledge_refs"));
                            fields.put("classification", classification.name());
                            out.put(ref, new Drafted(rs.getString("code"), rs.getLong("version"),
                                    rs.getString("state"), fields));
                        }, ref);
            } catch (RuntimeException unread) {
                log.debug("{}: the latest version of {} was not read: {}", session.getPublicId(), ref,
                        unread.getMessage());
            }
        }
        return out;
    }

    private static void text(Map<String, Object> fields, String name, String value) {
        if (value != null && !value.isBlank()) {
            fields.put(name, value);
        }
    }

    private static void list(Map<String, Object> fields, String name, java.sql.Array array)
            throws java.sql.SQLException {
        if (array == null) {
            return;
        }
        var kept = java.util.Arrays.stream((Object[]) array.getArray())
                .filter(v -> v != null && !String.valueOf(v).isBlank()).map(String::valueOf).toList();
        if (!kept.isEmpty()) {
            fields.put(name, kept);
        }
    }

    /** Per experience a vision statement was asked about here, the codes nothing confirmed addresses yet. */
    @SuppressWarnings("unchecked")
    private Map<String, Set<String>> unaddressed(AgentSession session) {
        var asks = vision.getIfAvailable();
        var out = new LinkedHashMap<String, Set<String>>();
        if (asks == null) {
            return out;
        }
        var refs = jdbc.queryForList("""
                select distinct payload -> 'detail' ->> 'experienceRef' from agent_session_event
                where session_id = ? and event_type = 'INTERVENTION' and payload ->> 'type' = 'ACQUISITION_REQUEST'
                  and payload -> 'institutionalContext' ->> 'standing' like ?""",
                String.class, session.getId(), FacetInsistence.VISION_STANDING + "%");
        for (var ref : refs) {
            if (ref == null || ref.isBlank()) {
                continue;
            }
            try {
                var domains = jdbc.query("""
                        select v.domain_codes from experience e join experience_version v on v.experience_id = e.id
                        where e.public_id = ? and v.state <> 'WITHDRAWN' order by v.version desc limit 1""",
                        (rs, n) -> {
                            var array = rs.getArray(1);
                            return array == null ? List.<String>of() : List.of((String[]) array.getArray());
                        }, ref);
                var codes = new LinkedHashSet<String>();
                asks.unaddressed(ref, null, domains.isEmpty() ? List.of() : domains.getFirst())
                        .forEach(a -> codes.add(a.code()));
                out.put(ref, Set.copyOf(codes));
            } catch (RuntimeException unread) {
                log.debug("{}: what the vision asks of {} was not read: {}", session.getPublicId(), ref,
                        unread.getMessage());
            }
        }
        return out;
    }
}
