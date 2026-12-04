package com.isc.edrak.session.settled;

import com.isc.edrak.common.Classification;
import com.isc.edrak.directed.DirectedSessionRepository;
import com.isc.edrak.session.AgentClass;
import com.isc.edrak.session.AgentSession;
import com.isc.edrak.session.AgentSessionRepository;
import com.isc.edrak.session.TurnRole;
import com.isc.edrak.session.delivery.TurnsRecorded;
import com.isc.edrak.session.settled.DigestCues.Heard;
import com.isc.edrak.session.settled.DigestStore.Stored;
import com.isc.edrak.session.topic.ConversationTopics;
import com.isc.edrak.session.topic.Topic;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * EdrakQi keeps what each conversation has already settled, and hands it to the agent (owner, 19 October 2026). On
 * SES-00000638 Labeeb came back after nine days and asked the person again what had been settled — "why are you
 * repeating details we already talked about?" — because every resume answered {@code sessionContext: null} and
 * nothing else. Now each relationship conversation has a digest ({@link ConversationDigest}): the agent's questions
 * with the person's answers in the person's words, what was left undecided, contradictions with both answers, and the
 * last open question.
 *
 * <p><strong>When it is built.</strong> After turns land ({@link TurnsRecorded}, after the sync commits), debounced
 * per session: EdrakQi waits {@code debounce} for the conversation to go on and reads only the turns after the
 * digest's last sequence, off the sync's thread, with its model when it may ({@link DigestReader}) and the cues when
 * it may not ({@link DigestCues}). A resume, or the console, that finds the digest behind the turns catches it up at
 * once with the cues alone — no model call waits on an agent's reconnect.
 *
 * <p><strong>The hot path.</strong> A sync reads one row by its key — the digest's version and the version last
 * handed over — and hands the digest over only when it changed ({@link #atSync}). Nothing is built on the sync.
 *
 * <p><strong>Which sessions.</strong> Relationship sessions only — Labeeb's with customers, Nawaar's with experts.
 * A directed session has its composer; the console's own chats have EdrakQi as the one asking.
 *
 * <p><strong>What it is about.</strong> The digest's {@code subject} is the conversation's current topic
 * ({@link ConversationTopics}, ADR-079), not the purpose it opened on: when the person moves the conversation, the
 * next sync hands the digest over again with the new subject, its version marked with the topic's ({@code DG-…-T2}).
 * After a build its model judged, the topics read the judgements for a shift. What it hands over follows the topic
 * too ({@link TopicSpans}): the points, undecided points, contradictions and open question of the current topic only;
 * a build reads only the current topic's turns, pairs no question with an answer across a shift, and judges an answer
 * only against its own topic's points. Earlier topics' points stay stored and come back when the person returns.
 *
 * <p>It never proposes, never sends anything unasked and writes nothing but the digest.
 */
@Component
public class ConversationDigests {

    /** ADR-106 stage 1: an agent whose conversation EdrakQi does not read. Null in a unit test: every one is read. */
    private com.isc.edrak.session.ConversationReading reading;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setReading(com.isc.edrak.session.ConversationReading reading) {
        this.reading = reading;
    }

    private static final Logger log = LoggerFactory.getLogger(ConversationDigests.class);

    public static final String MODEL = "MODEL";
    public static final String CUES = "CUES";
    private static final Set<AgentClass> RELATIONSHIPS = Set.of(AgentClass.ENTERPRISE_AGENT,
            AgentClass.HUMAN_MEDIATED_AGENT, AgentClass.BUSINESS_AGENT);

    /** What a sync carries of the digest: its version, and the digest itself only when it changed since handed over. */
    public record AtSync(String digestVersion, Settled settled) {
        public static final AtSync NONE = new AtSync(null, null);
    }

    private final AgentSessionRepository sessions;
    private final DirectedSessionRepository directed;
    private final DigestStore store;
    private final DigestReader reader;
    private final SettledProperties properties;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final ObjectProvider<ConversationTopics> topics;

    /** Sessions with turns not yet read, and when to read them. */
    private final Map<String, Instant> due = new ConcurrentHashMap<>();
    /** When each session was last read, for the least time between two reads. */
    private final Map<String, Instant> looked = new ConcurrentHashMap<>();
    /** One build at a time per session in this instance; the store's guard holds across instances. */
    private final Set<String> building = ConcurrentHashMap.newKeySet();
    /** The model may be asked; never on the sync's thread nor on the shared scheduler's. */
    private final ExecutorService builders = Executors.newFixedThreadPool(2, runnable -> {
        var thread = new Thread(runnable, "edrak-settled");
        thread.setDaemon(true);
        return thread;
    });

    public ConversationDigests(AgentSessionRepository sessions, DirectedSessionRepository directed, DigestStore store,
                               DigestReader reader, SettledProperties properties, JdbcTemplate jdbc, Clock clock,
                               ObjectProvider<ConversationTopics> topics) {
        this.sessions = sessions;
        this.directed = directed;
        this.store = store;
        this.reader = reader;
        this.properties = properties;
        this.jdbc = jdbc;
        this.clock = clock;
        this.topics = topics;
    }

    @PreDestroy
    void stop() {
        builders.shutdownNow();
    }

    public boolean enabled() {
        return Boolean.TRUE.equals(properties.enabled());
    }

    // ── the trigger ───────────────────────────────────────────────────────

    /** Turns landed: read them after the debounce. After the sync's commit, so the turns are readable. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onTurns(TurnsRecorded recorded) {
        if (!enabled() || recorded.turns() == null || recorded.turns().isEmpty()
                || com.isc.edrak.session.ConversationReading.off(reading, recorded.sessionPublicId())) {
            return;
        }
        var debounce = properties.debounce();
        var at = clock.instant().plus(debounce);
        var last = looked.get(recorded.sessionPublicId());
        if (last != null && last.plus(debounce).isAfter(at)) {
            at = last.plus(debounce);
        }
        due.putIfAbsent(recorded.sessionPublicId(), at);
    }

    /** Every session whose debounce has passed, built off the caller's thread. Driven by the timer. */
    public int buildDue() {
        if (!enabled()) {
            due.clear();
            return 0;
        }
        var now = clock.instant();
        looked.entrySet().removeIf(e -> e.getValue().plus(properties.debounce()).isBefore(now));
        var n = 0;
        for (var entry : List.copyOf(due.entrySet())) {
            if (!entry.getValue().isAfter(now) && due.remove(entry.getKey(), entry.getValue())) {
                var session = entry.getKey();
                builders.submit(() -> {
                    try {
                        build(session, true);
                    } catch (RuntimeException failure) {
                        // Keeping the digest never fails the conversation it is kept for.
                        log.warn("{}: what the conversation settled was not read: {}", session, failure.getMessage());
                    }
                });
                n++;
            }
        }
        return n;
    }

    /** Whether a build of the session is waiting for its debounce. */
    public boolean waiting(String sessionPublicId) {
        return due.containsKey(sessionPublicId);
    }

    // ── building ──────────────────────────────────────────────────────────

    /**
     * Reads the session's turns after its digest and saves the digest that follows.
     *
     * @param model whether EdrakQi's model may judge (never on a resume's or the console's thread)
     * @return the digest as stored, or null when the session has none or is not a relationship conversation
     */
    public Stored build(String sessionPublicId, boolean model) {
        if (!enabled() || sessionPublicId == null) {
            return null;
        }
        var session = sessions.findByPublicId(sessionPublicId.strip()).orElse(null);
        if (session == null || !eligible(session)) {
            return null;
        }
        return build(session, model);
    }

    private Stored build(AgentSession session, boolean model) {
        var ref = session.getPublicId();
        if (!building.add(ref)) {
            // Being read by another thread now: read again after it, not beside it.
            due.putIfAbsent(ref, clock.instant().plus(properties.tick()));
            return store.load(session.getId()).orElse(null);
        }
        try {
            looked.put(ref, clock.instant());
            var stored = store.load(session.getId()).orElse(null);
            var before = stored == null ? ConversationDigest.empty() : stored.digest();
            var spans = spansOf(session);
            // Only the current topic's turns are read: turns of an earlier topic the digest had not read yet are left
            // unread, never put to the model as if they were about what the person speaks of now (ADR-079).
            var turns = turnsAfter(session, (int) Math.max(before.lastSequence(),
                    Math.min(Integer.MAX_VALUE, spans.since() - 1)));
            if (turns.isEmpty()) {
                return stored;
            }
            var pairing = DigestCues.pair(before, turns, spans);
            var judged = model ? reader.judge(ref, before, pairing.candidates(), spans) : null;
            DigestCues.Judge judge = (i, c, points) -> judged == null ? null : judged.get(i);
            var after = DigestCues.apply(before, pairing, judge, turns.getLast().sequence(), spans);
            var readBy = judged != null ? MODEL : CUES;
            var version = store.save(session.getId(), before.lastSequence(), after, readBy);
            if (version == null) {
                return store.load(session.getId()).orElse(null);
            }
            var following = judged == null ? null : topics.getIfAvailable();
            if (following != null) {
                // The model labelled what each answer is about: whether the conversation moved (ADR-079).
                following.afterDigest(session, after);
            }
            return new Stored(after, version, readBy, stored == null ? null : stored.deliveredVersion());
        } finally {
            building.remove(ref);
        }
    }

    private List<Heard> turnsAfter(AgentSession session, int after) {
        return jdbc.query("""
                select sequence, turn_ref, role, composed_by, text from agent_session_turn
                 where session_id = ? and sequence > ? order by sequence
                """, (rs, n) -> {
            var agent = TurnRole.AGENT.name().equals(rs.getString(3));
            var statement = TurnRole.HUMAN.name().equals(rs.getString(3)) && rs.getString(4) == null;
            return new Heard(rs.getInt(1), rs.getString(2), agent, statement, rs.getString(5));
        }, session.getId(), after);
    }

    private int lastTurn(AgentSession session) {
        var last = jdbc.queryForObject("select coalesce(max(sequence), 0) from agent_session_turn where session_id = ?",
                Integer.class, session.getId());
        return last == null ? 0 : last;
    }

    // ── handing it over ───────────────────────────────────────────────────

    /**
     * What the conversation has settled, as {@code reader} may read it; null when the switch is off or the session is
     * not a relationship conversation. With {@code catchUp}, turns the digest has not read yet are read now, with the
     * cues alone.
     */
    public Settled settled(AgentSession session, Classification reader, boolean catchUp) {
        if (!enabled() || session == null || !eligible(session)) {
            return null;
        }
        var stored = store.load(session.getId()).orElse(null);
        if (catchUp && (stored == null ? 0 : stored.digest().lastSequence()) < lastTurn(session)) {
            stored = build(session, false);
        }
        return project(session, stored, reader);
    }

    /**
     * For a resume: the digest, always, within the session's own clearance, now marked handed over, so the next sync
     * carries it again only when it changes.
     */
    public Settled atResume(AgentSession session) {
        try {
            var settled = settled(session, session.getClearance(), true);
            if (settled != null && settled.digestVersion() != null) {
                store.delivered(session.getId(), settled.digestVersion());
            }
            return settled;
        } catch (RuntimeException failure) {
            // A reconnect never fails for want of the digest.
            log.warn("{}: what the conversation settled was not handed over on resume: {}", session.getPublicId(),
                    failure.getMessage());
            return null;
        }
    }

    /**
     * For a sync, on its hot path: one row read by its key. The version always; the digest only when it changed
     * since it was last handed over (then it is marked handed over). Nothing is built here.
     */
    public AtSync atSync(AgentSession session) {
        if (!enabled() || session == null || com.isc.edrak.session.ConversationReading.off(reading, session)) {
            return AtSync.NONE;
        }
        try {
            var versions = store.versions(session.getId()).orElse(null);
            if (versions == null) {
                return AtSync.NONE;
            }
            var version = versioned(versions[0], topicOf(session));
            if (version.equals(versions[1])) {
                return new AtSync(version, null);
            }
            var stored = store.load(session.getId()).orElse(null);
            var settled = project(session, stored, session.getClearance());
            if (settled == null || settled.digestVersion() == null) {
                return new AtSync(version, null);
            }
            store.delivered(session.getId(), settled.digestVersion());
            return new AtSync(settled.digestVersion(), settled);
        } catch (RuntimeException failure) {
            log.warn("{}: the digest version was not read on sync: {}", session.getPublicId(), failure.getMessage());
            return AtSync.NONE;
        }
    }

    /**
     * The digest as {@code reader} may read it, on the current topic only (ADR-079): its most recent points, every
     * undecided point and contradiction, and the question left open, all asked at or after the topic began, or under
     * an earlier topic the person went back to ({@link TopicSpans}). The points of other topics stay stored and are
     * not handed over at all, not even labelled: in SES-00000995 the agent was handed twenty-seven game-code points
     * while the person spoke of surplus food, and read them as what was settled. They come back when the person does.
     */
    Settled project(AgentSession session, Stored stored, Classification reader) {
        var digest = stored == null ? ConversationDigest.empty() : stored.digest();
        var clearance = reader == null ? Classification.INTERNAL : reader;
        var topic = topicOf(session);
        var spans = topic == null || topic.opening() ? TopicSpans.whole() : spansOf(session);
        var withheld = 0;
        var total = 0;
        var points = new ArrayList<Settled.Point>();
        for (var p : digest.points()) {
            if (!spans.current(p.askedSequence())) {
                continue;
            }
            total++;
            if (readable(p, clearance)) {
                points.add(point(p));
            } else {
                withheld++;
            }
        }
        points = kept(points, properties.points(), properties.foundation());
        var undecided = new ArrayList<Settled.Point>();
        for (var p : digest.undecided()) {
            if (!spans.current(p.askedSequence())) {
                continue;
            }
            if (readable(p, clearance)) {
                undecided.add(point(p).as(Settled.Status.UNDECIDED));
            } else {
                withheld++;
            }
        }
        var contradictions = new ArrayList<Settled.Contradiction>();
        for (var c : digest.contradictions()) {
            if (!c.open() || !spans.current(c.later().askedSequence())) {
                // A contradiction the person settled stays on the record, and is never put to them again.
                continue;
            }
            if (readable(c.earlier(), clearance) && readable(c.later(), clearance)) {
                var refs = new LinkedHashSet<String>(c.earlier().turnRefs());
                refs.addAll(c.later().turnRefs());
                contradictions.add(new Settled.Contradiction(c.question(),
                        point(c.earlier()).as(Settled.Status.CONTRADICTED),
                        point(c.later()).as(Settled.Status.CONTRADICTED), List.copyOf(refs)));
            } else {
                withheld++;
            }
        }
        var left = digest.lastOpenQuestion();
        var open = left == null || !spans.current(left.sequence()) ? null
                : new Settled.OpenQuestion(left.question(), left.turnRef());
        return new Settled(topic == null ? TopicSpans.openingSubject(session) : topic.subject(),
                experiencesOf(session, clearance), points, undecided, contradictions, open,
                stored == null ? null : versioned(stored.version(), topic), total, withheld,
                topic == null ? Topic.OPENING_VERSION : topic.version(), topic == null ? 0 : topic.since());
    }

    /** Which turns belong to the conversation's current topic; the whole conversation when nothing follows topics. */
    private TopicSpans spansOf(AgentSession session) {
        return TopicSpans.of(topics.getIfAvailable(), session);
    }

    /** The conversation's current topic, or null when nothing follows topics here. */
    private Topic topicOf(AgentSession session) {
        var following = topics.getIfAvailable();
        return following == null ? null : following.current(session);
    }

    /**
     * The version handed over: the digest's, marked with the topic's once the conversation moved, so a shift alone
     * hands the digest over again. Unchanged while it is on its opening topic.
     */
    static String versioned(String digestVersion, Topic topic) {
        return digestVersion == null || topic == null || topic.opening() ? digestVersion
                : digestVersion + "-T" + topic.version();
    }

    private static Settled.Point point(ConversationDigest.Point p) {
        return new Settled.Point(p.question(), p.answer(), p.turnRefs(), p.askedAgain());
    }

    /**
     * The points handed over: all of them up to {@code max}; beyond it the first {@code foundation}, which frame the
     * conversation, and the most recent rest, oldest first.
     */
    static <T> ArrayList<T> kept(List<T> points, int max, int foundation) {
        if (points.size() <= max) {
            return new ArrayList<>(points);
        }
        var first = Math.min(foundation, max);
        var out = new ArrayList<T>(points.subList(0, first));
        out.addAll(points.subList(points.size() - (max - first), points.size()));
        return out;
    }

    private static boolean readable(ConversationDigest.Point p, Classification clearance) {
        try {
            return clearance.isAtLeastAsSensitiveAs(p.classification() == null ? Classification.INTERNAL
                    : Classification.valueOf(p.classification()));
        } catch (IllegalArgumentException unknown) {
            return false;
        }
    }

    /** The experiences the conversation touched that the reader may read. */
    private List<String> experiencesOf(AgentSession session, Classification clearance) {
        var context = session.getContext();
        if (context == null || !(context.get("touched_objects") instanceof List<?> objects)) {
            return List.of();
        }
        var out = new ArrayList<String>();
        for (var o : objects) {
            var ref = String.valueOf(o);
            if (!ref.startsWith("EXP-")) {
                continue;
            }
            var classifications = jdbc.queryForList("""
                    select v.classification from experience e join experience_version v on v.experience_id = e.id
                    where e.public_id = ? order by v.version desc limit 1
                    """, String.class, ref);
            if (!classifications.isEmpty() && clearance.isAtLeastAsSensitiveAs(
                    Classification.valueOf(classifications.getFirst()))) {
                out.add(ref);
            }
        }
        return out;
    }

    private boolean eligible(AgentSession session) {
        // ADR-106 (owner, 3 December 2026: "stop the summary"): for an agent whose conversations EdrakQi does not read,
        // nothing is digested by any route — not on a resume's catch-up, not by the cues. SES-00001359 (Labeeb, the
        // food bank) was handed seven points marked ANSWERED, paired by the cues at a resume, one of them "what is your
        // role?" answered with a description of the app.
        if (com.isc.edrak.session.ConversationReading.off(reading, session)) {
            return false;
        }
        var version = session.getAgentVersion();
        var consoleChat = version != null && (version.startsWith("console/") || version.startsWith("conversation/"));
        return RELATIONSHIPS.contains(session.getAgentClass()) && !consoleChat
                && directed.findBySessionPublicId(session.getPublicId()).isEmpty();
    }
}
