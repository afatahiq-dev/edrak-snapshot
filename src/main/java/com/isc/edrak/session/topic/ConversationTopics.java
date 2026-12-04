package com.isc.edrak.session.topic;

import com.isc.edrak.directed.DirectedSessionRepository;
import com.isc.edrak.directed.Phrases;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.AgentClass;
import com.isc.edrak.session.AgentSession;
import com.isc.edrak.session.AgentSessionRepository;
import com.isc.edrak.session.AgentSessionService;
import com.isc.edrak.session.SessionEventType;
import com.isc.edrak.session.TurnRole;
import com.isc.edrak.session.delivery.TurnsRecorded;
import com.isc.edrak.session.settled.ConversationDigest;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * What each conversation is about now: the one source of truth (ADR-079, owner, 22 October 2026, after
 * SES-00000995). A session's {@code purpose} and {@code context.business_objective} are what it opened on and never
 * change; a person moves a conversation anyway. In SES-00000995 the person said, at about turn 194, «لا لا… ما اريد
 * هذا أريد إدارة الفائض» and spoke of a food and clothing surplus platform from then on, and every sync answer still
 * carried the opening purpose as {@code settled.subject}. Read {@link #current} instead of the purpose.
 *
 * <h2>Contract (stable; other components build on it)</h2>
 *
 * <ul>
 *   <li>{@link #current(AgentSession)} and {@link #current(String)}: the {@link Topic}. Safe on a sync's hot path,
 *       within its 50 ms budget: served from memory, and on a miss two indexed reads (the latest
 *       {@code conversation_topic} row by primary key, and the person's latest {@code focusTurns} turns). The memory
 *       is refreshed with what the sync's own read found whenever the person's turns are synced to this instance,
 *       and after {@link TopicProperties#cacheTtl()} (30 s), so another instance's shift is seen within it. Never null, never throws for a session that exists: with the
 *       switch off, or for a session it does not follow (a directed session, the console's own), it answers the
 *       opening topic.</li>
 *   <li>{@link #recentHumanTurns(UUID, int)} and {@link #humanTurnsSince(UUID, long, int)}: the person's own words
 *       (role HUMAN, not composed by the agent), the latest {@code n}, oldest first.</li>
 *   <li>{@link #history(AgentSession)}: every recorded shift, oldest first, for the console.</li>
 *   <li>{@link ConversationTopicShifted}: published after the shift has committed.</li>
 * </ul>
 *
 * <h2>When a shift is detected</h2>
 *
 * <ul>
 *   <li>On the sync, after its commit ({@link #onTurns}): each of the person's new turns is read for an explicit
 *       shift ({@link TopicCues#explicitShift}): phrase lists, no model, a few microseconds a turn. A turn that moves
 *       the topic moves it before the sync answers, so the very answer to that sync carries the new subject.</li>
 *   <li>After the digest is built with its model, off the sync's thread ({@link #afterDigest}): the latest judged
 *       answers ({@link TopicCues#judgedShift}).</li>
 * </ul>
 *
 * Relationship conversations only, as the digest ({@code ConversationDigests}): Labeeb's with customers, Nawaar's with
 * experts. A shift writes a {@code conversation_topic} row, a {@code CONVERSATION_TOPIC} event in the session's log
 * (EdrakQi telling the agent what the conversation is about now) and a {@value #ACTION_SHIFTED} audit record, in one
 * transaction. It never changes the purpose, the context or anything settled: old answers stay recorded, they are
 * only no longer the headline.
 */
@Component
public class ConversationTopics {

    /** ADR-106 stage 1: an agent whose conversation EdrakQi does not read. Null in a unit test: every one is read. */
    private com.isc.edrak.session.ConversationReading reading;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setReading(com.isc.edrak.session.ConversationReading reading) {
        this.reading = reading;
    }

    private static final Logger log = LoggerFactory.getLogger(ConversationTopics.class);

    public static final String ACTION_SHIFTED = "CONVERSATION_TOPIC_SHIFTED";
    static final String OBJECT_AGENT_SESSION = "AGENT_SESSION";
    private static final CallerIdentity EDRAKQI = CallerIdentity.system("edrakqi");
    private static final Set<AgentClass> RELATIONSHIPS = Set.of(AgentClass.ENTERPRISE_AGENT,
            AgentClass.HUMAN_MEDIATED_AGENT, AgentClass.BUSINESS_AGENT);
    /** The most sessions kept in memory; past it the memory starts again. */
    static final int REMEMBERED = 20_000;
    /** How often the areas' names are read again. */
    private static final java.time.Duration AREAS_REFRESH = java.time.Duration.ofHours(1);
    /** The person's turns just before a topic's first question read for its name. */
    static final int LEAD_TURNS = 2;
    /** The person's latest turns on a topic read for its name when the digest's model named it. */
    static final int RENAME_TURNS = 12;

    /**
     * One of the person's own turns.
     *
     * @param sequence the turn's {@code agent_session_turn.sequence}
     * @param turnRef  the agent's own ref for it
     * @param text     the person's words, verbatim
     */
    public record HumanTurn(int sequence, String turnRef, String text) {
    }

    private record Cached(Topic topic, Instant readAt) {
    }

    private final AgentSessionRepository sessions;
    private final DirectedSessionRepository directed;
    private final TopicStore store;
    private final TopicProperties properties;
    private final TopicCues cues;
    private final AgentSessionService speaker;
    private final AuditService audit;
    private final ApplicationEventPublisher publisher;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate own;
    private final Clock clock;
    private final Counter shifted;
    private final Map<String, Cached> remembered = new ConcurrentHashMap<>();
    private volatile List<String> areaNames = List.of();
    private volatile Instant areasReadAt = Instant.EPOCH;

    public ConversationTopics(AgentSessionRepository sessions, DirectedSessionRepository directed, TopicStore store,
                              TopicProperties properties, AgentSessionService speaker, AuditService audit,
                              ApplicationEventPublisher publisher, JdbcTemplate jdbc,
                              PlatformTransactionManager transactions, Clock clock, MeterRegistry meters) {
        this.sessions = sessions;
        this.directed = directed;
        this.store = store;
        this.properties = properties;
        this.cues = new TopicCues(properties);
        this.speaker = speaker;
        this.audit = audit;
        this.publisher = publisher;
        this.jdbc = jdbc;
        // A shift found after the sync's commit is written in a transaction of its own: the sync's is over.
        this.own = new TransactionTemplate(transactions);
        this.own.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.clock = clock;
        this.shifted = Counter.builder("edrak.topic.shifts")
                .description("Conversations that moved to another topic (ADR-079)").register(meters);
    }

    public boolean enabled() {
        return Boolean.TRUE.equals(properties.enabled());
    }

    // ── the contract ──────────────────────────────────────────────────────

    /** What the conversation is about now. See the class's contract. */
    public Topic current(AgentSession session) {
        var cached = remembered.get(session.getPublicId());
        if (cached != null && cached.readAt().plus(properties.cacheTtl()).isAfter(clock.instant())) {
            return cached.topic();
        }
        var topic = read(session);
        remember(session.getPublicId(), topic);
        return topic;
    }

    /** {@link #current(AgentSession)} by the session's public id; null when there is no such session. */
    public Topic current(String sessionPublicId) {
        if (sessionPublicId == null || sessionPublicId.isBlank()) {
            return null;
        }
        var cached = remembered.get(sessionPublicId.strip());
        if (cached != null && cached.readAt().plus(properties.cacheTtl()).isAfter(clock.instant())) {
            return cached.topic();
        }
        return sessions.findByPublicId(sessionPublicId.strip()).map(this::current).orElse(null);
    }

    /** The person's own latest {@code n} turns in the whole conversation, oldest first. */
    public List<HumanTurn> recentHumanTurns(UUID sessionId, int n) {
        return humanTurnsSince(sessionId, 0, n);
    }

    /** The person's own latest {@code n} turns with sequence {@code >= since}, oldest first. */
    public List<HumanTurn> humanTurnsSince(UUID sessionId, long since, int n) {
        return humanTurns(sessionId, since, Integer.MAX_VALUE, n);
    }

    /**
     * {@code topic}'s focus text built again from only the lines {@code admitted} lets through: its heading (the
     * opening purpose, objective and hypothesis, or the subject) and the person's turns since it began, each judged
     * whole. For a caller that sends the words out of EdrakQi (the embedder): a turn the person marked confidential
     * must not leave inside {@link Topic#focusText()}. Two indexed reads; not for the sync's path.
     */
    public String focusText(AgentSession session, Topic topic, Predicate<String> admitted) {
        var heading = new ArrayList<String>();
        if (topic.opening()) {
            heading.addAll(openingParts(session));
        } else if (topic.subject() != null) {
            heading.add(topic.subject());
        }
        heading.removeIf(line -> !admitted.test(line));
        var turns = humanTurnsSince(session.getId(), topic.since(), properties.focusTurns()).stream()
                .filter(t -> admitted.test(t.text())).toList();
        return focus(heading, turns);
    }

    /** Every shift the conversation made, oldest first; empty while it is on its opening topic. */
    public List<TopicStore.Row> history(AgentSession session) {
        return store.history(session.getId());
    }

    private List<HumanTurn> humanTurns(UUID sessionId, long since, int before, int n) {
        if (n < 1) {
            return List.of();
        }
        var rows = new ArrayList<>(jdbc.query("""
                select sequence, turn_ref, text from agent_session_turn
                 where session_id = ? and role = 'HUMAN' and composed_by is null and sequence >= ? and sequence < ?
                 order by sequence desc limit ?""",
                (rs, i) -> new HumanTurn(rs.getInt(1), rs.getString(2), rs.getString(3)),
                sessionId, (int) Math.min(since, Integer.MAX_VALUE), before, n));
        rows.removeIf(t -> t.text() == null || t.text().isBlank());
        return rows.reversed();
    }

    // ── reading ───────────────────────────────────────────────────────────

    private Topic read(AgentSession session) {
        var row = enabled() ? store.latest(session.getId()).orElse(null) : null;
        if (row == null) {
            var turns = recentHumanTurns(session.getId(), properties.focusTurns());
            return new Topic(openingSubject(session), focus(openingParts(session), turns), 0, Topic.OPENING_VERSION,
                    null, Topic.Reason.OPENING, null);
        }
        var turns = humanTurnsSince(session.getId(), row.since(), properties.focusTurns());
        return new Topic(row.subject(), focus(List.of(row.subject()), turns), row.since(), row.version(),
                row.shiftedAt(), row.reason(), row.evidenceTurnRef());
    }

    /** The opening subject: the stated purpose, else the business objective; null when neither. */
    static String openingSubject(AgentSession session) {
        if (session.getPurpose() != null && !session.getPurpose().isBlank()) {
            return session.getPurpose().strip();
        }
        var context = session.getContext();
        return context != null && context.get("business_objective") instanceof String objective
                && !objective.isBlank() ? objective.strip() : null;
    }

    /** What the session opened on: its purpose, business objective and pain hypothesis. */
    private static List<String> openingParts(AgentSession session) {
        var parts = new ArrayList<String>();
        if (session.getPurpose() != null && !session.getPurpose().isBlank()) {
            parts.add(session.getPurpose().strip());
        }
        var context = session.getContext();
        if (context != null) {
            for (var key : List.of("business_objective", "current_pain_hypothesis")) {
                if (context.get(key) instanceof String s && !s.isBlank() && !parts.contains(s.strip())) {
                    parts.add(s.strip());
                }
            }
        }
        return parts;
    }

    /** The heading lines, then as many of the latest turns as fit, oldest first. */
    String focus(List<String> heading, List<HumanTurn> turns) {
        var max = properties.focusChars();
        var head = String.join("\n", heading.stream().filter(h -> h != null && !h.isBlank()).toList());
        if (head.length() > max) {
            return head.substring(0, max);
        }
        var kept = new ArrayList<String>();
        var used = head.length();
        for (var i = turns.size() - 1; i >= 0; i--) {
            var text = turns.get(i).text().strip();
            var cost = text.length() + (used == 0 ? 0 : 1);
            if (used + cost > max) {
                if (kept.isEmpty() && max - used > 1) {
                    // The latest words always reach the focus, clipped if they must.
                    kept.add(text.substring(0, max - used - (used == 0 ? 0 : 1)));
                }
                break;
            }
            kept.add(text);
            used += cost;
        }
        var out = new StringBuilder(head);
        for (var i = kept.size() - 1; i >= 0; i--) {
            if (!out.isEmpty()) {
                out.append('\n');
            }
            out.append(kept.get(i));
        }
        return out.toString();
    }

    // ── (a) the person says so, on the sync ───────────────────────────────

    /**
     * Turns landed: read the person's new turns for a shift, and remember the topic they leave the conversation on, so
     * the rest of the sync reads it from memory. After the sync's commit, on its thread, before it answers: phrase
     * lists only. Never fails the sync.
     *
     * <p>A sync of the agent's turns alone reads nothing for a shift; it forgets what was remembered, as before, so
     * the next read sees a shift another writer recorded.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onTurns(TurnsRecorded recorded) {
        var id = recorded.sessionPublicId();
        if (id == null) {
            return;
        }
        if (!enabled() || com.isc.edrak.session.ConversationReading.off(reading, id) || recorded.turns() == null || recorded.turns().stream()
                .noneMatch(t -> TurnRole.HUMAN.name().equals(t.role()))) {
            remembered.remove(id);
            return;
        }
        try {
            var session = sessions.findByPublicId(id).orElse(null);
            if (session == null || !follows(session)) {
                remembered.remove(id);
                return;
            }
            var first = recorded.turns().stream().mapToInt(TurnsRecorded.Turn::sequence).min().orElse(0);
            var last = recorded.turns().stream().mapToInt(TurnsRecorded.Turn::sequence).max().orElse(0);
            heard(session, first, last);
        } catch (RuntimeException failure) {
            remembered.remove(id);
            // Following the topic never fails the conversation it follows.
            log.warn("{}: the topic was not read after the sync: {}", id, failure.getMessage());
        }
    }

    /** Keeps a topic just read as what {@link #current} answers, until the TTL or the next shift. */
    private void remember(String sessionPublicId, Topic topic) {
        if (remembered.size() >= REMEMBERED) {
            remembered.clear();
        }
        remembered.put(sessionPublicId, new Cached(topic, clock.instant()));
    }

    private record Heard(int sequence, String turnRef, boolean agent, boolean statement, String text) {
    }

    /** Reads turns {@code first..last} (and the agent's turn before them) for the person moving the topic. */
    void heard(AgentSession session, int first, int last) {
        var turns = jdbc.query("""
                select sequence, turn_ref, role, composed_by, text from agent_session_turn
                 where session_id = ? and sequence >= ? and sequence <= ? order by sequence""",
                (rs, n) -> new Heard(rs.getInt(1), rs.getString(2), TurnRole.AGENT.name().equals(rs.getString(3)),
                        TurnRole.HUMAN.name().equals(rs.getString(3)) && rs.getString(4) == null, rs.getString(5)),
                session.getId(), Math.max(1, first - 1), last);
        var topic = read(session);
        var known = known(session, topic, first);
        var areas = areas();
        String agentSaid = null;
        for (var turn : turns) {
            if (turn.agent()) {
                agentSaid = turn.text();
                continue;
            }
            if (!turn.statement() || turn.sequence() < first || turn.text() == null) {
                continue;
            }
            var context = new ArrayList<>(known);
            if (agentSaid != null) {
                context.add(agentSaid);
            }
            TopicStore.Row row = null;
            var named = topic.unnamed() && turn.sequence() > topic.since() ? cues.named(turn.text(), areas) : null;
            var shift = named != null ? null : cues.explicitShift(turn.text(), context, () -> conversation(session), areas);
            if (named != null) {
                // The topic the person opened without naming, named now in their words: the same start, the next version.
                row = new TopicStore.Row(topic.version() + 1, named, topic.since(),
                        topic.shiftedAt() == null ? clock.instant() : topic.shiftedAt(), Topic.Reason.RENAMED,
                        turn.turnRef(), "RENAMED: " + topic.subject());
            } else if (shift != null) {
                row = new TopicStore.Row(topic.version() + 1, shift.subject(), turn.sequence(), clock.instant(),
                        Topic.Reason.PERSON_SAID, turn.turnRef(), shift.cue());
            } else if (!topic.unnamed()) {
                // «عندي الم جديد»: the person left the topic and has not said for what yet (SES-00000995, 23 October).
                var opened = cues.openedUnnamed(turn.text(), areas);
                if (opened != null) {
                    row = new TopicStore.Row(topic.version() + 1, opened.subject(), turn.sequence(), clock.instant(),
                            opened.named() ? Topic.Reason.PERSON_SAID : Topic.Reason.OPENED, turn.turnRef(),
                            opened.cue());
                }
            }
            if (row != null) {
                var moved = shift(session, topic, row);
                if (moved == null) {
                    return;
                }
                topic = moved;
                known = new ArrayList<>(List.of(moved.subject()));
                if (moved.unnamed()) {
                    known.clear();
                }
            } else {
                known.add(turn.text());
            }
        }
        // What this read found is what the conversation is about now, the new turns included (they have committed):
        // the rest of the sync, and its answer, read it from memory rather than reading it all again.
        remember(session.getPublicId(), topic);
    }

    /**
     * What the whole conversation has been about: what it opened on, every subject it moved to, and every topic the
     * digest's model labelled. One primary-key read of the digest and one of the history; only when a bare "let's
     * talk about X" names something new to the current topic.
     */
    private List<String> conversation(AgentSession session) {
        var out = new ArrayList<String>(openingParts(session));
        store.history(session.getId()).forEach(row -> out.add(row.subject()));
        out.addAll(jdbc.queryForList("""
                select distinct p ->> 'topic' from conversation_digest d
                cross join lateral jsonb_array_elements(d.digest -> 'points') p
                where d.session_id = ? and p ->> 'topic' is not null""", String.class, session.getId()));
        return out;
    }

    /**
     * The known areas' codes and confirmed names: a one-word subject naming one tells a topic. Read again at most
     * hourly; areas change by a person's confirmation, rarely.
     */
    private List<String> areas() {
        var now = clock.instant();
        if (areasReadAt.plus(AREAS_REFRESH).isAfter(now)) {
            return areaNames;
        }
        try {
            areaNames = List.copyOf(jdbc.queryForList("""
                    select code from knowledge_domain
                    union select v.name from knowledge_domain_version v where v.state = 'CONFIRMED'""",
                    String.class));
        } catch (RuntimeException failure) {
            log.debug("The areas' names were not read: {}", failure.getMessage());
        }
        areasReadAt = now;
        return areaNames;
    }

    /** What the current topic holds before turn {@code before}: its subject and the person's words on it. */
    private List<String> known(AgentSession session, Topic topic, int before) {
        var out = new ArrayList<String>();
        if (topic.opening()) {
            out.addAll(openingParts(session));
        } else {
            out.add(topic.subject());
        }
        humanTurns(session.getId(), topic.since(), before, properties.focusTurns()).forEach(t -> out.add(t.text()));
        return out;
    }

    // ── (b) the digest's judgements, off the sync ─────────────────────────

    /**
     * The digest was built with its model: read its latest judged answers for a shift. Called by
     * {@code ConversationDigests} on its own threads, never on a sync's. Never throws.
     */
    public void afterDigest(AgentSession session, ConversationDigest digest) {
        if (!enabled() || session == null || digest == null || !follows(session)) {
            return;
        }
        try {
            var topic = read(session);
            var judged = new ArrayList<TopicCues.Judged>();
            // What the conversation was about before this topic: a word any of it holds is no new topic.
            var earlier = new ArrayList<String>(openingParts(session));
            store.history(session.getId()).stream().filter(row -> row.version() < topic.version())
                    .forEach(row -> earlier.add(row.subject()));
            for (var p : digest.points()) {
                if (p.topic() == null) {
                    continue;
                }
                if (p.answeredSequence() >= topic.since()) {
                    judged.add(new TopicCues.Judged(p.topic(), p.askedSequence(), p.answeredSequence(), p.answer(),
                            p.turnRefs().size() > 1 ? p.turnRefs().get(1) : null));
                } else {
                    earlier.add(p.topic());
                }
            }
            // The person's turns just before the new topic's first question, within the current topic.
            java.util.function.IntFunction<List<String>> lead = since -> humanTurns(session.getId(), topic.since(),
                    since, LEAD_TURNS).stream().map(HumanTurn::text).toList();
            var shift = cues.judgedShift(judged, topic.subject(), earlier, properties.window(), lead);
            if (shift == null) {
                renameIfNamed(session, topic);
                return;
            }
            if (shift.since() >= topic.since()) {
                // The topic moved where its first answer's question was asked, not when the digest noticed: what was
                // raised between the two belongs to the new topic.
                shift(session, topic, new TopicStore.Row(topic.version() + 1, shift.subject(), shift.since(),
                        turnTime(session, shift.since()), Topic.Reason.JUDGEMENTS, shift.evidenceTurnRef(),
                        shift.cue()));
            }
        } catch (RuntimeException failure) {
            log.warn("{}: the topic was not read after the digest: {}", session.getPublicId(), failure.getMessage());
        }
    }

    /**
     * A topic the digest's model named, renamed once in the person's own words when they have named it since
     * (SES-00000995, 22 October 2026: «نكمل على تحدي فائض الأكل والمواد» moved the topic, and it was called "current
     * customer experience"). Recorded as the next version with the same start, {@link Topic.Reason#RENAMED}, so what
     * keys on the version — Helix's asks, the experts' pains, the moves — reads the new subject. Only a
     * {@link Topic.Reason#JUDGEMENTS} topic whose subject the person never said is renamed, so it happens at most once.
     */
    private void renameIfNamed(AgentSession session, Topic topic) {
        if (topic.reason() != Topic.Reason.JUDGEMENTS && !topic.unnamed()) {
            return;
        }
        // The person's last turns before the topic's first question, which may name it, then theirs on it. A topic the
        // person opened unnamed is named only by what they said on it: before it, they were on the last topic.
        var said = new ArrayList<String>();
        if (!topic.unnamed()) {
            humanTurns(session.getId(), 0, (int) Math.min(topic.since(), Integer.MAX_VALUE), LEAD_TURNS)
                    .forEach(t -> said.add(t.text()));
        }
        humanTurns(session.getId(), topic.since(), Integer.MAX_VALUE, RENAME_TURNS)
                .forEach(t -> said.add(t.text()));
        if (TopicCues.saidBy(topic.subject(), said)) {
            return;
        }
        var named = cues.namedIn(said, areas());
        if (named == null || Phrases.normalise(named).equals(Phrases.normalise(topic.subject()))) {
            return;
        }
        shift(session, topic, new TopicStore.Row(topic.version() + 1, named, topic.since(),
                topic.shiftedAt() == null ? clock.instant() : topic.shiftedAt(), Topic.Reason.RENAMED,
                topic.evidenceTurnRef(), "RENAMED: " + topic.subject()));
    }

    /** When the turn at {@code sequence} was recorded; now when there is no such turn. */
    private Instant turnTime(AgentSession session, long sequence) {
        var at = jdbc.queryForList("select recorded_at from agent_session_turn where session_id = ? and sequence = ?",
                java.sql.Timestamp.class, session.getId(), (int) Math.min(sequence, Integer.MAX_VALUE));
        return at.isEmpty() || at.getFirst() == null ? clock.instant() : at.getFirst().toInstant();
    }

    // ── recording a shift ─────────────────────────────────────────────────

    /**
     * Records the shift — the row, the session event, the audit — in one transaction of its own, then tells the
     * listeners. Returns the new topic, or null when another writer took the version first (the topic is then read
     * again from the record).
     */
    private Topic shift(AgentSession session, Topic from, TopicStore.Row row) {
        var landed = Boolean.TRUE.equals(own.execute(status -> {
            if (!store.append(session.getId(), row)) {
                return false;
            }
            var payload = new LinkedHashMap<String, Object>();
            payload.put("topic", "SHIFTED");
            payload.put("subject", row.subject());
            payload.put("since", row.since());
            payload.put("version", row.version());
            payload.put("previousVersion", from.version());
            payload.put("previousSubject", from.subject());
            payload.put("reason", row.reason().name());
            payload.put("cue", row.cue());
            payload.put("evidenceTurnRef", row.evidenceTurnRef());
            speaker.speak(session.getPublicId(), SessionEventType.CONVERSATION_TOPIC, payload, null, List.of());
            var detail = new LinkedHashMap<String, Object>(payload);
            detail.values().removeIf(v -> v == null);
            audit.recordAllowed(EDRAKQI, ACTION_SHIFTED, OBJECT_AGENT_SESSION, session.getId(), session.getPublicId(),
                    (long) row.version(), detail);
            return true;
        }));
        remembered.remove(session.getPublicId());
        if (!landed) {
            return null;
        }
        shifted.increment();
        log.info("{}: the conversation moved from topic {} ({}) to {} ({}) at turn {}: {}", session.getPublicId(),
                from.version(), from.subject(), row.version(), row.subject(), row.since(), row.cue());
        var topic = current(session);
        try {
            publisher.publishEvent(new ConversationTopicShifted(session.getPublicId(), from.version(), row.version(),
                    row.subject(), row.since()));
        } catch (RuntimeException failure) {
            log.warn("{}: a listener to the topic shift failed: {}", session.getPublicId(), failure.getMessage());
        }
        return topic;
    }

    /** Relationship conversations only, as the digest: not a directed session, not the console's own. */
    private boolean follows(AgentSession session) {
        var version = session.getAgentVersion();
        var consoleChat = version != null && (version.startsWith("console/") || version.startsWith("conversation/"));
        return RELATIONSHIPS.contains(session.getAgentClass()) && !consoleChat
                && directed.findBySessionPublicId(session.getPublicId()).isEmpty();
    }
}
