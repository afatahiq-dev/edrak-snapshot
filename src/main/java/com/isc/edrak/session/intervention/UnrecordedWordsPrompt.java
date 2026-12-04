package com.isc.edrak.session.intervention;

import com.isc.edrak.common.Classification;
import com.isc.edrak.common.QuotedData;
import com.isc.edrak.directed.DirectedSessionRepository;
import com.isc.edrak.mcp.McpToolService;
import com.isc.edrak.provenance.CitationService;
import com.isc.edrak.session.AgentClass;
import com.isc.edrak.session.AgentSession;
import com.isc.edrak.session.AgentSessionRepository;
import com.isc.edrak.session.AgentSessionTurn;
import com.isc.edrak.session.AgentSessionTurnRepository;
import com.isc.edrak.session.SessionEventType;
import com.isc.edrak.session.SpokenWords;
import com.isc.edrak.session.delivery.SessionEventCommitted;
import com.isc.edrak.session.delivery.TurnsRecorded;
import com.isc.edrak.session.settled.TopicSpans;
import com.isc.edrak.session.topic.ConversationTopics;
import com.isc.edrak.session.unrecorded.UnrecordedWords;
import com.isc.edrak.session.unrecorded.UnrecordedWordsFinder;
import com.isc.edrak.session.unrecorded.UnrecordedWordsPromptProperties;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * EdrakQi reacts to what people say, not only to what agents propose (owner, 19 October 2026). In Nawaar's first
 * live session a Basra wholesaler described 8–10 emergency runs a month at about 25,000 dinars to protect a margin
 * of about 3,000, and EdrakQi said nothing, because Nawaar made only read calls and EdrakQi reacted only to
 * proposals. Now, when turns land on a relationship session, EdrakQi has the {@link UnrecordedWordsFinder} read
 * them and, for what a person said that the record does not hold, raises one {@code UNRECORDED_WORDS}: the
 * person's words, verbatim, what EdrakQi heard in them, the tool to propose them with and the arguments to start
 * from. EdrakQi never proposes them itself (ADR-004, EOC-001 1.1); it asks the agent to, with the person's words,
 * and a person confirms.
 *
 * <p><strong>Which sessions.</strong> Relationship sessions only — Labeeb's with customers, Nawaar's with experts
 * (the classes {@link SuggestedProbe} tells). A directed session has its directive composer, which already asks
 * turn by turn.
 *
 * <p><strong>When.</strong> After turns land ({@link TurnsRecorded}, after the sync commits), debounced per session:
 * EdrakQi waits {@code debounce} for the conversation to go on, and looks at one session at most once per
 * {@code debounce}. And once more as the session goes CLOSING, the last chance before the seal: one summary of
 * everything said and never proposed, on the record whatever the session's state.
 *
 * <p><strong>No storm.</strong> Once per session and quote: a quote already put to the agent in this session is
 * never put again, and the remaining set's hash is the intervention's primary object, so
 * {@link InterventionService}'s §6.2 deduplication holds even across a restart. At most {@code perTopic} about one
 * topic and {@code perSession} in all in an open session. Once the agent proposes citing the words the prompt is
 * resolved: the finder leaves out what a proposal from the session cites, and the closing summary leaves out what was
 * proposed.
 *
 * <p><strong>The topic (ADR-079).</strong> An ask belongs to the topic its words were said under
 * ({@link TopicSpans}). Words of an earlier topic are not asked about while a newer one holds, and their asks are not
 * replayed as the next move; they stay on the record and come back if the person returns to that topic. The closing
 * summary is apart: it is the last chance before the seal for everything said, whatever its topic.
 *
 * <p><strong>Only what is verifiable.</strong> Every quote is checked here again against the session's own
 * statement turns, whitespace aside, and must be at least {@link SpokenWords#MINIMUM_WORDS} words — what
 * {@code edrak.propose_pain} itself will accept — or it is dropped: a model's paraphrase is never a quote. The
 * quotes are the session's own turns, which its agent synced; an experience is named only when the session's
 * clearance may read it.
 *
 * <p>INFO, never blocking, deliverable once (ADR-066): the words stand in the session's turns, and nothing waits on
 * the agent reading this.
 */
@Component
public class UnrecordedWordsPrompt {

    /** ADR-106 stage 1: an agent whose conversation EdrakQi does not read. Null in a unit test: every one is read. */
    private com.isc.edrak.session.ConversationReading reading;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setReading(com.isc.edrak.session.ConversationReading reading) {
        this.reading = reading;
    }

    private static final Logger log = LoggerFactory.getLogger(UnrecordedWordsPrompt.class);

    public static final String TYPE = "UNRECORDED_WORDS";
    /** The standing of a prompt while the conversation goes on. */
    public static final String HEARD = "UNRECORDED";
    /** The standing of the one summary written as the conversation goes CLOSING. */
    public static final String CLOSING = "UNRECORDED_AT_CLOSING";
    static final String WORDS = "words:";
    /** A quarter-second each: a minute for a look under way to end before the closing summary gives up. */
    private static final int CLOSING_WAITS = 240;
    private static final Set<AgentClass> RELATIONSHIPS = Set.of(AgentClass.ENTERPRISE_AGENT,
            AgentClass.HUMAN_MEDIATED_AGENT, AgentClass.BUSINESS_AGENT);

    private final InterventionService interventions;
    private final ObjectProvider<UnrecordedWordsFinder> finder;
    private final AgentSessionRepository sessions;
    private final AgentSessionTurnRepository turns;
    private final DirectedSessionRepository directed;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final UnrecordedWordsPromptProperties properties;
    private final Clock clock;
    /** What the conversation is about now (ADR-079); null or empty, the whole conversation is one topic. */
    private final ObjectProvider<ConversationTopics> topics;

    /** Sessions with turns not yet looked at, and when to look. */
    private final Map<String, Instant> due = new ConcurrentHashMap<>();
    /** When each session was last looked at, for the least time between two looks. */
    private final Map<String, Instant> looked = new ConcurrentHashMap<>();
    /**
     * The words each session's proposals hold, as last read, and the proposal marker they were read at. The sync reads
     * them on every turn ({@link #stillUnproposed}); they change only when the agent proposes. Kept
     * {@link #PROPOSED_FOR} at most, so a proposal the marker cannot see (written by another path) is seen within it.
     */
    private record Proposed(String marker, Instant readAt, List<String> words) {
    }

    private static final java.time.Duration PROPOSED_FOR = java.time.Duration.ofSeconds(30);
    private static final int PROPOSED_SESSIONS = 5_000;
    private final Map<String, Proposed> proposedMemo = new ConcurrentHashMap<>();
    /** One look at a time per session: two looks at once would read the same turns twice. */
    private final Set<String> looking = ConcurrentHashMap.newKeySet();
    /** The finder may ask a model; never on the sync's thread nor on the shared scheduler's. */
    private final ExecutorService lookers = Executors.newFixedThreadPool(2, runnable -> {
        var thread = new Thread(runnable, "edrak-unrecorded-words");
        thread.setDaemon(true);
        return thread;
    });

    /** Without topics: the whole conversation is one topic, as before ADR-079. */
    public UnrecordedWordsPrompt(InterventionService interventions, ObjectProvider<UnrecordedWordsFinder> finder,
                                 AgentSessionRepository sessions, AgentSessionTurnRepository turns,
                                 DirectedSessionRepository directed, JdbcTemplate jdbc, ObjectMapper json,
                                 UnrecordedWordsPromptProperties properties, Clock clock) {
        this(interventions, finder, sessions, turns, directed, jdbc, json, properties, clock, null);
    }

    @Autowired
    public UnrecordedWordsPrompt(InterventionService interventions, ObjectProvider<UnrecordedWordsFinder> finder,
                                 AgentSessionRepository sessions, AgentSessionTurnRepository turns,
                                 DirectedSessionRepository directed, JdbcTemplate jdbc, ObjectMapper json,
                                 UnrecordedWordsPromptProperties properties, Clock clock,
                                 ObjectProvider<ConversationTopics> topics) {
        this.topics = topics;
        this.interventions = interventions;
        this.finder = finder;
        this.sessions = sessions;
        this.turns = turns;
        this.directed = directed;
        this.jdbc = jdbc;
        this.json = json;
        this.properties = properties;
        this.clock = clock;
    }

    @PreDestroy
    void stop() {
        lookers.shutdownNow();
    }

    // ── the triggers ──────────────────────────────────────────────────────

    /** A person's turns landed: look after the debounce. After the sync's commit, so the turns are readable. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onTurns(TurnsRecorded recorded) {
        if (!properties.asks() || recorded.turns() == null
                || recorded.turns().stream().noneMatch(t -> "HUMAN".equals(t.role()))
                || com.isc.edrak.session.ConversationReading.off(reading, recorded.sessionPublicId())) {
            return;
        }
        var now = clock.instant();
        var debounce = properties.prompt().debounce();
        var last = looked.get(recorded.sessionPublicId());
        var at = now.plus(debounce);
        if (last != null && last.plus(debounce).isAfter(at)) {
            at = last.plus(debounce);
        }
        due.putIfAbsent(recorded.sessionPublicId(), at);
    }

    /** The conversation goes CLOSING: the last chance before the seal. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onSessionEvent(SessionEventCommitted committed) {
        var event = committed.event();
        if (!properties.asks() || !SessionEventType.SESSION_CONTROL.name().equals(event.eventType())
                || !"CLOSING".equals(String.valueOf(event.payload().get("control")))
                || com.isc.edrak.session.ConversationReading.off(reading, event.sessionId())) {
            return;
        }
        due.remove(event.sessionId());
        lookers.submit(() -> atClosingSafely(event.sessionId()));
    }

    /** Every session whose debounce has passed, looked at off the caller's thread. Driven by the timer. */
    public int lookAtDue() {
        if (!properties.asks()) {
            due.clear();
            return 0;
        }
        var now = clock.instant();
        // A look older than the debounce no longer holds the next one back; forget it.
        var debounce = properties.prompt().debounce();
        looked.entrySet().removeIf(e -> e.getValue().plus(debounce).isBefore(now));
        var n = 0;
        for (var entry : List.copyOf(due.entrySet())) {
            if (!entry.getValue().isAfter(now) && due.remove(entry.getKey(), entry.getValue())) {
                var session = entry.getKey();
                lookers.submit(() -> safely(session, () -> look(session)));
                n++;
            }
        }
        return n;
    }

    /** Whether a look at the session is waiting for its debounce. */
    public boolean waiting(String sessionPublicId) {
        return due.containsKey(sessionPublicId);
    }

    private void safely(String sessionPublicId, Runnable work) {
        if (!looking.add(sessionPublicId)) {
            // Looked at by another thread right now: look again after it, not beside it.
            due.putIfAbsent(sessionPublicId, clock.instant().plus(properties.prompt().tick()));
            return;
        }
        run(sessionPublicId, work);
    }

    /** The closing summary is said once and cannot wait for a later look: it waits for the look under way. */
    private void atClosingSafely(String sessionPublicId) {
        for (var waited = 0; !looking.add(sessionPublicId); waited++) {
            if (waited >= CLOSING_WAITS) {
                log.warn("{}: a look stayed busy; the closing summary was not written", sessionPublicId);
                return;
            }
            try {
                Thread.sleep(250);
            } catch (InterruptedException stopping) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        run(sessionPublicId, () -> atClosing(sessionPublicId));
    }

    private void run(String sessionPublicId, Runnable work) {
        try {
            work.run();
        } catch (RuntimeException failure) {
            // Asking never fails the conversation it was meant for.
            log.warn("{}: what was said and not proposed was not asked for: {}", sessionPublicId,
                    failure.getMessage());
        } finally {
            looking.remove(sessionPublicId);
        }
    }

    // ── while the conversation goes on ────────────────────────────────────

    /**
     * Has the finder read the session's new turns and raises one {@code UNRECORDED_WORDS} per thing heard that is
     * not yet put to the agent here.
     *
     * @return the interventions raised; empty when there was nothing new, or it was already asked
     */
    public List<Intervention> look(String sessionPublicId) {
        looked.put(sessionPublicId, clock.instant());
        var reader = finder.getIfAvailable();
        if (!properties.asks() || reader == null) {
            return List.of();
        }
        var session = sessions.findByPublicId(sessionPublicId).orElse(null);
        if (session == null || !eligible(session) || !session.getState().isOpen()) {
            return List.of();
        }
        var statements = statements(session);
        var spans = spans(session);
        var before = asked(session);
        var asked = new LinkedHashSet<String>();
        before.forEach(a -> a.words().quotes().forEach(q -> asked.add(key(q.text()))));
        // The caps (ADR-079): so many asks per topic, and a ceiling for the whole conversation.
        var inSession = before.size();
        var inTopic = (int) before.stream().filter(a -> a.heardAt() == null || spans.current(a.heardAt())).count();
        var sequences = new HashMap<String, Integer>();
        statements.forEach(t -> sequences.putIfAbsent(t.getTurnRef(), t.getSequence()));
        // The words a proposal was withdrawn with (ADR-081): the agent already acted on them; never asked for.
        var withdrawn = withdrawnWords(sessionPublicId);
        var raised = new ArrayList<Intervention>();
        for (var words : reader.find(sessionPublicId)) {
            if (inSession >= properties.prompt().perSession() || inTopic >= properties.prompt().perTopic()) {
                break;
            }
            // Words said under an earlier topic are not raised while a newer one holds (ADR-079).
            var quotes = verbatim(words, statements).stream()
                    .filter(q -> !asked.contains(key(q.text())))
                    .filter(q -> withdrawn.isEmpty() || !isProposed(q.text(), withdrawn))
                    .filter(q -> spans.current(sequences.getOrDefault(q.turnRef(), Integer.MAX_VALUE))).toList();
            if (quotes.isEmpty()) {
                continue;
            }
            var heard = resolve(words, quotes, session);
            var intervention = interventions.raise(sessionPublicId, new InterventionService.Request(TYPE,
                    InterventionService.INFO,
                    "a person said, in this conversation, words that carry " + phrase(heard.kind())
                            + " the record does not hold, and no proposal from the session cites them (owner, "
                            + "19 October 2026): EdrakQi asks the agent to propose them with the person's words, "
                            + "never proposes them itself",
                    message(session, heard), List.of(WORDS + hash(quotes)), List.of(), HEARD, "PROPOSE",
                    heard.domainCode(), quotes.stream().map(UnrecordedWords.Quote::turnRef).distinct().toList(),
                    clock.instant(), detail(session, heard)));
            if (intervention != null) {
                raised.add(intervention);
                quotes.forEach(q -> asked.add(key(q.text())));
                inSession++;
                inTopic++;
            }
        }
        return raised;
    }

    // ── as the conversation goes CLOSING ──────────────────────────────────

    /**
     * One summary of everything said in the session and never proposed: what the finder hears in the turns not yet
     * looked at, and what EdrakQi already asked for that no proposal from the session cites. Written to the record
     * whatever the session's state (the agent reads it with {@code edrak.session_events}); null when everything
     * said was proposed.
     */
    public Intervention atClosing(String sessionPublicId) {
        if (!properties.asks()) {
            return null;
        }
        var session = sessions.findByPublicId(sessionPublicId).orElse(null);
        if (session == null || !eligible(session)) {
            return null;
        }
        looked.put(sessionPublicId, clock.instant());
        var statements = statements(session);
        // The seal lists exactly what was never proposed: read afresh, never from memory.
        var proposed = readProposedWords(session);
        var items = new ArrayList<UnrecordedWords>();
        var seen = new LinkedHashSet<String>();
        for (var earlier : askedBefore(session)) {
            var open = earlier.quotes().stream().filter(q -> !isProposed(q.text(), proposed))
                    .filter(q -> seen.add(key(q.text()))).toList();
            if (!open.isEmpty()) {
                items.add(resolve(earlier, open, session));
            }
        }
        var reader = finder.getIfAvailable();
        if (reader != null) {
            for (var words : reader.find(sessionPublicId)) {
                var open = verbatim(words, statements).stream().filter(q -> !isProposed(q.text(), proposed))
                        .filter(q -> seen.add(key(q.text()))).toList();
                if (!open.isEmpty()) {
                    items.add(resolve(words, open, session));
                }
            }
        }
        if (items.isEmpty()) {
            return null;
        }
        var detail = new LinkedHashMap<String, Object>();
        detail.put("closing", true);
        detail.put("items", items.stream().map(w -> item(session, w)).toList());
        detail.put("standing", standing());
        return interventions.raiseOnRecord(sessionPublicId, new InterventionService.Request(TYPE,
                InterventionService.INFO,
                "the conversation is closing, and words a person said in it carry what the record does not hold, "
                        + "with no proposal from the session citing them (owner, 19 October 2026): the last chance "
                        + "before the seal",
                closingMessage(session, items), List.of(WORDS + "closing"), List.of(), CLOSING, "PROPOSE",
                null, items.stream().flatMap(w -> w.quotes().stream()).map(UnrecordedWords.Quote::turnRef)
                        .distinct().toList(), clock.instant(), detail));
    }

    // ── what may be said ──────────────────────────────────────────────────

    private boolean eligible(AgentSession session) {
        return RELATIONSHIPS.contains(session.getAgentClass())
                && !consoleChat(session)
                && directed.findBySessionPublicId(session.getPublicId()).isEmpty();
    }

    /** The console's own chats: EdrakQi is the one talking there, so there is no agent to ask. */
    private static boolean consoleChat(AgentSession session) {
        var version = session.getAgentVersion();
        return version != null && (version.startsWith("console/") || version.startsWith("conversation/"));
    }

    private List<AgentSessionTurn> statements(AgentSession session) {
        return turns.findBySessionIdOrderBySequenceAsc(session.getId()).stream()
                .filter(AgentSessionTurn::isStatement).filter(t -> t.getText() != null).toList();
    }

    /**
     * The quotes that are exact spans of the session's statement turns, whitespace aside, at least three words; each
     * named by the turn it was found in (the one it names when that holds it, else the first that does).
     */
    static List<UnrecordedWords.Quote> verbatim(UnrecordedWords words, List<AgentSessionTurn> statements) {
        var out = new ArrayList<UnrecordedWords.Quote>();
        var seen = new LinkedHashSet<String>();
        for (var quote : words.quotes()) {
            if (quote == null || quote.text() == null) {
                continue;
            }
            var needle = spaced(quote.text());
            if (needle.isEmpty() || CitationService.normalise(needle).split(" ").length < SpokenWords.MINIMUM_WORDS
                    || !seen.add(needle)) {
                continue;
            }
            var named = statements.stream().filter(t -> t.getTurnRef().equals(quote.turnRef())
                    && spaced(t.getText()).contains(needle)).findFirst();
            var turn = named.or(() -> statements.stream().filter(t -> spaced(t.getText()).contains(needle))
                    .findFirst());
            turn.ifPresent(t -> out.add(new UnrecordedWords.Quote(t.getTurnRef(), needle)));
        }
        return out;
    }

    private static String spaced(String text) {
        return text == null ? "" : text.strip().replaceAll("\\s+", " ");
    }

    /** The same words, whatever their spacing, case or punctuation: how a quote is remembered as asked. */
    private static String key(String text) {
        return CitationService.normalise(text == null ? "" : text);
    }

    /** The words with their tool, and only an experience the session's clearance may read and an area it is in. */
    private UnrecordedWords resolve(UnrecordedWords words, List<UnrecordedWords.Quote> quotes, AgentSession session) {
        var kind = words.kind() == null ? UnrecordedWords.Kind.PAIN : words.kind();
        var tool = words.tool() == null || words.tool().isBlank() ? toolFor(kind) : words.tool().strip();
        var scope = session.getDomainScope() == null ? List.<String>of() : session.getDomainScope();
        var domain = words.domainCode() != null && scope.contains(words.domainCode()) ? words.domainCode()
                : scope.isEmpty() ? null : scope.getFirst();
        var experience = readable(words.experienceRef(), session) ? words.experienceRef() : null;
        return new UnrecordedWords(session.getPublicId(), kind, quotes, words.gist(), tool, experience, domain);
    }

    static String toolFor(UnrecordedWords.Kind kind) {
        return switch (kind) {
            case PAIN -> "edrak.propose_pain";
            case TRANSACTION_PATTERN -> "edrak.propose_transaction_pattern";
            case SOLUTION -> "edrak.propose_solution";
            case KNOWLEDGE -> "edrak.propose_knowledge";
        };
    }

    private boolean readable(String experienceRef, AgentSession session) {
        if (experienceRef == null || experienceRef.isBlank()) {
            return false;
        }
        var clearance = session.getClearance() == null ? Classification.INTERNAL : session.getClearance();
        var classifications = jdbc.queryForList("""
                select v.classification from experience e join experience_version v on v.experience_id = e.id
                where e.public_id = ? or e.code = ? order by v.version desc limit 1
                """, String.class, experienceRef.strip(), experienceRef.strip());
        return !classifications.isEmpty() && clearance.isAtLeastAsSensitiveAs(Classification.valueOf(
                classifications.getFirst()));
    }

    // ── the ledger: what was asked in the session, and what was proposed ──

    /** Which turns belong to the conversation's current topic; the whole conversation when nothing follows topics. */
    private TopicSpans spans(AgentSession session) {
        try {
            return TopicSpans.of(topics == null ? null : topics.getIfAvailable(), session);
        } catch (RuntimeException unread) {
            // Asking never fails for want of the topic: the conversation is read as one.
            log.debug("{}: the topic was not read for the asking: {}", session.getPublicId(), unread.getMessage());
            return TopicSpans.whole();
        }
    }

    /** Every {@code UNRECORDED_WORDS} raised in the session while it was open, as the words it put. */
    private List<UnrecordedWords> askedBefore(AgentSession session) {
        return asked(session).stream().map(Asked::words).toList();
    }

    /**
     * One {@code UNRECORDED_WORDS} put to the agent in this session, with the quotes no proposal from the session
     * cites yet, and where the agent's call starts.
     */
    public record StillUnproposed(String interventionId, UnrecordedWords words, Map<String, Object> arguments) {
    }

    /**
     * What EdrakQi asked the agent to propose in this session and nothing proposed from it holds yet, on the topic
     * the conversation is on now: what the sync's next move reads ({@code PROPOSE_UNRECORDED}). Only the asking
     * already on the record — no look, no model: the finder's work stays on its own thread.
     *
     * <p><strong>Which, and in what order (ADR-079).</strong> Only asks whose words were said under the current
     * topic, or under an earlier topic the person went back to; an ask of another topic stays stored, dormant. An ask
     * raised more than {@code expireAfter} (24 hours) ago is never put again: the person has moved on from it. Newest
     * first, by the turn the words were said in: the person's latest words are what they are still speaking about,
     * and an agent asked to propose them can check them with the person in the same breath. In SES-00000995 the
     * oldest-first order replayed the night's game-code asks to the agent all of the next day.
     */
    public List<StillUnproposed> stillUnproposed(String sessionPublicId) {
        var session = sessions.findByPublicId(sessionPublicId).orElse(null);
        if (session == null) {
            return List.of();
        }
        var spans = spans(session);
        var oldest = clock.instant().minus(properties.prompt().expireAfter());
        var asked = new ArrayList<>(asked(session).stream()
                .filter(a -> a.heardAt() == null || spans.current(a.heardAt()))
                .filter(a -> a.raisedAt() == null || !a.raisedAt().isBefore(oldest)).toList());
        if (asked.isEmpty()) {
            return List.of();
        }
        asked.sort(Comparator.comparing((Asked a) -> a.heardAt() == null ? Long.MAX_VALUE : a.heardAt())
                .thenComparingLong(Asked::sequence).reversed());
        var proposed = proposedWords(session);
        var out = new ArrayList<StillUnproposed>();
        for (var a : asked) {
            var open = a.words().quotes().stream().filter(q -> !isProposed(q.text(), proposed)).toList();
            if (open.isEmpty()) {
                continue;
            }
            var w = a.words();
            var words = new UnrecordedWords(w.sessionPublicId(), w.kind(), open, w.gist(),
                    w.tool() == null || w.tool().isBlank() ? toolFor(w.kind()) : w.tool(), w.experienceRef(),
                    w.domainCode());
            out.add(new StillUnproposed(a.interventionId(), words, arguments(session, words)));
        }
        return out;
    }

    /**
     * One ask on the record.
     *
     * @param sequence the ask's event sequence in the session's log
     * @param raisedAt when it was raised
     * @param heardAt  the turn sequence of the latest turn its words were said in, which says the topic they belong
     *                 to; null when no quoted turn is found (then it is read as the current topic's)
     */
    private record Asked(String interventionId, UnrecordedWords words, long sequence, Instant raisedAt,
                         Long heardAt) {
    }

    private record AskedRow(String payload, long sequence, Instant raisedAt, Long heardAt) {
    }

    @SuppressWarnings("unchecked")
    private List<Asked> asked(AgentSession session) {
        var out = new ArrayList<Asked>();
        for (var r : jdbc.query("""
                        select e.payload::text, e.sequence, e.created_at,
                               (select max(t.sequence) from agent_session_turn t,
                                       jsonb_array_elements(case when jsonb_typeof(e.payload -> 'detail' -> 'quotes')
                                           = 'array' then e.payload -> 'detail' -> 'quotes' else '[]'::jsonb end) q
                                 where t.session_id = e.session_id and t.turn_ref = q ->> 'turnRef') as heard_at
                          from agent_session_event e
                         where e.session_id = ? and e.event_type = 'INTERVENTION' and e.payload ->> 'type' = ?
                           and e.payload -> 'institutionalContext' ->> 'standing' = ? order by e.sequence""",
                (rs, n) -> new AskedRow(rs.getString(1), rs.getLong(2), rs.getTimestamp(3).toInstant(),
                        rs.getObject(4) == null ? null : rs.getLong(4)),
                session.getId(), TYPE, HEARD)) {
            var row = r.payload();
            var payload = (Map<String, Object>) json.readValue(row, Map.class);
            if (!(payload.get("detail") instanceof Map<?, ?> detail) || !(detail.get("quotes") instanceof List<?> qs)) {
                continue;
            }
            var quotes = new ArrayList<UnrecordedWords.Quote>();
            for (var q : qs) {
                if (q instanceof Map<?, ?> m && m.get("text") != null) {
                    quotes.add(new UnrecordedWords.Quote(String.valueOf(m.get("turnRef")), String.valueOf(m.get("text"))));
                }
            }
            UnrecordedWords.Kind kind;
            try {
                kind = UnrecordedWords.Kind.valueOf(String.valueOf(detail.get("kind")));
            } catch (IllegalArgumentException unknown) {
                kind = UnrecordedWords.Kind.PAIN;
            }
            out.add(new Asked(String.valueOf(payload.get("interventionId")), new UnrecordedWords(session.getPublicId(),
                    kind, quotes, (String) detail.get("gist"), (String) detail.get("tool"),
                    (String) detail.get("experienceRef"), (String) detail.get("domain")), r.sequence(), r.raisedAt(),
                    r.heardAt()));
        }
        return out;
    }

    /** The quotes already put to the agent in this session, normalised: never put again. */
    public Set<String> alreadyAsked(String sessionPublicId) {
        return sessions.findByPublicId(sessionPublicId).map(this::alreadyAsked).orElse(Set.of());
    }

    private Set<String> alreadyAsked(AgentSession session) {
        var out = new LinkedHashSet<String>();
        askedBefore(session).forEach(w -> w.quotes().forEach(q -> out.add(key(q.text()))));
        return out;
    }

    /**
     * The words proposals from the session cite, normalised: a pain's testimony ({@code pain_observation}), a
     * transaction pattern's and a solution's evidence, and the quotes and text of the knowledge and experiences the
     * session's agent proposed. What makes an earlier prompt resolved.
     *
     * <p>Knowledge and experiences carry no session column of their own: an agent's proposal is tied to its session
     * by its {@code tool_invocation} ({@code session_public_id}), and its quotes are its {@code object_source_ref}
     * rows. A knowledge version whose {@code origin_ref} names the session counts too. In SES-00000995 Labeeb
     * proposed knowledge holding the person's words, and the KNOWLEDGE asks for them were replayed anyway.
     */
    private List<String> proposedWords(AgentSession session) {
        var id = session.getPublicId();
        var marker = proposalMarker(id);
        var now = clock.instant();
        var known = proposedMemo.get(id);
        if (known != null && known.marker().equals(marker) && known.readAt().plus(PROPOSED_FOR).isAfter(now)) {
            return known.words();
        }
        var words = List.copyOf(readProposedWords(session));
        if (proposedMemo.size() >= PROPOSED_SESSIONS) {
            proposedMemo.clear();
        }
        proposedMemo.put(id, new Proposed(marker, now, words));
        return words;
    }

    /**
     * What changes when something is proposed from the session: how many tool calls its agent made and the latest,
     * and how many testimonies, solutions, knowledge versions and transaction patterns name it. One query, each part
     * on an index (V120), where reading the words is five queries and a scan of the patterns' evidence.
     */
    private String proposalMarker(String sessionPublicId) {
        return jdbc.queryForObject("""
                select (select count(*) || '@' || coalesce(max(invoked_at)::text, '-') from tool_invocation
                         where session_public_id = ?)
                       || '/' || (select count(*) from pain_observation where session_public_id = ?)
                       || '/' || (select count(*) from solution_version where session_ref = ?)
                       || '/' || (select count(*) from knowledge_version where origin_ref = ?)
                       || '/' || (select count(*) from transaction_pattern_version where origin_ref = ?)
                       || '/' || (select count(*) from proposal_withdrawal where session_public_id = ?)""",
                String.class, sessionPublicId, sessionPublicId, sessionPublicId, sessionPublicId, sessionPublicId,
                sessionPublicId);
    }

    private List<String> readProposedWords(AgentSession session) {
        var id = session.getPublicId();
        var out = new ArrayList<String>();
        jdbc.queryForList("""
                select r.quote from object_source_ref r
                  join tool_invocation i on i.result_public_id = r.object_public_id
                 where i.session_public_id = ? and i.tool_name in (?, ?) and r.quote is not null
                union all
                select v.content from knowledge_version v join knowledge_entry e on e.id = v.knowledge_id
                 where v.origin_ref = ? or e.public_id in (select result_public_id from tool_invocation
                                                           where session_public_id = ? and tool_name = ?)
                """, String.class, id, McpToolService.TOOL_PROPOSE_KNOWLEDGE, McpToolService.TOOL_PROPOSE_EXPERIENCE,
                id, id, McpToolService.TOOL_PROPOSE_KNOWLEDGE).stream()
                .filter(t -> t != null).map(UnrecordedWordsPrompt::key).filter(t -> !t.isBlank()).forEach(out::add);
        // A proposal withdrawn on the person's word (ADR-081 decision 5): the words they took it back with are handled.
        out.addAll(withdrawnWords(id));
        var rows = new ArrayList<String>();
        rows.addAll(jdbc.queryForList("select quotes::text from pain_observation where session_public_id = ?",
                String.class, id));
        rows.addAll(jdbc.queryForList("select evidence -> 'quotes' from solution_version where session_ref = ?",
                String.class, id));
        rows.addAll(jdbc.queryForList("select evidence -> 'quotes' from transaction_pattern_version "
                + "where origin_ref = ? or evidence::text like ?", String.class, id, "%" + id + "#%"));
        for (var row : rows) {
            if (row == null) {
                continue;
            }
            var parsed = json.readValue(row, Object.class);
            if (parsed instanceof List<?> list) {
                list.stream().filter(q -> q != null).map(q -> key(String.valueOf(q))).filter(q -> !q.isBlank())
                        .forEach(out::add);
            }
        }
        return out;
    }

    /**
     * The person's words an agent quoted to withdraw or supersede a proposal of this session (ADR-081), normalised.
     * The agent acted on them: they are never asked for as unrecorded, nor handed back as {@code PROPOSE_UNRECORDED}.
     * The proposal withdrawn keeps its own words on the record (nothing is deleted), so they stay handled too.
     */
    private List<String> withdrawnWords(String sessionPublicId) {
        return jdbc.queryForList("""
                select q ->> 'text' from proposal_withdrawal w,
                       jsonb_array_elements(case when jsonb_typeof(w.quotes) = 'array' then w.quotes
                                                 else '[]'::jsonb end) q
                 where w.session_public_id = ?""", String.class, sessionPublicId).stream()
                .filter(t -> t != null).map(UnrecordedWordsPrompt::key).filter(t -> !t.isBlank()).toList();
    }

    /** Proposed when a proposal's words hold the quote, or the quote holds them (a statement cut shorter). */
    static boolean isProposed(String quote, List<String> proposed) {
        var k = key(quote);
        return proposed.stream().anyMatch(p -> p.contains(k) || (p.split(" ").length >= SpokenWords.MINIMUM_WORDS
                && k.contains(p)));
    }

    static String hash(List<UnrecordedWords.Quote> quotes) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            quotes.stream().map(q -> key(q.text())).sorted()
                    .forEach(k -> digest.update((k + "\n").getBytes(StandardCharsets.UTF_8)));
            return HexFormat.of().formatHex(digest.digest()).substring(0, 16);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    // ── EdrakQi's words ───────────────────────────────────────────────────

    private static String who(AgentSession session) {
        return session.getAgentClass() == AgentClass.BUSINESS_AGENT ? "The expert" : "The person";
    }

    static String phrase(UnrecordedWords.Kind kind) {
        return switch (kind) {
            case PAIN -> "a pain";
            case TRANSACTION_PATTERN -> "how value changes hands (a transaction pattern)";
            case SOLUTION -> "a solution they wish for";
            case KNOWLEDGE -> "a piece of knowledge";
        };
    }

    private static String quoted(List<UnrecordedWords.Quote> quotes) {
        var said = new StringBuilder();
        for (var q : quotes) {
            if (!said.isEmpty()) {
                said.append(" … ");
            }
            said.append(QuotedData.json(q.text(), 300));
        }
        return said.toString();
    }

    private static String message(AgentSession session, UnrecordedWords heard) {
        var said = new StringBuilder(who(session)).append(" described ").append(phrase(heard.kind())).append(": ")
                .append(quoted(heard.quotes())).append(". ");
        if (heard.gist() != null && !heard.gist().isBlank()) {
            said.append("EdrakQi heard: ").append(QuotedData.json(heard.gist(), 200)).append(". ");
        }
        said.append("Nothing proposed from this conversation holds it. Propose it with ").append(heard.tool())
                .append(", quoting their words exactly (detail.arguments is where to start; the words are in "
                        + "detail.quotes, verbatim). EdrakQi does not propose it for them and a person confirms it; "
                        + "if they did not mean it so, ask them, and propose nothing they did not say.");
        return said.toString();
    }

    private static String closingMessage(AgentSession session, List<UnrecordedWords> items) {
        var said = new StringBuilder("This conversation is closing. ").append(who(session))
                .append(" said these, and nothing proposed from it holds them: ");
        var i = 1;
        for (var w : items) {
            said.append(i++).append(") ").append(phrase(w.kind())).append(", ").append(quoted(w.quotes()))
                    .append(" (").append(w.tool()).append("); ");
        }
        said.append("Before the seal, propose what the person meant with the tool named, quoting their words "
                + "exactly (detail.items carries each with its arguments). EdrakQi proposes none of it for them.");
        return said.toString();
    }

    private static Map<String, Object> standing() {
        return Map.of("words", "the person's, verbatim from this session's turns",
                "heard", "EdrakQi's reading of them, for the agent and the person to decide; never filed",
                "who proposes", "the agent, with the person's words; EdrakQi never does, and a person confirms");
    }

    private static Map<String, Object> detail(AgentSession session, UnrecordedWords heard) {
        var detail = item(session, heard);
        detail.put("standing", standing());
        return detail;
    }

    private static LinkedHashMap<String, Object> item(AgentSession session, UnrecordedWords heard) {
        var detail = new LinkedHashMap<String, Object>();
        detail.put("kind", heard.kind().name());
        detail.put("gist", heard.gist());
        detail.put("quotes", heard.quotes().stream().map(q -> {
            var m = new LinkedHashMap<String, Object>();
            m.put("turnRef", q.turnRef());
            m.put("text", q.text());
            return m;
        }).toList());
        detail.put("tool", heard.tool());
        detail.put("arguments", arguments(session, heard));
        detail.put("experienceRef", heard.experienceRef());
        detail.put("domain", heard.domainCode());
        return detail;
    }

    /**
     * Where the agent's call starts: the session, the person's words where the tool takes them, the area and the
     * experience when known. What only the person can say (a title, the steps) is left to the agent, and
     * {@code inspiredBy} is absent: these are the person's words, not an answer to a suggestion.
     */
    static Map<String, Object> arguments(AgentSession session, UnrecordedWords heard) {
        var words = heard.quotes().stream().map(UnrecordedWords.Quote::text).toList();
        var args = new LinkedHashMap<String, Object>();
        args.put("sessionId", session.getPublicId());
        switch (heard.tool()) {
            case "edrak.propose_pain" -> {
                args.put("statement", words.getFirst());
                args.put("language", words.getFirst().codePoints().anyMatch(c -> c >= 0x0600 && c <= 0x06FF)
                        ? "ar" : "en");
                putIfKnown(args, "domain", heard.domainCode());
                if (words.size() > 1) {
                    args.put("quotes", words.subList(1, words.size()));
                }
                putIfKnown(args, "experienceRef", heard.experienceRef());
            }
            case "edrak.propose_transaction_pattern" -> {
                args.put("sourceQuotes", words);
                args.put("turns", heard.quotes().stream().map(q -> session.getPublicId() + "#" + q.turnRef())
                        .distinct().toList());
                if (heard.domainCode() != null) {
                    args.put("domainCodes", List.of(heard.domainCode()));
                }
                if (heard.experienceRef() != null) {
                    args.put("experienceRefs", List.of(heard.experienceRef()));
                }
            }
            case "edrak.propose_solution" -> {
                args.put("quotes", words);
                putIfKnown(args, "experienceRef", heard.experienceRef());
            }
            case "edrak.propose_knowledge" -> {
                args.put("sourceQuotes", words);
                if (heard.domainCode() != null) {
                    args.put("domains", List.of(heard.domainCode()));
                }
            }
            default -> args.put("quotes", words);
        }
        return args;
    }

    private static void putIfKnown(Map<String, Object> args, String key, String value) {
        if (value != null && !value.isBlank()) {
            args.put(key, value);
        }
    }
}
