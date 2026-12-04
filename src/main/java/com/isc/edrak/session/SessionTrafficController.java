package com.isc.edrak.session;

import com.isc.edrak.security.CallerIdentityResolver;
import com.isc.edrak.session.delivery.EdrakEvent;
import com.isc.edrak.session.delivery.ObserverSink;
import com.isc.edrak.session.delivery.SessionWatch;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Following a conversation between EdrakQi and an enterprise agent, live.
 *
 * <p>The console's agent-conversation watch reads the older
 * console-held conversations. This reads the MCP sessions, which is where
 * Labeeb actually lives, and it differs from that surface in three ways that
 * were all faults found on 4 October 2026 rather than features imagined.
 *
 * <p><strong>Every event type, not one.</strong> The console's existing page
 * kept only {@code INTERVENTION} events carrying a {@code payload.message};
 * on staging that discarded 24,173 context updates, 11,637 governance actions,
 * 1,268 external notices and 657 control events. A validator reading that page
 * saw about a twentieth of what EdrakQi had said and had no way to know it.
 *
 * <p><strong>No cap.</strong> The same page merged two lists and sliced the
 * result to 150, newest first, with no pagination — the shape of fault that
 * had already hidden an experience from its own review queue a day earlier.
 * The server never capped anything; the browser did.
 *
 * <p><strong>What is missing is stated, not implied.</strong> Of the thirty-one
 * tools EdrakQi publishes, eighteen cannot name a conversation at all, and no
 * table anywhere holds the arguments or the results of any tool call. A page
 * that renders the record as "the conversation" is therefore telling a
 * validator something untrue by omission, so each conversation carries a
 * reckoning of what it does and does not contain. That is also why this is
 * live: what was never written down can only be seen as it happens.
 *
 * <p>Reading only, and that is structural — there is no write verb here and
 * there is not going to be one. A word typed into an agent's conversation would
 * be a word put in the agent's mouth, and the transcript is evidence an
 * experience may one day rest on. Every read crosses a principal boundary and
 * is recorded as such (ADR-049); a read that cannot be recorded is not served.
 *
 * <p>Served at {@code /api/v1/traffic}. It began in the console, under the
 * console's prefix, but the sessions it reads are the core's and any console
 * may follow them, so the neutral route is canonical. The console's route stays
 * as an alias on the same handler, under the same rule.
 */
@RestController
@RequestMapping({"/api/v1/traffic", "/api/v1/console/traffic"})
public class SessionTrafficController {

    /**
     * Half an hour, matching the agent's own stream. The browser reconnects
     * with the last sequence it saw and the replay makes that exactly-once.
     */
    private static final long WATCH_TIMEOUT_MS = 30L * 60L * 1000L;

    /**
     * How recently a conversation must have moved to read as happening now.
     *
     * <p>Ten minutes, because the question a validator is asking is "is this
     * being spoken in while I watch" and a conversation is not a heartbeat: on
     * 4 October a turn arrived at 17:21 into a session opened on 1 October and
     * silent for three days, and that session was the live one.
     */
    private static final java.time.Duration ACTIVE_WITHIN = java.time.Duration.ofMinutes(10);

    private final AgentSessionService sessions;
    private final SessionWatch watch;
    private final com.isc.edrak.session.AgentSessionTurnRepository turns;
    private final java.time.Clock clock;
    private final CallerIdentityResolver callerResolver;
    /**
     * Read directly, and optional: the wire is a separate concern that may be
     * switched off, and a conversation must still render when it is. Absent, the
     * count is zero and the page says what it said before — that the calls are
     * not here — which is then true again.
     */
    private final org.springframework.beans.factory.ObjectProvider<org.springframework.jdbc.core.JdbcTemplate> jdbc;

    public SessionTrafficController(AgentSessionService sessions, SessionWatch watch,
                                    com.isc.edrak.session.AgentSessionTurnRepository turns,
                                    java.time.Clock clock, CallerIdentityResolver callerResolver,
                                    org.springframework.beans.factory.ObjectProvider<org.springframework.jdbc.core.JdbcTemplate> jdbc) {
        this.sessions = sessions;
        this.watch = watch;
        this.turns = turns;
        this.clock = clock;
        this.callerResolver = callerResolver;
        this.jdbc = jdbc;
    }

    /** How many tool calls the wire holds for this conversation. */
    private long toolCallsOn(String publicId) {
        var template = jdbc.getIfAvailable();
        if (template == null) {
            return 0L;
        }
        try {
            var n = template.queryForObject(
                    "select count(*) from mcp_exchange where session_public_id = ?", Long.class, publicId);
            return n == null ? 0L : n;
        } catch (org.springframework.dao.DataAccessException wireUnavailable) {
            // A conversation renders without its wire count. The page is about
            // the conversation; the count is an extra it can do without.
            return 0L;
        }
    }

    /** Every conversation, newest activity first, without the words. */
    @GetMapping
    public List<Line> all() {
        var caller = callerResolver.current();
        var spoke = whoSpokeInEach();
        var now = clock.instant();
        return sessions.list(caller).stream()
                .map(s -> Line.of(s, watch.readers(s.getPublicId()),
                        spoke.getOrDefault(s.getId(), Who.NOBODY), now))
                .toList();
    }

    /** Functions and last-spoken per session, in one query for the whole list. */
    private Map<java.util.UUID, Who> whoSpokeInEach() {
        var out = new java.util.LinkedHashMap<java.util.UUID, Who>();
        for (var row : turns.whoSpokeInEach()) {
            var sessionId = (java.util.UUID) row[0];
            var function = row[1] == null ? null : String.valueOf(row[1]).trim();
            var at = (Instant) row[2];
            out.merge(sessionId, Who.of(function, at), Who::and);
        }
        return out;
    }

    /**
     * The functions that have spoken in a conversation, and when last.
     *
     * <p>A blank function is left out rather than shown as an empty name: 125
     * of 700 turns on staging carry none, which is every turn an agent spoke
     * for itself — the function is required of a human speaker and not of an
     * agent.
     */
    record Who(List<String> functions, Instant lastSpokeAt) {

        static final Who NOBODY = new Who(List.of(), null);

        static Who of(String function, Instant at) {
            return new Who(function == null || function.isBlank() || "UNKNOWN".equals(function)
                    ? List.of() : List.of(function), at);
        }

        Who and(Who other) {
            var both = new java.util.LinkedHashSet<String>(functions);
            both.addAll(other.functions);
            var latest = lastSpokeAt == null ? other.lastSpokeAt
                    : other.lastSpokeAt == null ? lastSpokeAt
                    : (other.lastSpokeAt.isAfter(lastSpokeAt) ? other.lastSpokeAt : lastSpokeAt);
            return new Who(List.copyOf(both), latest);
        }
    }

    /** One conversation: what was said, everything EdrakQi pushed, and what is not here. */
    @GetMapping("/{publicId}")
    public Conversation one(@PathVariable String publicId) {
        var caller = callerResolver.current();
        var session = sessions.get(publicId, caller);
        var said = sessions.turns(publicId, caller);
        var pushed = sessions.events(publicId, 0, caller);
        return new Conversation(Line.of(session, watch.readers(publicId),
                        whoSpokeInEach().getOrDefault(session.getId(), Who.NOBODY), clock.instant()),
                said.stream().map(Said::of).toList(),
                pushed.stream().map(Pushed::of).toList(),
                Reckoning.of(said, pushed, toolCallsOn(publicId)));
    }

    /**
     * The same conversation from here on, as it happens.
     *
     * <p>Replays from {@code after} out of the record and then streams, so a
     * reconnect misses nothing and repeats nothing. Turns arrive as
     * {@code edrak_turn_observed} and pushed events as
     * {@code edrak_event_observed}; the two are named apart because they are
     * different acts by different parties, and a surface for verification must
     * not blur which is which.
     */
    @GetMapping(value = "/{publicId}/watch", produces = "text/event-stream")
    public SseEmitter follow(@PathVariable String publicId, @RequestParam(defaultValue = "0") long after) {
        var caller = callerResolver.current();
        // Authorises and audits the cross-principal read before anything opens.
        var session = sessions.get(publicId, caller);
        var emitter = new SseEmitter(WATCH_TIMEOUT_MS);
        var sink = watch.open(session.getPublicId(), emitter);
        Runnable close = () -> watch.close(session.getPublicId(), sink);
        emitter.onCompletion(close);
        emitter.onTimeout(close);
        emitter.onError(e -> close.run());
        // Replay from the record first, then let the live flush carry on. The
        // agent's stream calls acknowledgedForReplay at this point; this must
        // not, and does not: replaying to a reader settles nothing for the
        // agent, whose pending set is none of a watcher's business.
        // As the live feed has it: an EDRAKQI_TURN as the agent was sent it (TurnPayloads).
        for (var event : sessions.events(publicId, after, caller)) {
            if (!sink.send(EdrakEvent.of(session.getPublicId(), event, session.getProtocolVersion()))) {
                return emitter;
            }
        }
        return emitter;
    }

    /**
     * One conversation, whole: what was said, what EdrakQi pushed, and an
     * honest account of what the record does not hold.
     */
    public record Conversation(Line session, List<Said> said, List<Pushed> pushed, Reckoning reckoning) {
    }

    /**
     * A conversation in the list: who, what for, how it stands, whether it is
     * happening now, and on whose behalf it is being spoken.
     *
     * <p>{@code speakingFor} is a list of functions, not a person. The record
     * carries the function a human spoke for and refuses to carry the person as
     * provenance; {@code owningPrincipal} is the business the conversation
     * belongs to. Together those are the honest answer to "who is in this",
     * and a name would be a more satisfying answer that the record does not
     * have the right to give.
     */
    public record Line(String sessionId, String agentId, String agentClass, String state, String purpose,
                       String owningPrincipal, List<String> speakingFor, Instant openedAt,
                       Instant lastActivityAt, Instant lastSpokeAt, boolean activeNow, int readers) {

        static Line of(AgentSession s, int readers, Who who, Instant now) {
            var moved = s.getLastActivityAt() == null ? s.getOpenedAt() : s.getLastActivityAt();
            var live = s.getState() != null && s.getState().isLive()
                    && moved != null && moved.isAfter(now.minus(ACTIVE_WITHIN));
            return new Line(s.getPublicId(), s.getAgentId(),
                    s.getAgentClass() == null ? null : s.getAgentClass().name(),
                    s.getState() == null ? null : s.getState().name(), s.getPurpose(), s.getOwningPrincipal(),
                    who.functions(), s.getOpenedAt(), s.getLastActivityAt(), who.lastSpokeAt(), live, readers);
        }
    }

    /** A turn: who spoke, as a function and never as a person. */
    public record Said(int sequence, String role, String speakerFunction, String text, Instant spokenAt) {

        static Said of(AgentSessionTurn t) {
            return new Said(t.getSequence(), t.getRole() == null ? null : t.getRole().name(),
                    t.getSpeakerFunction(), t.getText(), t.getSpokenAt());
        }
    }

    /** Something EdrakQi pushed into the conversation, whole. */
    public record Pushed(long sequence, String eventType, Map<String, Object> payload, String governanceState,
                         boolean requiresAck, Instant createdAt, Instant acknowledgedAt) {

        static Pushed of(AgentSessionEvent e) {
            return new Pushed(e.getSequence(), e.getEventType() == null ? null : e.getEventType().name(),
                    e.getPayload(), e.getGovernanceState(), e.isRequiresAck(), e.getCreatedAt(),
                    e.getAcknowledgedAt());
        }
    }

    /**
     * What this conversation contains, and what it cannot.
     *
     * <p>Written for the person doing the verifying. The counts are facts about
     * this session; the two flags name the structural blind spots, because a
     * validator who does not know that tool calls are absent will read silence
     * as nothing having happened.
     */
    public record Reckoning(int said, int pushed, long requiresAck, long acknowledged, boolean anythingSaid,
                            boolean toolCallsRecorded, long toolCalls, boolean bothSidesPresent) {

        static Reckoning of(List<AgentSessionTurn> said, List<AgentSessionEvent> pushed, long toolCalls) {
            var ack = pushed.stream().filter(AgentSessionEvent::isRequiresAck).count();
            var acked = pushed.stream().filter(e -> e.getAcknowledgedAt() != null).count();
            var human = said.stream().anyMatch(t -> t.getRole() != null && "HUMAN".equals(t.getRole().name()));
            var agent = said.stream().anyMatch(t -> t.getRole() != null && "AGENT".equals(t.getRole().name()));
            // It is a count now, exactly as the constant it replaced said it
            // would become. The wire has recorded both sides of every tool call
            // since 5 October; until this line changed, the page went on telling
            // every reader that it had not — and a page that disclaims what it
            // does hold is worse than one that says nothing, because a
            // validator believes it.
            return new Reckoning(said.size(), pushed.size(), ack, acked, !said.isEmpty(),
                    toolCalls > 0, toolCalls, human && agent);
        }
    }
}
