package com.isc.edrak.enrichment;

import com.isc.edrak.common.Classification;
import com.isc.edrak.directed.DirectedSessionRepository;
import com.isc.edrak.review.ExperienceFacets;
import com.isc.edrak.session.AgentClass;
import com.isc.edrak.session.AgentSession;
import com.isc.edrak.session.AgentSessionRepository;
import com.isc.edrak.session.nextmove.NextMoveGround;
import com.isc.edrak.session.topic.ConversationTopics;
import com.isc.edrak.session.topic.Topic;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What a conversation is about, as background enrichment reads it (ADR-053 amendment 3): which experiences EdrakQi
 * is pressing for missing facets in it, which experiences were matched in it, and — when there are none — its area,
 * the topic it is on now, and how often the person has spoken.
 *
 * <p><strong>The topic, not the opening purpose</strong> (ADR-079 part 4). In SES-00000995 the focus was built from
 * the purpose the session opened on (a game-codes app) for the whole conversation, long after the person had moved it
 * to surplus management. The focus now carries the current {@link Topic}: its subject is what a conversation is asked
 * about, and after a shift only what EdrakQi pressed for or matched, and what the agent recalled, since the shift is
 * in focus — the old topic's experiences were asked about under it. The purpose stays, as what the session opened on.
 *
 * <p>Read on the enrichment intake actor's thread, never a sync's. Nothing here sends what the person said: turns
 * are counted, and the topic's subject is a short phrase. The experiences are named by EdrakQi's own interventions on
 * the session's log ({@code ACQUISITION_REQUEST} standing {@code MISSING_FACETS v<n>}; {@code PREVIOUS_EXPERIENCE},
 * confirmed) and by what {@link NextMoveGround} already read of the agent's recalls; the missing facets by the
 * readiness the ground read, or else as the insistence named them — the first {@value #MOST_FACETS} in ECD-001's
 * order, so each ask is focused and the set changes, and is asked again, as they are filled.
 */
@Component
public class ConversationFocus {

    /** The most facets one FACETS request asks about. */
    static final int MOST_FACETS = 3;

    private static final Set<AgentClass> RELATIONSHIPS = Set.of(AgentClass.ENTERPRISE_AGENT,
            AgentClass.HUMAN_MEDIATED_AGENT, AgentClass.BUSINESS_AGENT);

    /** An experience EdrakQi presses for in the conversation, the version it named, and the facets still missing. */
    public record Pressed(String experienceRef, Long version, List<String> facets) {
    }

    /**
     * One conversation, as background enrichment reads it.
     *
     * @param purpose       the purpose the session opened on, which never changes; the opening topic's subject
     * @param pressed       experiences EdrakQi presses for missing facets here, each with facets still missing; after
     *                      a shift, only those pressed for since
     * @param matched       experiences matched in the conversation (EdrakQi's match, the agent's recalls); after a
     *                      shift, only those matched or recalled since
     * @param humanTurns    how many times the person has spoken; their words are not read
     * @param caused        background requests this conversation has already caused, over all its topics
     * @param topic         what the conversation is about now (ADR-079)
     * @param topicTurns    how many times the person has spoken on the current topic
     * @param causedInTopic background requests caused while on the current topic
     */
    public record Focus(String sessionRef, String areaCode, String purpose, Classification clearance,
                        List<Pressed> pressed, List<String> matched, int humanTurns, int caused, Topic topic,
                        int topicTurns, int causedInTopic) {

        /** Whether no experience is in focus: nothing pressed, nothing matched. */
        public boolean nothingInFocus() {
            return pressed.isEmpty() && matched.isEmpty();
        }

        /** The current topic's version: 1 until the conversation moves. */
        public int topicVersion() {
            return topic.version();
        }

        /** What the conversation is about now: the topic's subject (the purpose, until it moves). */
        public String subject() {
            return topic.subject();
        }

        /** The current topic's problem text: its subject, then the person's own words on it. Never sent to Helix. */
        public String focusText() {
            return topic.focusText();
        }

        /** Whether the conversation has moved off the topic it opened on. */
        public boolean moved() {
            return !topic.opening();
        }
    }

    private final AgentSessionRepository sessions;
    private final DirectedSessionRepository directed;
    private final ObjectProvider<NextMoveGround> ground;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final ObjectProvider<ConversationTopics> topics;

    public ConversationFocus(AgentSessionRepository sessions, DirectedSessionRepository directed,
                             ObjectProvider<NextMoveGround> ground, JdbcTemplate jdbc, ObjectMapper json,
                             ObjectProvider<ConversationTopics> topics) {
        this.sessions = sessions;
        this.directed = directed;
        this.ground = ground;
        this.jdbc = jdbc;
        this.json = json;
        this.topics = topics;
    }

    /**
     * The conversation, or null when it is not one background enrichment serves: unknown, not a relationship an
     * agent holds, a directed session (its suggestions are its pool's, BAIP-001 §13), the console's own, or closed.
     */
    public Focus read(String sessionRef) {
        var session = sessionRef == null ? null : sessions.findByPublicId(sessionRef.strip()).orElse(null);
        if (session == null || !RELATIONSHIPS.contains(session.getAgentClass()) || !session.getState().isOpen()) {
            return null;
        }
        var version = session.getAgentVersion();
        if (version != null && (version.startsWith("console/") || version.startsWith("conversation/"))) {
            return null;
        }
        if (directed.findBySessionPublicId(session.getPublicId()).isPresent()) {
            return null;
        }
        var topic = topicOf(session);
        // On the opening topic everything the conversation pressed for or matched is in focus, as it always was.
        var from = topic.opening() || topic.shiftedAt() == null ? Instant.EPOCH : topic.shiftedAt();
        var read = ground.getIfAvailable() == null ? null : ground.getIfAvailable().of(session.getPublicId());
        var pressed = pressed(session.getId(), read, from);
        var matched = new LinkedHashSet<String>(matched(session.getId(), from));
        if (read != null) {
            read.recalled().stream().filter(r -> r.at() == null || !r.at().isBefore(from))
                    .forEach(r -> matched.add(r.ref()));
        }
        pressed.forEach(p -> matched.remove(p.experienceRef()));
        var humans = jdbc.queryForObject("select count(*) from agent_session_turn where session_id = ? "
                + "and role = 'HUMAN'", Integer.class, session.getId());
        var onTopic = topic.opening() ? humans : jdbc.queryForObject("select count(*) from agent_session_turn "
                + "where session_id = ? and role = 'HUMAN' and composed_by is null and sequence >= ?", Integer.class,
                session.getId(), (int) Math.min(topic.since(), Integer.MAX_VALUE));
        var declared = session.getDomainScope() == null || session.getDomainScope().isEmpty() ? null
                : session.getDomainScope().getFirst();
        // Not an area EdrakQi told the conversation does not cover it: the one that does, or none.
        var area = com.isc.edrak.session.area.AreaMisfits.areaToAskIn(jdbc, session.getPublicId(), declared);
        return new Focus(session.getPublicId(), area, session.getPurpose(), session.getClearance(), pressed,
                List.copyOf(matched), humans == null ? 0 : humans, caused(session.getPublicId()), topic,
                onTopic == null ? 0 : onTopic, causedIn(session.getPublicId(), topic));
    }

    /** The conversation's current topic; its opening one when topics are not followed here. */
    private Topic topicOf(AgentSession session) {
        var follower = topics == null ? null : topics.getIfAvailable();
        var topic = follower == null ? null : follower.current(session);
        if (topic != null) {
            return topic;
        }
        var purpose = session.getPurpose() == null || session.getPurpose().isBlank() ? null
                : session.getPurpose().strip();
        return new Topic(purpose, purpose, 0, Topic.OPENING_VERSION, null, Topic.Reason.OPENING, null);
    }

    /** Background requests the conversation has caused (the first asks, not a restart's retries). */
    public int caused(String sessionRef) {
        var n = jdbc.queryForObject("select count(*) from enrichment_request where trigger = 'AUTOMATIC' "
                + "and retry_of is null and input ->> 'sessionRef' = ?", Integer.class, sessionRef);
        return n == null ? 0 : n;
    }

    /** Background requests the conversation caused while on {@code topic} (the first asks, not retries). */
    public int causedIn(String sessionRef, Topic topic) {
        var args = new ArrayList<Object>();
        args.add(sessionRef);
        args.addAll(TopicAsks.args(topic));
        var n = jdbc.queryForObject("select count(*) from enrichment_request r where r.trigger = 'AUTOMATIC' "
                + "and r.retry_of is null and r.input ->> 'sessionRef' = ? and " + TopicAsks.condition("r"),
                Integer.class, args.toArray());
        return n == null ? 0 : n;
    }

    /**
     * When the background requests of the last window were asked, as the hourly share counts them after a restart:
     * neither those refused above the ceiling nor those past the limit.
     */
    public List<Instant> backgroundSince(Instant since, String limitReached) {
        return jdbc.query("select requested_at from enrichment_request where trigger = 'AUTOMATIC' "
                        + "and requested_at >= ? and status <> 'REFUSED' and (failure is null or failure <> ?) "
                        + "and input ->> 'sessionRef' is not null",
                (rs, n) -> rs.getTimestamp(1).toInstant(), Timestamp.from(since), limitReached);
    }

    /**
     * The experiences EdrakQi insisted on here since {@code from}, the latest insistence of each winning; their
     * missing facets as the ground last read the readiness (current), else as the insistence named them. Only facets
     * ISC defines are kept, at most {@value #MOST_FACETS}, sorted: the set is the request's once-key.
     */
    @SuppressWarnings("unchecked")
    private List<Pressed> pressed(java.util.UUID sessionId, NextMoveGround.Ground read, Instant from) {
        var latest = new LinkedHashMap<String, Pressed>();
        jdbc.query("""
                        select payload::text from agent_session_event
                        where session_id = ? and event_type = 'INTERVENTION' and payload ->> 'type' = 'ACQUISITION_REQUEST'
                          and payload -> 'institutionalContext' ->> 'standing' like 'MISSING_FACETS%'
                          and created_at >= ?
                        order by sequence""",
                (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
                    Map<String, Object> payload;
                    try {
                        payload = (Map<String, Object>) json.readValue(rs.getString(1), Map.class);
                    } catch (RuntimeException unreadable) {
                        return;
                    }
                    var detail = payload.get("detail") instanceof Map<?, ?> d ? (Map<String, Object>) d : Map.of();
                    var ref = detail.get("experienceRef") instanceof String s ? s : null;
                    if (ref == null) {
                        return;
                    }
                    var version = detail.get("experienceVersion") instanceof Number n ? n.longValue() : null;
                    var codes = new ArrayList<String>();
                    if (detail.get("missing") instanceof List<?> missing) {
                        for (var m : missing) {
                            if (m instanceof Map<?, ?> facet && facet.get("code") instanceof String code) {
                                codes.add(code);
                            }
                        }
                    }
                    latest.remove(ref);
                    latest.put(ref, new Pressed(ref, version, codes));
                }, sessionId, Timestamp.from(from));
        var out = new ArrayList<Pressed>();
        for (var p : latest.values()) {
            var codes = read != null && read.facets().containsKey(p.experienceRef())
                    ? read.facets().get(p.experienceRef()).stream().map(NextMoveGround.Facet::code).toList()
                    : p.facets();
            // The first few in ECD-001's order: a focused question, and the next ones once these are filled.
            var known = ExperienceFacets.ALL.stream().map(ExperienceFacets.Facet::code).filter(codes::contains)
                    .limit(MOST_FACETS).sorted().toList();
            if (!known.isEmpty()) {
                out.add(new Pressed(p.experienceRef(), p.version(), known));
            }
        }
        return List.copyOf(out);
    }

    /**
     * EdrakQi's own matches here since {@code from}: confirmed experiences its PREVIOUS_EXPERIENCE interventions
     * named, newest first.
     */
    private List<String> matched(java.util.UUID sessionId, Instant from) {
        return jdbc.queryForList("""
                        select payload -> 'institutionalContext' -> 'knowledgeRefs' ->> 0 from agent_session_event
                        where session_id = ? and event_type = 'INTERVENTION' and payload ->> 'type' = 'PREVIOUS_EXPERIENCE'
                          and payload -> 'institutionalContext' ->> 'standing' = 'CONFIRMED' and created_at >= ?
                        order by sequence desc""", String.class, sessionId, Timestamp.from(from)).stream()
                .filter(r -> r != null && r.startsWith("EXP-")).distinct().toList();
    }
}
