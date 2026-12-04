package com.isc.edrak.session.expertpain;

import com.isc.edrak.common.Classification;
import com.isc.edrak.semantic.EmbeddingModel;
import com.isc.edrak.semantic.EmbeddingProvider;
import com.isc.edrak.semantic.ProjectionCeiling;
import com.isc.edrak.session.AgentSession;
import com.isc.edrak.session.AgentSessionOpened;
import com.isc.edrak.session.AgentSessionRepository;
import com.isc.edrak.session.topic.ConversationTopicShifted;
import com.isc.edrak.session.topic.ConversationTopics;
import com.isc.edrak.session.topic.Topic;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Clock;
import java.time.Duration;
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
import java.util.concurrent.RejectedExecutionException;

/**
 * The areas close to what a conversation is about (ADR-077). A customer's grocery shop losing WhatsApp orders is
 * opened in {@code merchant}, but the experts who know that pain best spoke in {@code fmcg-distribution}: the area an
 * agent declares at open is where the conversation is filed, not everywhere its problem lives.
 *
 * <p>So an area is close when it is in the session's {@code domainScope}, or when its description — its name, what
 * it covers, the names of a few experiences confirmed in it — is semantically close to what the conversation is about
 * now: {@link Topic#focusText()}, the topic's subject and the person's own words since it began (ADR-079 part 2). The
 * opening purpose is no longer read as the problem: SES-00000995 moved from game codes to food surplus, and its close
 * areas stayed on game codes. Cosine at or above {@code edrak.expert-pains.closeness}. Areas are embedded as
 * documents, the conversation's words as a query, and nothing else: Ruling M(c) stands, no pain is embedded.
 *
 * <p>Never on a sync's thread. The words are embedded after open, when the topic shifts
 * ({@link ConversationTopicShifted}), and when the person has said {@code rejudge-turns} (4) more things on the same
 * topic, on a thread of its own; a reader gets the declared areas at once and the semantic ones once they land. Kept
 * per (session, topic version): what was close to the old topic is never read as close to the new one. Held in
 * memory only: a restart works them out again on the next read. With no embedding model, the hashing placeholder
 * (lexical, one language: not a perception of meaning), a failure, or a ceiling that does not admit INTERNAL text to
 * the provider, the close areas are the declared ones.
 */
@Component
public class CloseAreas {

    /** ADR-106 stage 1: an agent whose conversation EdrakQi does not read. Null in a unit test: every one is read. */
    private com.isc.edrak.session.ConversationReading reading;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setReading(com.isc.edrak.session.ConversationReading reading) {
        this.reading = reading;
    }

    private static final Logger log = LoggerFactory.getLogger(CloseAreas.class);
    /** How often the areas' own descriptions are read again: they change by a person's confirmation, rarely. */
    private static final Duration AREAS_REFRESH = Duration.ofHours(1);
    /** A few experiences confirmed in an area say more of what it covers than its description alone. */
    private static final int EXPERIENCE_NAMES = 8;

    /**
     * What a conversation's words were last found close to: under which topic version, and after how many of the
     * person's turns on it.
     */
    record Closeness(String text, int topicVersion, int humanTurns, Map<String, Double> scores, Set<String> areas) {
    }

    /** The words read as what the conversation is about, and where they stand; the topic they were read from. */
    private record Focus(String text, int topicVersion, int humanTurns, Topic topic) {
    }

    private record AreaVector(String text, float[] vector) {
    }

    private final AgentSessionRepository sessions;
    private final JdbcTemplate jdbc;
    private final ObjectProvider<EmbeddingModel> model;
    private final ObjectProvider<ProjectionCeiling> ceiling;
    private final ExpertPainProperties properties;
    private final ConversationTopics topics;
    private final Clock clock;

    private final Map<String, Closeness> closeness = new ConcurrentHashMap<>();
    private final Set<String> working = ConcurrentHashMap.newKeySet();
    private final Map<String, AreaVector> areas = new ConcurrentHashMap<>();
    private volatile Instant areasReadAt = Instant.EPOCH;
    private final ExecutorService embedder = Executors.newSingleThreadExecutor(runnable -> {
        var thread = new Thread(runnable, "edrak-close-areas");
        thread.setDaemon(true);
        return thread;
    });

    public CloseAreas(AgentSessionRepository sessions, JdbcTemplate jdbc, ObjectProvider<EmbeddingModel> model,
                      ObjectProvider<ProjectionCeiling> ceiling, ExpertPainProperties properties,
                      ConversationTopics topics, Clock clock) {
        this.sessions = sessions;
        this.jdbc = jdbc;
        this.model = model;
        this.ceiling = ceiling;
        this.properties = properties;
        this.topics = topics;
        this.clock = clock;
    }

    @PreDestroy
    void stop() {
        embedder.shutdownNow();
    }

    /** A conversation opened: its words are embedded now, so the first move that needs them finds them. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOpened(AgentSessionOpened opened) {
        if (properties.enabled() && ExpertPains.CUSTOMERS.contains(opened.agentClass())
                && (reading == null || !reading.offForAgent(opened.agentId()))) {
            sessions.findByPublicId(opened.sessionPublicId()).ifPresent(this::refreshIfChanged);
        }
    }

    /**
     * The conversation moved to another topic: what was close to the old one no longer stands, and the new one's
     * areas are worked out off the thread that recorded the shift (it may be a sync's).
     */
    @EventListener
    public void onShifted(ConversationTopicShifted shifted) {
        if (!properties.enabled() || shifted.sessionPublicId() == null) {
            return;
        }
        try {
            embedder.submit(() -> {
                try {
                    sessions.findByPublicId(shifted.sessionPublicId())
                            .filter(s -> ExpertPains.CUSTOMERS.contains(s.getAgentClass()))
                            .ifPresent(this::refreshIfChanged);
                } catch (RuntimeException failure) {
                    log.warn("{}: the areas close to its new topic were not asked for: {}",
                            shifted.sessionPublicId(), failure.getMessage());
                }
            });
        } catch (RejectedExecutionException stopping) {
            // Shutting down: the next read works them out.
        }
    }

    /**
     * The areas close to the conversation as last worked out for its current topic: the declared ones at once, the
     * semantic ones once they land. Asks for them to be worked out again, off the caller's thread, when the topic
     * moved or the person has said enough more on it.
     */
    public Set<String> of(AgentSession session) {
        var focus = focus(session);
        var out = known(session, focus);
        refreshIfChanged(session, focus);
        return out;
    }

    /**
     * {@link #of} for a caller already off the sync's thread: when what is known is for an earlier topic, or the
     * person has said enough more, the semantic areas are worked out now, so a judgement made right after a shift
     * never reads the old topic's areas.
     */
    public Set<String> ofNow(AgentSession session) {
        var focus = focus(session);
        if (stale(closeness.get(session.getPublicId()), focus) && available()) {
            try {
                workOut(session, focus);
            } catch (RuntimeException failure) {
                log.warn("{}: the areas close to it were not worked out: {}", session.getPublicId(),
                        failure.getMessage());
            }
        }
        return known(session, focus);
    }

    /** The declared areas, and the semantic ones when they were worked out for this very topic. */
    private Set<String> known(AgentSession session, Focus focus) {
        var out = new LinkedHashSet<String>(declared(session));
        var known = closeness.get(session.getPublicId());
        if (known != null && known.topicVersion() == focus.topicVersion()) {
            out.addAll(known.areas());
        }
        return out;
    }

    private void refreshIfChanged(AgentSession session) {
        refreshIfChanged(session, focus(session));
    }

    /** Never worked out, worked out for another topic, or the person has said {@code rejudge-turns} more since. */
    private boolean stale(Closeness known, Focus focus) {
        if (focus.text().isBlank()) {
            return false;
        }
        return known == null || known.topicVersion() != focus.topicVersion()
                || focus.humanTurns() - known.humanTurns() >= properties.rejudgeTurns();
    }

    private void refreshIfChanged(AgentSession session, Focus focus) {
        if (!stale(closeness.get(session.getPublicId()), focus) || !available()) {
            return;
        }
        var id = session.getPublicId();
        if (!working.add(id)) {
            return;
        }
        try {
            embedder.submit(() -> {
                try {
                    workOut(session, focus(session));
                } catch (RuntimeException failure) {
                    log.warn("{}: the areas close to it were not worked out: {}", id, failure.getMessage());
                } finally {
                    working.remove(id);
                }
            });
        } catch (RejectedExecutionException stopping) {
            working.remove(id);
        }
    }

    /** Works the semantic closeness out now, on the caller's thread, and keeps it. Null when it cannot be. */
    Closeness workOut(AgentSession session) {
        return workOut(session, focus(session));
    }

    private Closeness workOut(AgentSession session, Focus focus) {
        var embed = model.getIfAvailable();
        if (focus.text().isBlank() || embed == null || !available()) {
            return null;
        }
        var text = embeddable(session, focus, embed);
        if (text.isBlank()) {
            return null;
        }
        refreshAreas(embed);
        var asked = embed.embedQuery(text);
        var scores = new LinkedHashMap<String, Double>();
        var close = new LinkedHashSet<String>();
        for (var area : areas.entrySet()) {
            var score = cosine(asked, area.getValue().vector());
            scores.put(area.getKey(), Math.round(score * 10_000d) / 10_000d);
            if (score >= properties.closeness()) {
                close.add(area.getKey());
            }
        }
        var out = new Closeness(text, focus.topicVersion(), focus.humanTurns(), Map.copyOf(scores),
                Set.copyOf(close));
        closeness.put(session.getPublicId(), out);
        // Which areas the topic came close to, and how close each was: without it, "no expert's pain offered" cannot
        // be told from "none near" (SES-00000995, 23 October 2026).
        log.info("{}: areas close to topic {} (floor {}): {}; scores {}", session.getPublicId(), focus.topicVersion(),
                properties.closeness(), close.isEmpty() ? "none" : close, top(scores));
        return out;
    }

    /**
     * The focus as it may leave for the embedder: built again from only the lines that pass the rule the relevance
     * judge applies to what it sends ({@code ExpertPains.ask}). A line carrying a confidentiality marker
     * ({@link ExpertPains#classificationOf}) counts as CONFIDENTIAL, and a line is dropped when its classification is
     * above the session's clearance, the conversation model's ceiling ({@code model-ceiling}) or what the embedding
     * ceiling admits to this provider. {@link Topic#focusText()} holds the person's turns verbatim: one said "off the
     * record" must not reach a managed embedder inside it.
     */
    String embeddable(AgentSession session, Focus focus, EmbeddingModel embed) {
        var clearance = session.getClearance() == null ? Classification.INTERNAL : session.getClearance();
        var limit = ceiling.getIfAvailable();
        java.util.function.Predicate<String> admitted = line -> {
            if (line == null || line.isBlank()) {
                return false;
            }
            var classification = ExpertPains.classificationOf(line);
            return clearance.isAtLeastAsSensitiveAs(classification)
                    && properties.modelCeiling().isAtLeastAsSensitiveAs(classification)
                    && (limit == null || limit.admits(embed.profile(), classification));
        };
        if (topics == null || focus.topic() == null) {
            // Without the topic (a unit test): the opening purpose, line by line.
            return String.join(". ", java.util.Arrays.stream(focus.text().split("\\. "))
                    .filter(admitted).toList());
        }
        return topics.focusText(session, focus.topic(), admitted);
    }

    /** The closest areas first, at most five, for the log. */
    private static String top(Map<String, Double> scores) {
        return scores.entrySet().stream().sorted(Map.Entry.<String, Double>comparingByValue().reversed()).limit(5)
                .map(e -> e.getKey() + "=" + e.getValue()).collect(java.util.stream.Collectors.joining(", "));
    }

    /** Whether a model that perceives meaning may be sent the session's words (INTERNAL, as recall queries are). */
    boolean available() {
        var embed = model.getIfAvailable();
        if (embed == null) {
            return false;
        }
        var profile = embed.profile();
        if (profile == null || profile.provider() == EmbeddingProvider.HASHING) {
            return false;
        }
        var limit = ceiling.getIfAvailable();
        return limit == null || limit.admits(profile, Classification.INTERNAL);
    }

    /** Each confirmed area's description embedded once, and again only when it changed. */
    private void refreshAreas(EmbeddingModel embed) {
        if (!areas.isEmpty() && areasReadAt.plus(AREAS_REFRESH).isAfter(clock.instant())) {
            return;
        }
        var limit = ceiling.getIfAvailable();
        var texts = new LinkedHashMap<String, String>();
        jdbc.query("""
                        select d.code, v.name, v.description, v.classification,
                               (select string_agg(n.name, '; ') from (
                                    select ev.name from experience_version ev
                                    where ev.state = 'CONFIRMED' and d.code = any(ev.domain_codes)
                                      and ev.classification in ('PUBLIC', 'INTERNAL')
                                    order by ev.validated_at desc nulls last limit ?) n) as experiences
                        from knowledge_domain d join knowledge_domain_version v on v.domain_id = d.id
                        where v.state = 'CONFIRMED'
                        order by d.code""",
                rs -> {
                    Classification classification;
                    try {
                        classification = Classification.valueOf(rs.getString("classification"));
                    } catch (IllegalArgumentException unknown) {
                        return;
                    }
                    if (limit != null && !limit.admits(embed.profile(), classification)) {
                        return;
                    }
                    texts.put(rs.getString("code"), areaText(rs.getString("name"), rs.getString("description"),
                            rs.getString("experiences")));
                }, EXPERIENCE_NAMES);
        var changed = new ArrayList<String>();
        texts.forEach((code, text) -> {
            var known = areas.get(code);
            if (known == null || !known.text().equals(text)) {
                changed.add(code);
            }
        });
        if (!changed.isEmpty()) {
            var vectors = embed.embedDocuments(changed.stream().map(texts::get).toList());
            for (var i = 0; i < changed.size(); i++) {
                areas.put(changed.get(i), new AreaVector(texts.get(changed.get(i)), vectors.get(i)));
            }
        }
        areas.keySet().retainAll(texts.keySet());
        areasReadAt = clock.instant();
    }

    static String areaText(String name, String description, String experiences) {
        var out = new StringBuilder(name == null ? "" : name.strip());
        if (description != null && !description.isBlank()) {
            out.append(". ").append(description.strip());
        }
        if (experiences != null && !experiences.isBlank()) {
            out.append(". Experiences here: ").append(experiences.strip());
        }
        return out.toString();
    }

    /**
     * What the conversation is about now ({@link Topic#focusText()}), its topic version, and how many of the person's
     * turns it has heard since the topic began. Without the topic (a unit test), the opening purpose.
     */
    private Focus focus(AgentSession session) {
        if (topics == null) {
            return new Focus(problemText(session), Topic.OPENING_VERSION, 0, null);
        }
        var topic = topics.current(session);
        return new Focus(topic.focusText(), topic.version(), humanTurns(jdbc, session, topic.since()), topic);
    }

    /** The person's own turns since {@code since}: what makes a topic's words grow. One indexed count. */
    static int humanTurns(JdbcTemplate jdbc, AgentSession session, long since) {
        var n = jdbc.queryForObject("""
                select count(*) from agent_session_turn
                 where session_id = ? and role = 'HUMAN' and composed_by is null and sequence >= ?""",
                Integer.class, session.getId(), (int) Math.min(since, Integer.MAX_VALUE));
        return n == null ? 0 : n;
    }

    /**
     * What the session opened on: its purpose, business objective and pain hypothesis. Read only where the topic
     * cannot be; everything else reads {@link Topic#focusText()} (ADR-079).
     */
    static String problemText(AgentSession session) {
        var parts = new ArrayList<String>();
        if (session.getPurpose() != null && !session.getPurpose().isBlank()) {
            parts.add(session.getPurpose().strip());
        }
        var context = session.getContext();
        if (context != null) {
            for (var key : List.of("business_objective", "current_pain_hypothesis")) {
                if (context.get(key) instanceof String s && !s.isBlank()) {
                    parts.add(s.strip());
                }
            }
        }
        return String.join(". ", parts);
    }

    private static List<String> declared(AgentSession session) {
        return session.getDomainScope() == null ? List.of() : session.getDomainScope().stream()
                .filter(a -> a != null && !a.isBlank()).toList();
    }

    static double cosine(float[] a, float[] b) {
        if (a == null || b == null || a.length != b.length || a.length == 0) {
            return 0.0;
        }
        double dot = 0;
        double left = 0;
        double right = 0;
        for (var i = 0; i < a.length; i++) {
            dot += (double) a[i] * b[i];
            left += (double) a[i] * a[i];
            right += (double) b[i] * b[i];
        }
        return left == 0 || right == 0 ? 0.0 : dot / (Math.sqrt(left) * Math.sqrt(right));
    }
}
