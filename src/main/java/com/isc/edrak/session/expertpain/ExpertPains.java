package com.isc.edrak.session.expertpain;

import com.isc.edrak.common.Classification;
import com.isc.edrak.common.QuotedData;
import com.isc.edrak.common.TextSimilarity;
import com.isc.edrak.directed.DirectedSessionRepository;
import com.isc.edrak.directed.DirectiveModel;
import com.isc.edrak.directed.Phrases;
import com.isc.edrak.pain.ExpertPain;
import com.isc.edrak.pain.PainHelixWeights;
import com.isc.edrak.pain.PainObservations;
import com.isc.edrak.pain.PainProperties;
import com.isc.edrak.session.AgentClass;
import com.isc.edrak.session.AgentSession;
import com.isc.edrak.session.AgentSessionRepository;
import com.isc.edrak.session.expertpain.RelevanceJudge.Judged;
import com.isc.edrak.session.expertpain.RelevanceJudge.Outcome;
import com.isc.edrak.session.intervention.Intervention;
import com.isc.edrak.session.intervention.InterventionService;
import com.isc.edrak.session.nextmove.NextMoveProperties;
import com.isc.edrak.session.topic.ConversationTopicShifted;
import com.isc.edrak.session.topic.ConversationTopics;
import com.isc.edrak.session.topic.Topic;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * EdrakQi tells a customer conversation about the pains domain experts brought through Nawaar, when the customer's
 * problem is close to them (owner, 22 October 2026; ADR-077; ADR-079 part 2).
 *
 * <p>Twenty-two Labeeb conversations about a grocery shop losing orders between WhatsApp and a notebook, all filed in
 * {@code merchant}; 559 pains Nawaar's experts brought in {@code fmcg-distribution}, 71 weighed by Helix. Not one was
 * ever put to a customer: the only contact was a 0.05 overlap in a {@code propose_pain} match list. Labeeb could only
 * learn of an expert's pain by guessing the area and the words.
 *
 * <p><strong>Which pains.</strong> All of:
 * <ul>
 *   <li>brought by an expert: a {@code pain_observation} of a BUSINESS_AGENT other than this session's agent, and
 *       none in this session;</li>
 *   <li>alive: PROPOSED or CONFIRMED, not merged, not archived, never an outside agent's own PROPOSED pain (nobody
 *       said it), within the session's clearance and never above INTERNAL;</li>
 *   <li>weighty: Helix judged it real and core or of high importance, or a person confirmed it, or two distinct people
 *       were observed with it;</li>
 *   <li>in an area {@link CloseAreas} finds close to the conversation's current topic, or one this conversation filed
 *       a pain in;</li>
 *   <li>judged by EdrakQi's conversation model to be a pain this customer would recognise in their own situation
 *       ({@link RelevanceJudge}), at {@code min-confidence} or above, against the topic's subject and the person's
 *       words since the topic began — never words from before it. Word overlap no longer decides: on production the
 *       pains were in English, the customers spoke Iraqi Arabic, and only function words were ever shared. The
 *       weightiest {@code candidates} (40) are shown to the model; shared words only break ties among equally weighty
 *       ones, never exclude a pain in another language. A model that is down, slow or out of shape judges nothing,
 *       and nothing is offered;</li>
 *   <li>a pain only test sessions brought reaches only a test session, unless {@code include-test} says otherwise.</li>
 * </ul>
 *
 * <p><strong>When the model is asked.</strong> Once per (session, topic version, candidate set), again when the
 * topic shifts ({@link ConversationTopicShifted}) or the person has said {@code rejudge-turns} (4) more things on it.
 * Off the sync's thread, on two judges with a short queue; kept in memory and in {@code expert_pain_judgement} (V118),
 * which is also what a corroboration answers to ({@link #judged}).
 *
 * <p><strong>What crosses.</strong> To the agent, {@link ExpertPain}: the pain's recorded statement, its area and
 * state, how many experts and observations, and Helix's weighing as an outside agent's view at 0.5. Never a quote, a
 * person, the expert's session or the agent that brought it: "domain experts (via Nawaar)". To the conversation model,
 * within {@code model-ceiling} (INTERNAL): the pains' statements and areas, the topic's subject and the person's
 * words, as they go to it for the digest; nothing else.
 *
 * <p><strong>When it is offered.</strong> In {@code edrak.propose_pain}'s answer ({@link #nearFiled}), and as the
 * {@code EXPERT_PAIN_PROBE} move once the customer has explained the problem ({@link #probe}). Each offer is an
 * {@code EXPERT_PAIN_NEARBY} intervention on the session's log, recorded with the topic version it was made under:
 * §6.2's deduplication with the pain as the primary object says each pain once per topic, the audit row records it,
 * and the wire shows it. A pain offered under an earlier topic is offered again only when the model judged it relevant
 * to the new one. At most {@code per-topic} (3) moves on one topic, {@code per-session} (6) in all.
 *
 * <p>Only to customer conversations: an enterprise agent's or a human-mediated one, never a business agent's (Nawaar
 * talks to the experts themselves) and never a directed session (its composer speaks for it).
 */
@Component
public class ExpertPains {

    private static final Logger log = LoggerFactory.getLogger(ExpertPains.class);

    public static final String TYPE = "EXPERT_PAIN_NEARBY";
    public static final String STANDING = "EXPERT_PAIN";
    /** The offer was made as EdrakQi's next move. */
    public static final String MOMENT_MOVE = "NEXT_MOVE";
    /** The offer was made in {@code edrak.propose_pain}'s answer. */
    public static final String MOMENT_PROPOSE = "PROPOSE_PAIN";
    static final Set<AgentClass> CUSTOMERS = Set.of(AgentClass.ENTERPRISE_AGENT, AgentClass.HUMAN_MEDIATED_AGENT);
    /** At most this many travel in one {@code propose_pain} answer. */
    static final int MOST_NEARBY = 3;
    /** The customer's words read for what their problem is: their latest turns on the current topic. */
    static final int HUMAN_TURNS_READ = 8;
    /** Not before the customer has explained the problem: this many of their turns, or a pain proposed here. */
    static final int EXPLAINED = 3;
    /** How many judged pains one background read keeps for the moves. */
    private static final int KEPT = 10;
    /** The pool one area offers, newest first: far more than any conversation needs. */
    private static final int POOL = 600;
    /** The least shared words that break a tie: one shared word is as often chance as meaning. */
    static final int TIE_WORDS = 2;
    /** A judgement that failed is asked again after this, or as soon as what it would judge changes. */
    static final Duration RETRY_FAILED = Duration.ofMinutes(5);

    private final AgentSessionRepository sessions;
    private final DirectedSessionRepository directed;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final CloseAreas areas;
    private final PainHelixWeights weights;
    private final PainObservations observations;
    private final PainProperties painProperties;
    private final InterventionService interventions;
    private final ExpertPainProperties properties;
    private final NextMoveProperties refresh;
    private final ConversationTopics topics;
    private final ObjectProvider<DirectiveModel> models;
    private final Clock clock;
    private final Set<String> stopWords;
    private final Map<Outcome, Counter> judgements = new EnumMap<>(Outcome.class);

    /** One background read: under which topic version, and the pains judged relevant to it, in order. */
    private record Read(Instant at, int topicVersion, List<ExpertPain> ranked, Map<String, Judged> judged) {
    }

    /**
     * The model's last judgement for a session: what it judged (topic version, candidate set, the person's turns on
     * the topic) and what it found. A failed one is kept in memory only, so a model that is down is not asked again
     * at every read.
     */
    record Judgement(int topicVersion, String candidates, int humanTurns, Instant at, List<Judged> relevant,
                     boolean failed) {
    }

    private final Map<String, Read> reads = new ConcurrentHashMap<>();
    private final Map<String, Judgement> judged = new ConcurrentHashMap<>();
    /** Areas a {@code propose_pain} from the conversation named, beyond the close ones. */
    private final Map<String, Set<String>> filedIn = new ConcurrentHashMap<>();
    private final Set<String> reading = ConcurrentHashMap.newKeySet();
    private final ExecutorService readers = Executors.newFixedThreadPool(2, runnable -> {
        var thread = new Thread(runnable, "edrak-expert-pains");
        thread.setDaemon(true);
        return thread;
    });
    /** The model's calls, bounded: two at a time, a few waiting; past that a read offers nothing and asks later. */
    private final ExecutorService judges = new ThreadPoolExecutor(2, 2, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(8), runnable -> {
                var thread = new Thread(runnable, "edrak-expert-pains-judge");
                thread.setDaemon(true);
                return thread;
            });

    public ExpertPains(AgentSessionRepository sessions, DirectedSessionRepository directed, JdbcTemplate jdbc,
                       ObjectMapper json, CloseAreas areas, PainHelixWeights weights, PainObservations observations,
                       PainProperties painProperties, InterventionService interventions,
                       ExpertPainProperties properties, NextMoveProperties refresh, ConversationTopics topics,
                       ObjectProvider<DirectiveModel> models, MeterRegistry meters, Clock clock) {
        this.sessions = sessions;
        this.directed = directed;
        this.jdbc = jdbc;
        this.json = json;
        this.areas = areas;
        this.weights = weights;
        this.observations = observations;
        this.painProperties = painProperties;
        this.interventions = interventions;
        this.properties = properties;
        this.refresh = refresh;
        this.topics = topics;
        this.models = models;
        this.clock = clock;
        this.stopWords = properties.foldedStopWords();
        var registry = meters == null ? new SimpleMeterRegistry() : meters;
        for (var outcome : Outcome.values()) {
            judgements.put(outcome, Counter.builder("edrak.expert-pains.judgements")
                    .description("The conversation model's judgements of which experts' pains a customer would "
                            + "recognise, by outcome (ADR-079 part 2)")
                    .tag("outcome", outcome.name().toLowerCase(Locale.ROOT)).register(registry));
        }
    }

    @PreDestroy
    void stop() {
        readers.shutdownNow();
        judges.shutdownNow();
    }

    /** One pain put to the conversation as the next move, and the intervention that recorded the offer. */
    public record Probe(ExpertPain pain, String interventionId) {
    }

    // ── who hears ─────────────────────────────────────────────────────────

    /** A customer conversation, with the switch on: an enterprise or human-mediated agent's, not directed. */
    public boolean customer(AgentSession session) {
        if (!properties.enabled() || session == null || !CUSTOMERS.contains(session.getAgentClass())) {
            return false;
        }
        var version = session.getAgentVersion();
        if (version != null && (version.startsWith("console/") || version.startsWith("conversation/"))) {
            return false;
        }
        return directed.findBySessionPublicId(session.getPublicId()).isEmpty();
    }

    /**
     * True when the session said it was an integration test: its purpose or business objective begins
     * "[integration test]" or "Integration test", or the objective carries "[integration test]" anywhere. Nawaar's
     * automated runs say so; Labeeb's harness says nothing, so it is treated as a real customer.
     */
    static boolean isTest(String purpose, String objective) {
        return com.isc.edrak.session.TestRuns.stated(purpose, objective);
    }

    static boolean isTest(AgentSession session) {
        return session.isTestRun() || com.isc.edrak.session.TestRuns.stated(session);
    }

    // ── the moves' ground, read off the sync's thread ──────────────────────

    /** The pains last judged relevant to the conversation, or empty before the first judgement lands. */
    public List<ExpertPain> ranked(String sessionPublicId) {
        var read = reads.get(sessionPublicId);
        return read == null ? List.of() : read.ranked();
    }

    /** The pains judged relevant under this very topic version: a read made for an earlier topic offers nothing. */
    private Read readFor(String sessionPublicId, int topicVersion) {
        var read = reads.get(sessionPublicId);
        return read == null || read.topicVersion() != topicVersion ? null : read;
    }

    /**
     * The topic moved: what was judged for the old one no longer stands. Nothing is asked on this thread (it may be a
     * sync's): with the read gone, the very next {@link #refreshIfDue} — the sync's own next move asks for it — judges
     * the new topic in the background.
     */
    @EventListener
    public void onShifted(ConversationTopicShifted shifted) {
        if (shifted.sessionPublicId() != null) {
            reads.remove(shifted.sessionPublicId());
        }
    }

    /** Reads the conversation's pains again off the caller's thread, unless it was done within the refresh. */
    public void refreshIfDue(String sessionPublicId) {
        if (!properties.enabled()) {
            return;
        }
        var last = reads.get(sessionPublicId);
        if (last != null && last.at().plus(refresh.refresh()).isAfter(clock.instant())) {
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
                    log.warn("{}: the experts' pains near it were not read: {}", sessionPublicId, failure.getMessage());
                } finally {
                    reading.remove(sessionPublicId);
                }
            });
        } catch (RejectedExecutionException stopping) {
            reading.remove(sessionPublicId);
        }
    }

    /**
     * Reads the conversation's pains now, on the caller's thread, and keeps them: the candidates in the close areas,
     * judged by the model when what it would judge changed. Blocks on the model for at most {@code model-timeout};
     * never call it on a sync's thread.
     */
    public List<ExpertPain> readNow(String sessionPublicId) {
        var session = sessions.findByPublicId(sessionPublicId).orElse(null);
        if (session == null || !customer(session)) {
            return List.of();
        }
        var topic = topic(session);
        var heard = heard(session, topic);
        var close = new LinkedHashSet<String>(areas.ofNow(session));
        close.addAll(filedAreas(session));
        var candidates = candidates(pool(session, close), texts(topic, heard));
        if (candidates.isEmpty()) {
            if (readFor(sessionPublicId, topic.version()) == null) {
                log.info("{}: no expert's pain to judge for topic {} ({}): areas {}", sessionPublicId,
                        topic.version(), topic.subject(), close.isEmpty() ? "none close" : close);
            }
            reads.put(sessionPublicId, new Read(clock.instant(), topic.version(), List.of(), Map.of()));
            return List.of();
        }
        var judgement = judgement(session, topic, heard, candidates);
        var byRef = new HashMap<String, Candidate>();
        candidates.forEach(c -> byRef.put(c.pain().pain(), c));
        var why = new LinkedHashMap<String, Judged>();
        var ranked = new ArrayList<ExpertPain>();
        for (var j : judgement.relevant()) {
            var candidate = byRef.get(j.pain());
            if (candidate != null) {
                ranked.add(candidate.pain().at(j.confidence()));
                why.put(j.pain(), j);
            }
        }
        ranked.sort(Comparator.comparingDouble(ExpertPain::overlap).reversed().thenComparing(WEIGHT));
        var kept = ranked.stream().limit(KEPT).toList();
        reads.put(sessionPublicId, new Read(clock.instant(), topic.version(), kept, Map.copyOf(why)));
        return kept;
    }

    /** The current topic; without the topic component (a unit test), the opening one. */
    private Topic topic(AgentSession session) {
        if (topics != null) {
            return topics.current(session);
        }
        return new Topic(session.getPurpose(), CloseAreas.problemText(session), 0, Topic.OPENING_VERSION, null,
                Topic.Reason.OPENING, null);
    }

    /** The person's own words since the topic began, oldest first: never a turn from before {@code since}. */
    private List<String> heard(AgentSession session, Topic topic) {
        if (topics == null) {
            return List.of();
        }
        return topics.humanTurnsSince(session.getId(), topic.since(), HUMAN_TURNS_READ).stream()
                .map(ConversationTopics.HumanTurn::text).filter(t -> t != null && !t.isBlank()).toList();
    }

    private static List<String> texts(Topic topic, List<String> heard) {
        var out = new ArrayList<String>();
        if (topic.subject() != null && !topic.subject().isBlank()) {
            out.add(topic.subject());
        }
        out.addAll(heard);
        return out;
    }

    /** The areas of the pains this conversation filed, and of those a {@code propose_pain} from it named. */
    private Set<String> filedAreas(AgentSession session) {
        var out = new LinkedHashSet<String>(filedIn.getOrDefault(session.getPublicId(), Set.of()));
        out.addAll(jdbc.queryForList("""
                select distinct v.area_code from pain_observation o
                join pain_version v on v.pain_id = o.pain_id and v.version = o.pain_version
                where o.session_public_id = ?""", String.class, session.getPublicId()));
        return out;
    }

    // ── the judgement ─────────────────────────────────────────────────────

    /**
     * The judgement in force for the session's topic: the last one, while the topic, the candidates and (within
     * {@code rejudge-turns}) the person's words are what it judged; otherwise the model is asked again.
     */
    Judgement judgement(AgentSession session, Topic topic, List<String> heard, List<Candidate> candidates) {
        var hash = hash(candidates);
        var turns = CloseAreas.humanTurns(jdbc, session, topic.since());
        var last = judged.get(session.getPublicId());
        if (last == null || last.topicVersion() != topic.version()) {
            last = stored(session, topic.version());
        }
        if (last != null && last.topicVersion() == topic.version() && last.candidates().equals(hash)
                && turns - last.humanTurns() < properties.rejudgeTurns()
                && (!last.failed() || last.at().plus(RETRY_FAILED).isAfter(clock.instant()))) {
            return last;
        }
        var now = ask(session, topic, heard, candidates, hash, turns);
        judged.put(session.getPublicId(), now);
        return now;
    }

    private Judgement ask(AgentSession session, Topic topic, List<String> heard, List<Candidate> candidates,
                          String hash, int turns) {
        var ceiling = properties.modelCeiling();
        // The customer's words and the pains go to the model only within its ceiling, as for the digest.
        var said = heard.stream().filter(t -> ceiling.isAtLeastAsSensitiveAs(classificationOf(t))).toList();
        var subject = topic.subject() != null && ceiling.isAtLeastAsSensitiveAs(classificationOf(topic.subject()))
                ? topic.subject() : null;
        var shown = candidates.stream().filter(c -> ceiling.isAtLeastAsSensitiveAs(c.classification()))
                .map(Candidate::pain).toList();
        Judgement out;
        if (shown.isEmpty() || (said.isEmpty() && subject == null)) {
            out = new Judgement(topic.version(), hash, turns, clock.instant(), List.of(), true);
            return out;
        }
        var asked = new HashSet<String>();
        shown.forEach(p -> asked.add(p.pain()));
        var answer = RelevanceJudge.ask(models == null ? null : models.getIfAvailable(), judges,
                session.getPublicId(), RelevanceJudge.prompt(subject, said, shown), asked, properties.minConfidence(),
                properties.modelTimeout().toMillis(), json);
        judgements.get(answer.outcome()).increment();
        if (answer.outcome() != Outcome.JUDGED) {
            if (answer.outcome() == Outcome.UNAVAILABLE) {
                log.info("{}: no conversation model to judge the experts' pains; none is offered",
                        session.getPublicId());
            }
            return new Judgement(topic.version(), hash, turns, clock.instant(), List.of(), true);
        }
        out = new Judgement(topic.version(), hash, turns, clock.instant(), answer.relevant(), false);
        store(session, out, shown.size(), answer.model());
        log.info("{}: the model judged {} of {} experts' pains relevant to topic {}", session.getPublicId(),
                out.relevant().size(), shown.size(), topic.version());
        return out;
    }

    /** A turn the person marked confidential is above an INTERNAL ceiling, as for the unrecorded-words finder. */
    public static Classification classificationOf(String text) {
        return Phrases.classificationOf(text);
    }

    /** The candidates' identity: their refs and versions, in a stable order. */
    static String hash(List<Candidate> candidates) {
        var keys = candidates.stream().map(c -> c.pain().pain() + "@" + c.pain().version()).sorted().toList();
        try {
            var digest = MessageDigest.getInstance("SHA-256")
                    .digest(String.join(",", keys).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private void store(AgentSession session, Judgement judgement, int shown, String model) {
        try {
            jdbc.update("""
                            insert into expert_pain_judgement (id, session_id, topic_version, candidates_hash,
                                candidates, human_turns, model, relevant, judged_at)
                            values (?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?)""",
                    UUID.randomUUID(), session.getId(), judgement.topicVersion(), judgement.candidates(), shown,
                    judgement.humanTurns(), model == null ? null : model.substring(0, Math.min(200, model.length())),
                    json.writeValueAsString(judgement.relevant()), Timestamp.from(judgement.at()));
        } catch (RuntimeException failure) {
            // Kept in memory all the same: a restart asks again.
            log.warn("{}: the judgement of the experts' pains was not stored: {}", session.getPublicId(),
                    failure.getMessage());
        }
    }

    /** The latest stored judgement for the session's topic version, for a restart; null when there is none. */
    @SuppressWarnings("unchecked")
    private Judgement stored(AgentSession session, int topicVersion) {
        var rows = jdbc.query("""
                        select candidates_hash, human_turns, judged_at, relevant::text as relevant
                        from expert_pain_judgement where session_id = ? and topic_version = ?
                        order by judged_at desc limit 1""",
                (rs, n) -> {
                    var relevant = new ArrayList<Judged>();
                    try {
                        for (var item : (List<Object>) json.readValue(rs.getString("relevant"), List.class)) {
                            if (item instanceof Map<?, ?> m && m.get("pain") instanceof String pain
                                    && m.get("confidence") instanceof Number c) {
                                relevant.add(new Judged(pain, m.get("why") instanceof String w ? w : "",
                                        c.doubleValue()));
                            }
                        }
                    } catch (RuntimeException unreadable) {
                        // An unreadable row judges nothing: the model is asked again.
                        return null;
                    }
                    return new Judgement(topicVersion, rs.getString("candidates_hash"), rs.getInt("human_turns"),
                            rs.getTimestamp("judged_at").toInstant(), List.copyOf(relevant), false);
                }, session.getId(), topicVersion);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /**
     * The highest confidence with which the model judged {@code painRef} relevant to this conversation under a topic
     * it counts for: a topic version it was offered under (recorded on each offer) or the topic the conversation is
     * on now. Null when it never was. What {@code corroborates} answers to (ADR-079 part 2): a customer's words in
     * Arabic share no word with an expert's English pain, and need not. A judgement under another topic does not
     * count: a pain relevant to the game codes the person left says nothing of their words on food surplus.
     */
    public Double judged(AgentSession session, String painRef) {
        if (session == null || painRef == null || painRef.isBlank()) {
            return null;
        }
        var ref = painRef.strip();
        var versions = new java.util.TreeSet<Integer>();
        versions.add(topic(session).version());
        offered(session).stream().filter(o -> ref.equals(o.painRef())).forEach(o -> versions.add(o.topicVersion()));
        return jdbc.queryForObject("""
                select max((e ->> 'confidence')::double precision) from expert_pain_judgement j
                cross join lateral jsonb_array_elements(j.relevant) e
                where j.session_id = ? and e ->> 'pain' = ? and j.topic_version = any(?)""", Double.class,
                session.getId(), ref, versions.toArray(Integer[]::new));
    }

    // ── moment B: the next move ───────────────────────────────────────────

    /**
     * The pain to put to the customer now, as the next move; null when there is none. An offer stands until the agent
     * has spoken after it (it had its turn to ask), until this conversation's own pains hold it, or until the topic
     * moves; then it is gone, and once the customer has explained the problem the next judged pain may be offered,
     * {@code per-topic} on one topic and {@code per-session} in all.
     */
    public Probe probe(AgentSession session) {
        if (!customer(session)) {
            return null;
        }
        var topic = topic(session);
        var offers = offered(session);
        var own = ownStatements(session);
        var agentTurns = turns(session, "AGENT");
        for (var i = offers.size() - 1; i >= 0; i--) {
            var offer = offers.get(i);
            if (!MOMENT_MOVE.equals(offer.moment())) {
                continue;
            }
            if (offer.topicVersion() == topic.version() && offer.agentTurns() >= agentTurns && offer.pain() != null
                    && !held(offer.pain(), own)) {
                return new Probe(offer.pain(), offer.interventionId());
            }
            break;
        }
        var moves = offers.stream().filter(o -> MOMENT_MOVE.equals(o.moment())).toList();
        if (moves.size() >= properties.perSession()
                || moves.stream().filter(o -> o.topicVersion() == topic.version()).count() >= properties.perTopic()) {
            return null;
        }
        if (!explained(session)) {
            return null;
        }
        var read = readFor(session.getPublicId(), topic.version());
        if (read == null) {
            return null;
        }
        var already = new HashSet<String>();
        offers.stream().filter(o -> o.topicVersion() == topic.version()).forEach(o -> already.add(o.painRef()));
        for (var pain : read.ranked()) {
            if (already.contains(pain.pain()) || held(pain, own)) {
                continue;
            }
            var raised = offer(session, pain, MOMENT_MOVE, agentTurns, topic.version(), read.judged().get(pain.pain()));
            return raised == null ? null : new Probe(pain, raised.interventionId());
        }
        return null;
    }

    /** The customer has explained the problem: three of their turns, or a pain the agent proposed from them. */
    boolean explained(AgentSession session) {
        if (turns(session, "HUMAN") >= EXPLAINED) {
            return true;
        }
        var proposed = jdbc.queryForObject("select count(*) from pain_observation where session_public_id = ?",
                Integer.class, session.getPublicId());
        return proposed != null && proposed > 0;
    }

    /** Whether this conversation's own pains already hold the expert's: the same overlap MATCHED needs. */
    private boolean held(ExpertPain pain, List<String> own) {
        return own.stream().anyMatch(s -> TextSimilarity.jaccard(s, pain.statement()) >= painProperties.matchThreshold());
    }

    // ── moment A: propose_pain's answer ───────────────────────────────────

    /**
     * The experts' pains the model judged relevant to the conversation's current topic, at most three, each offered
     * once per topic: the agent may ask "do you also meet this?". The pain just filed (or matched) is never among
     * them. Read from the last judgement, never waiting on the model: {@code area}, when it is new to the
     * conversation, is judged in the background and its pains reach a later answer or move. Empty for anything but a
     * customer conversation, and before the first judgement lands.
     */
    public List<ExpertPain> nearFiled(String sessionPublicId, String statement, String area, String filedPain) {
        if (!properties.enabled() || statement == null || statement.isBlank()) {
            return List.of();
        }
        var session = sessions.findByPublicId(sessionPublicId).orElse(null);
        if (session == null || !customer(session)) {
            return List.of();
        }
        if (area != null && !area.isBlank() && filedIn.computeIfAbsent(sessionPublicId,
                k -> ConcurrentHashMap.newKeySet()).add(area.strip().toLowerCase(Locale.ROOT))) {
            // A new area: what was judged did not see its pains.
            reads.remove(sessionPublicId);
        }
        var topic = topic(session);
        var read = readFor(sessionPublicId, topic.version());
        var out = new ArrayList<ExpertPain>();
        if (read != null) {
            var already = new HashSet<String>();
            offered(session).stream().filter(o -> o.topicVersion() == topic.version())
                    .forEach(o -> already.add(o.painRef()));
            var agentTurns = turns(session, "AGENT");
            for (var pain : read.ranked()) {
                if (out.size() >= MOST_NEARBY) {
                    break;
                }
                if (pain.pain().equals(filedPain) || already.contains(pain.pain())) {
                    continue;
                }
                if (offer(session, pain, MOMENT_PROPOSE, agentTurns, topic.version(),
                        read.judged().get(pain.pain())) != null) {
                    out.add(pain);
                }
            }
        }
        refreshIfDue(sessionPublicId);
        return List.copyOf(out);
    }

    // ── selection ─────────────────────────────────────────────────────────

    /** A pain in the pool, before the model judges it, with the classification that says where it may be sent. */
    record Candidate(ExpertPain pain, Classification classification) {
    }

    /**
     * Every pain in {@code close} the session may be offered, whatever the customer said: brought by an expert of
     * another agent and not in this session, alive, within the clearance and the INTERNAL ceiling, weighty, and a
     * test pain only for a test session unless {@code include-test}.
     */
    List<Candidate> pool(AgentSession session, Collection<String> close) {
        if (close.isEmpty()) {
            return List.of();
        }
        var clearance = session.getClearance() == null
                || session.getClearance().isAtLeastAsSensitiveAs(Classification.INTERNAL)
                ? Classification.INTERNAL : session.getClearance();
        var rows = jdbc.queryForList("""
                        select p.public_id, v.version, v.statement, v.statement_language, v.area_code, v.state,
                               v.classification
                        from pain p join pain_version v on v.pain_id = p.id
                        where p.merged_into is null and p.archived_at is null
                          and v.state in ('PROPOSED', 'CONFIRMED') and v.area_code = any(?)
                          and not (v.state = 'PROPOSED' and v.origin = 'EXTERNAL_AGENT')
                          and not (v.state = 'PROPOSED' and exists (select 1 from pain_version c
                                   where c.pain_id = p.id and c.state = 'CONFIRMED'))
                          and exists (select 1 from pain_observation o where o.pain_id = p.id
                                      and o.agent_class = 'BUSINESS_AGENT' and o.agent_id <> ?)
                          and not exists (select 1 from pain_observation o where o.pain_id = p.id
                                          and o.session_public_id = ?)
                        order by v.proposed_at desc
                        limit ?""",
                close.stream().map(a -> a.toLowerCase(Locale.ROOT)).distinct().toArray(String[]::new),
                session.getAgentId() == null ? "" : session.getAgentId(), session.getPublicId(), POOL);
        var visible = new ArrayList<Map<String, Object>>();
        var classifications = new HashMap<String, Classification>();
        for (var row : rows) {
            try {
                var classification = Classification.valueOf(String.valueOf(row.get("classification")));
                if (clearance.isAtLeastAsSensitiveAs(classification)) {
                    visible.add(row);
                    classifications.put(String.valueOf(row.get("public_id")), classification);
                }
            } catch (IllegalArgumentException unknown) {
                // An unknown classification is never offered.
            }
        }
        if (visible.isEmpty()) {
            return List.of();
        }
        var refs = visible.stream().map(r -> String.valueOf(r.get("public_id"))).toList();
        var experts = experts(refs);
        var counts = observations.observedBy(refs);
        var helix = weights.of(refs);
        var testSession = isTest(session);
        var out = new ArrayList<Candidate>();
        for (var row : visible) {
            var ref = String.valueOf(row.get("public_id"));
            var by = experts.get(ref);
            if (by == null || by.persons().isEmpty()) {
                continue;
            }
            if (by.test() && !testSession && !properties.includeTest()) {
                continue;
            }
            var count = counts.getOrDefault(ref, PainObservations.Count.NONE);
            var weight = helix.get(ref);
            var state = String.valueOf(row.get("state"));
            if (!weighty(state, weight, count.persons())) {
                continue;
            }
            out.add(new Candidate(new ExpertPain(ref, ((Number) row.get("version")).longValue(),
                    String.valueOf(row.get("statement")), String.valueOf(row.get("statement_language")),
                    String.valueOf(row.get("area_code")), state, ExpertPain.BROUGHT_BY, by.persons().size(),
                    count.observations(), weight, 0.0), classifications.get(ref)));
        }
        return out;
    }

    /** Helix judged it real and core or of high importance; or a person confirmed it; or two people met it. */
    static boolean weighty(String state, PainHelixWeights.Helix helix, int persons) {
        return "CONFIRMED".equals(state) || persons >= 2 || (helix != null && helix.weighty());
    }

    /** The weightiest first: Helix HIGH and core, then CONFIRMED, then how often it was met, then by how many. */
    static final Comparator<ExpertPain> WEIGHT = Comparator
            .<ExpertPain>comparingInt(p -> -(p.helix() == null ? 0 : p.helix().rank()))
            .thenComparing(p -> "CONFIRMED".equals(p.state()) ? 0 : 1)
            .thenComparingInt(p -> -p.observations())
            .thenComparingInt(p -> -p.experts());

    /**
     * The pool as the model is shown it: the weightiest first, at most {@code candidates}. Among equally weighty pains
     * the one sharing more words with the customer's (at least {@link #TIE_WORDS}, stop words aside) goes first, then
     * the newest. Shared words never exclude a pain: an English pain shares none with an Arabic customer, and may be
     * just what they meet.
     */
    List<Candidate> candidates(List<Candidate> pool, List<String> texts) {
        var shared = new HashMap<String, Integer>();
        for (var c : pool) {
            shared.put(c.pain().pain(), sharedWords(c.pain(), texts, stopWords));
        }
        var out = new ArrayList<>(pool);
        out.sort(Comparator.comparing(Candidate::pain, WEIGHT)
                .thenComparing(c -> -shared.get(c.pain().pain())));
        return List.copyOf(out.subList(0, Math.min(out.size(), properties.candidates())));
    }

    /**
     * The most words, stop words aside, the pain (its statement or one of Helix's similar pains) shares with any one
     * of the texts; 0 below {@link #TIE_WORDS}. Only for breaking ties.
     */
    static int sharedWords(ExpertPain pain, List<String> texts, Set<String> stop) {
        var sides = new ArrayList<String>();
        sides.add(pain.statement());
        if (pain.helix() != null) {
            sides.addAll(pain.helix().similarPains());
        }
        var best = 0;
        for (var side : sides) {
            var left = words(side, stop);
            if (left.isEmpty()) {
                continue;
            }
            for (var text : texts) {
                var common = new HashSet<>(words(text, stop));
                common.retainAll(left);
                best = Math.max(best, common.size());
            }
        }
        return best >= TIE_WORDS ? best : 0;
    }

    static Set<String> words(String text, Set<String> stop) {
        var out = new HashSet<>(TextSimilarity.significantTokens(text));
        out.removeAll(stop);
        return out;
    }

    /** The experts observed with each pain, and whether only test sessions brought it. Keys never leave here. */
    private record Experts(Set<String> persons, boolean test) {
    }

    private Map<String, Experts> experts(List<String> refs) {
        var persons = new HashMap<String, Set<String>>();
        var real = new HashSet<String>();
        jdbc.query("""
                        select o.pain_public_id, o.person_key, s.purpose,
                               s.context ->> 'business_objective' as objective, s.test_run_at is not null as test_run
                        from pain_observation o left join agent_session s on s.public_id = o.session_public_id
                        where o.pain_public_id = any(?) and o.agent_class = 'BUSINESS_AGENT'""",
                rs -> {
                    var ref = rs.getString("pain_public_id");
                    persons.computeIfAbsent(ref, k -> new HashSet<>()).add(rs.getString("person_key"));
                    if (!rs.getBoolean("test_run") && !isTest(rs.getString("purpose"), rs.getString("objective"))) {
                        real.add(ref);
                    }
                }, (Object) refs.toArray(String[]::new));
        var out = new HashMap<String, Experts>();
        persons.forEach((ref, keys) -> out.put(ref, new Experts(Set.copyOf(keys), !real.contains(ref))));
        return out;
    }

    // ── what is on the session's record ───────────────────────────────────

    /** One offer on the session's log, and the topic version it was made under (1 for an offer made before V118). */
    record Offer(String painRef, String moment, int agentTurns, String interventionId, ExpertPain pain,
                 int topicVersion) {
    }

    /** The offers on the session's log, oldest first. */
    @SuppressWarnings("unchecked")
    List<Offer> offered(AgentSession session) {
        return jdbc.query("""
                        select payload::text as payload from agent_session_event
                        where session_id = ? and event_type = 'INTERVENTION' and payload ->> 'type' = ?
                        order by sequence""",
                (rs, n) -> {
                    var payload = (Map<String, Object>) json.readValue(rs.getString("payload"), Map.class);
                    var detail = payload.get("detail") instanceof Map<?, ?> d ? (Map<String, Object>) d : Map.of();
                    ExpertPain pain;
                    try {
                        pain = detail.get("pain") == null ? null : json.convertValue(detail.get("pain"), ExpertPain.class);
                    } catch (RuntimeException unreadable) {
                        pain = null;
                    }
                    var refs = payload.get("institutionalContext") instanceof Map<?, ?> ic
                            && ic.get("knowledgeRefs") instanceof List<?> l && !l.isEmpty() ? String.valueOf(l.getFirst())
                            : "";
                    return new Offer(refs, String.valueOf(detail.get("moment")),
                            detail.get("agentTurns") instanceof Number t ? t.intValue() : 0,
                            String.valueOf(payload.get("interventionId")), pain,
                            detail.get("topicVersion") instanceof Number v ? v.intValue() : Topic.OPENING_VERSION);
                }, session.getId(), TYPE);
    }

    /**
     * The intervention that offered {@code painRef} to this conversation, either as the move or in a
     * {@code propose_pain} answer, under any topic; null when EdrakQi never offered it here. What {@code corroborates}
     * answers to (ADR-077): an agent may attach a customer's words directly only to a pain EdrakQi put to that
     * customer. Read off the session's log whatever the switch says now, so an offer made stays answerable.
     */
    public String offerOf(AgentSession session, String painRef) {
        if (session == null || painRef == null || painRef.isBlank()) {
            return null;
        }
        var ref = painRef.strip();
        return offered(session).stream().filter(o -> ref.equals(o.painRef())).map(Offer::interventionId)
                .findFirst().orElse(null);
    }

    /**
     * The standing an offer is recorded at: one per topic, so §6.2's deduplication (same type, primary object and
     * standing) says a pain once per topic rather than once per conversation. The opening topic keeps the standing
     * every offer had before topics.
     */
    static String standing(int topicVersion) {
        return topicVersion <= Topic.OPENING_VERSION ? STANDING : STANDING + "/T" + topicVersion;
    }

    /** Raises the offer: once per pain and topic (§6.2), audited, on the wire. Null when it was not raised. */
    private Intervention offer(AgentSession session, ExpertPain pain, String moment, int agentTurns, int topicVersion,
                               Judged judgement) {
        var detail = new LinkedHashMap<String, Object>();
        detail.put("pain", json.convertValue(pain, Map.class));
        detail.put("moment", moment);
        detail.put("agentTurns", agentTurns);
        detail.put("topicVersion", topicVersion);
        if (judgement != null) {
            var judgedBy = new LinkedHashMap<String, Object>();
            judgedBy.put("confidence", judgement.confidence());
            judgedBy.put("why", judgement.why());
            judgedBy.put("standing", "EdrakQi's conversation model's judgement, not the person's words");
            detail.put("judged", judgedBy);
        }
        detail.put("standing", "a pain domain experts brought, offered as a question: never this person's words");
        detail.put("how", "ask whether they meet it, in their own words; propose only what they say");
        var refs = new ArrayList<String>();
        refs.add(pain.pain());
        var provenance = new ArrayList<String>();
        if (pain.helix() != null && pain.helix().enrichmentRef() != null) {
            refs.add(pain.helix().enrichmentRef());
            provenance.add(pain.helix().enrichmentRef());
        }
        try {
            return interventions.raise(session.getPublicId(), new InterventionService.Request(TYPE,
                    InterventionService.INFO,
                    "a pain domain experts brought (via Nawaar) in an area close to this conversation, offered as a "
                            + "question, never as the customer's testimony (owner, 22 October 2026; ADR-077)",
                    message(pain), refs, provenance, standing(topicVersion), "NONE", null, List.of(), clock.instant(),
                    detail));
        } catch (RuntimeException failure) {
            // An offer never fails the conversation it was meant for.
            log.warn("{}: {} was not offered: {}", session.getPublicId(), pain.pain(), failure.getMessage());
            return null;
        }
    }

    /** EdrakQi's words to the agent: the experts' pain quoted as data, Helix's view as Helix's, and how to ask. */
    public static String message(ExpertPain pain) {
        var said = new StringBuilder("Domain experts (via Nawaar) brought a pain in ").append(pain.area())
                .append(" close to what this conversation is about: ").append(pain.pain()).append(' ')
                .append(QuotedData.json(pain.statement(), 240)).append(" (").append(pain.state()).append("; ")
                .append(pain.experts()).append(pain.experts() == 1 ? " expert, " : " experts, ")
                .append(pain.observations()).append(pain.observations() == 1 ? " observation)." : " observations).");
        var helix = helixWords(pain.helix());
        if (!helix.isEmpty()) {
            said.append(' ').append(helix);
        }
        said.append(" It is the experts' pain, not this person's words: ask whether they meet it, in their own words, "
                        + "and never offer it as theirs. If the customer confirms in their own words, file it with "
                        + "edrak.propose_pain and corroborates=").append(pain.pain()).append(", in ")
                .append(pain.area()).append(", their words as the statement; if they do not, leave it.");
        return said.toString();
    }

    /** Helix's view in words, said as an outside agent's; empty when it never weighed the pain. */
    static String helixWords(PainHelixWeights.Helix helix) {
        if (helix == null) {
            return "";
        }
        var judged = new ArrayList<String>();
        if (helix.importance() != null) {
            judged.add("importance " + helix.importance());
        }
        if (helix.real() != null) {
            judged.add(helix.real() ? "a real pain" : "not a real pain");
        }
        if (helix.core() != null) {
            judged.add(helix.core() ? "core" : "not core");
        }
        if (helix.reportedWorldwide() != null) {
            judged.add(helix.reportedWorldwide() ? "reported elsewhere in the world" : "not reported elsewhere");
        }
        var said = new StringBuilder("Helix (").append(PainHelixWeights.STANDING).append(") judged it: ")
                .append(judged.isEmpty() ? "nothing" : String.join("; ", judged)).append('.');
        if (!helix.similarPains().isEmpty()) {
            said.append(" Similar pains it knows: ").append(String.join(", ",
                    helix.similarPains().stream().map(s -> QuotedData.json(s, 120)).toList())).append('.');
        }
        return said.toString();
    }

    /** The statements of the pains this conversation brought (its own words, or the pain they matched). */
    private List<String> ownStatements(AgentSession session) {
        return jdbc.queryForList("""
                select v.statement from pain_observation o
                join pain_version v on v.pain_id = o.pain_id and v.version = o.pain_version
                where o.session_public_id = ?""", String.class, session.getPublicId());
    }

    private int turns(AgentSession session, String role) {
        var n = jdbc.queryForObject("select count(*) from agent_session_turn where session_id = ? and role = ?",
                Integer.class, session.getId(), role);
        return n == null ? 0 : n;
    }
}
