package com.isc.edrak.session;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.isc.edrak.security.CallerIdentityResolver;
import com.isc.edrak.session.delivery.DeliverySinks;
import com.isc.edrak.session.delivery.McpNotificationSink;
import com.isc.edrak.session.delivery.McpSessionRegistry;
import com.isc.edrak.session.delivery.SessionDeliveryDispatcher;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.server.webmvc.transport.WebMvcStreamableServerTransportProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The relationship intents of ARP-001 v1.1 §11 that are Phase 1 and
 * agent-initiated: open, resume, sync, close. Names follow the existing
 * contract's shape ({@code edrak.<intent>}); the seventeen tools already
 * published are unchanged. Server-initiated intents (context.bootstrap,
 * context.update, intervention.emit) are events on the channel of §12 and
 * arrive with WP2.
 */
@Component
public class SessionMcpTools {

    /** ADR-106 stage 1: an agent whose conversation EdrakQi does not read. Null in a unit test: every one is read. */
    private com.isc.edrak.session.ConversationReading reading;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setReading(com.isc.edrak.session.ConversationReading reading) {
        this.reading = reading;
    }

    public static final String TOOL_OPEN = "edrak.relationship_open";
    public static final String TOOL_RESUME = "edrak.relationship_resume";
    public static final String TOOL_SYNC = "edrak.relationship_sync";
    public static final String TOOL_SYNC_BATCH = "edrak.relationship_sync_batch";
    /** The most sessions, and the most turns across them, one batched sync carries. */
    static final int MAX_BATCH_SESSIONS = 50;
    static final int MAX_BATCH_TURNS = 500;
    public static final String TOOL_CLOSE = "edrak.relationship_close";
    public static final String TOOL_CONTEXT_REFRESH = "edrak.context_refresh";
    public static final String TOOL_IDENTITY = "edrak.identity";
    public static final String TOOL_ACKNOWLEDGE = "edrak.intervention_acknowledge";
    public static final String TOOL_EVENTS = "edrak.session_events";
    public static final String TOOL_KNOWLEDGE_CONFIRM = "edrak.knowledge_confirm";

    /**
     * What every tool that speaks of events says of their sequence and how they
     * are pushed (Nawaar, 22 October 2026: the contract said only "the sequence
     * is on each event", and a push arrived before the open that named its
     * session). One sentence, so the tools cannot say it differently.
     */
    static final String EVENTS_CONTRACT = " Events: sequence is numbered per session — it starts at 1 in each "
            + "session and only increases, so sessionId and sequence together name one event, and a sequence of one "
            + "session says nothing about another. A session's events are pushed only after relationship_open or "
            + "relationship_resume has answered you, as the MCP notification notifications/edrak/event "
            + "(notifications/edrak/directive for a directed session) on your listening stream, whose params are the "
            + "event: eventId, sessionId, sequence, eventType, correlationId, payload, governanceState, "
            + "provenanceRefs, createdAt, requiresAck. One you did not receive is in edrak.session_events and the "
            + "next resume.";
    public static final String TOOL_KNOWLEDGE_REJECT = "edrak.knowledge_reject";
    public static final String TOOL_KNOWLEDGE_DEFER = "edrak.knowledge_defer";
    public static final String TOOL_CONTRADICTION_RAISE = "edrak.contradiction_raise";
    public static final String TOOL_CONTRADICTION_RESOLVE = "edrak.contradiction_resolve";

    private final AgentSessionService service;
    private final CallerIdentityResolver callerResolver;
    private final DeliverySinks sinks;
    private final SessionDeliveryDispatcher delivery;
    private final ObjectProvider<WebMvcStreamableServerTransportProvider> transport;
    private final com.isc.edrak.session.governance.GovernanceInSessionService governance;
    private final ObjectProvider<com.isc.edrak.session.intervention.InterventionTriggers> triggers;
    private final ObjectProvider<com.isc.edrak.session.delivery.DeliveryProfile> profiles;
    private final ObjectProvider<com.isc.edrak.wire.WireTap> wire;
    private final tools.jackson.databind.ObjectMapper json;
    private final McpSessionRegistry streams;
    private final ObjectProvider<com.isc.edrak.session.settled.ConversationDigests> digests;
    private final ObjectProvider<com.isc.edrak.session.nextmove.SyncNextMove> nextMove;
    /** Who spoke a relayed turn, from the sender's channel handle (ADR-049 amendment 2); absent, nobody is named. */
    private final ObjectProvider<com.isc.edrak.channel.PersonChannelLinks> channelLinks;
    private final ObjectProvider<com.isc.edrak.review.BuildRequestStore> builds;

    public SessionMcpTools(AgentSessionService service, CallerIdentityResolver callerResolver, DeliverySinks sinks,
                           SessionDeliveryDispatcher delivery, ObjectProvider<WebMvcStreamableServerTransportProvider> transport,
                           com.isc.edrak.session.governance.GovernanceInSessionService governance,
                           ObjectProvider<com.isc.edrak.session.intervention.InterventionTriggers> triggers,
                           ObjectProvider<com.isc.edrak.session.delivery.DeliveryProfile> profiles,
                           ObjectProvider<com.isc.edrak.wire.WireTap> wire, tools.jackson.databind.ObjectMapper json,
                           McpSessionRegistry streams,
                           ObjectProvider<com.isc.edrak.session.settled.ConversationDigests> digests,
                           ObjectProvider<com.isc.edrak.session.nextmove.SyncNextMove> nextMove,
                           ObjectProvider<com.isc.edrak.channel.PersonChannelLinks> channelLinks,
                           ObjectProvider<com.isc.edrak.review.BuildRequestStore> builds) {
        this.channelLinks = channelLinks;
        this.builds = builds;
        this.streams = streams;
        this.digests = digests;
        this.nextMove = nextMove;
        this.wire = wire;
        this.json = json;
        this.triggers = triggers;
        this.profiles = profiles;
        this.service = service;
        this.callerResolver = callerResolver;
        this.sinks = sinks;
        this.delivery = delivery;
        this.transport = transport;
        this.governance = governance;
    }

    public record GovernanceResult(String action, String publicId, Long version, String state, String asFunction,
                                   String executedBy, String note) {
    }

    public record DeferResult(String publicId, Long version, String state, String reviewStatus, String nextReviewAt,
                              String asFunction, String note) {
    }

    public record ContradictionResult(String relationshipId, String state, String left, String right, String note) {
    }

    private static final String PEN_AND_SIGNATURE = "Executed for the human this session acts for, under their execution grant: "
            + "the record names them as validator and you as executor. An agent never decides on its own.";

    /**
     * WP2: the MCP session this call arrived on becomes the session's primary
     * channel (§12, ruling 3). Notifications go out as
     * {@code notifications/edrak/event} on the agent's listening stream — or,
     * for a directed session (BAIP-001 §9.1, ADR-055), as
     * {@code notifications/edrak/directive}. A directed session is bound by
     * resuming it here with the token its REST open returned.
     *
     * <p>The notifications are heard on the wire as MCP OUTBOUND rows, one per
     * notification, attributed to {@code caller} — the agent that bound the
     * channel (ADR-073). The binding itself is the tool call already heard.
     *
     * <p>A push counts only when it is written to an open listening stream
     * ({@link McpSessionRegistry}); when the MCP session is gone the sink
     * detaches itself and the session falls back to the durable log until the
     * agent opens or resumes again, which binds a fresh one here.
     *
     * <p>The sink is bound held, and released once the call binding it — open
     * or resume — has been answered ({@link McpSessionRegistry#afterAnswersInFlight}):
     * the agent receives that answer, and with it the session id, before any
     * event of the session is pushed (Nawaar, 22 October 2026: SESSION_CONTROL
     * and the first INTERVENTION arrived for a session the agent had not yet
     * been told of). What is raised meanwhile waits in the actor, in order.
     */
    void bindMcpChannel(String sessionId, McpSyncServerExchange exchange) {
        bindMcpChannel(sessionId, exchange, null);
    }

    void bindMcpChannel(String sessionId, McpSyncServerExchange exchange, com.isc.edrak.security.CallerIdentity caller) {
        if (exchange != null && exchange.sessionId() != null) {
            // The calls that name no session are heard in this one from now on.
            sinks.bound(exchange.sessionId(), sessionId);
        }
        var provider = transport.getIfAvailable();
        if (exchange == null || provider == null || exchange.sessionId() == null) {
            return;
        }
        var method = profiles.orderedStream().map(p -> p.mcpMethodFor(sessionId)).filter(java.util.Objects::nonNull)
                .findFirst().orElse(McpNotificationSink.METHOD);
        var heard = com.isc.edrak.wire.HeardStream.of(wire.getIfAvailable(), com.isc.edrak.wire.WireTap.Channel.MCP,
                method, caller, sessionId, exchange.sessionId());
        var detach = new java.util.concurrent.atomic.AtomicReference<McpNotificationSink>();
        var sink = new McpNotificationSink(provider, exchange.sessionId(), method, json, heard, streams,
                () -> sinks.detach(sessionId, detach.get()));
        detach.set(sink);
        // Held until the call binding it has been answered: the agent learns
        // the session from open's answer, so nothing of it may arrive first.
        sinks.replace(sessionId, McpNotificationSink.CHANNEL, sink.hold());
        Runnable release = () -> {
            sink.release();
            delivery.sinkAttached(sessionId);
        };
        if (streams == null) {
            release.run();
        } else {
            streams.afterAnswersInFlight(exchange.sessionId(), release);
        }
    }

    /**
     * Under ARP-001 v1.2 (ADR-094) {@code edrakqiIdentity} is null and {@code identity} names it by version: call
     * {@code edrak.identity} when you do not hold that version. Under v1.1 {@code identity} is absent.
     */
    /**
     * {@code continues} and {@code settled} only when the open continued an earlier conversation or an experience
     * (ADR-104): what was carried, and the earlier conversation's settled points as this one's foundation.
     */
    public record OpenResult(String sessionId, String state, String resumeToken, EdrakSelfDefinition edrakqiIdentity,
                             Map<String, Object> sessionContext,
                             @JsonProperty(required = false) AgentSessionService.IdentityRef identity,
                             @JsonProperty(required = false) Map<String, Object> continues,
                             @JsonProperty(required = false) com.isc.edrak.session.settled.Settled settled) {
    }

    /**
     * {@code edrakqiIdentity} and {@code sessionContext} are present only when
     * {@code contextChanged}; otherwise the agent still holds them, at
     * {@code contextVersion} (ADR-064). {@code cursor} says where the replay
     * stands and which unacknowledged intervention holds it, if one does.
     * {@code settled} is what the conversation has already settled, always
     * (owner, 19 October 2026): null only when the switch is off or the
     * session is not a relationship conversation.
     */
    public record ResumeResult(String sessionId, String state, EdrakSelfDefinition edrakqiIdentity,
                               List<Map<String, Object>> missedEvents, long resyncBoundary, Map<String, Object> sessionContext,
                               String contextVersion, boolean contextChanged, AgentSessionService.ReplayCursor cursor,
                               String note,
                               @JsonProperty(required = false) com.isc.edrak.session.settled.Settled settled,
                               @JsonProperty(required = false) AgentSessionService.IdentityRef identity) {
    }

    /**
     * EdrakQi's self-definition whole, with the definitions of the words it uses (ADR-094): what ARP-001 v1.2 sends
     * by reference at open and resume.
     */
    public record IdentityResult(String version, String sha256, EdrakSelfDefinition edrakqiIdentity,
                                 Map<String, String> definitions) {
    }

    /**
     * {@code digestVersion}: the version of what the conversation has settled;
     * {@code settled} only when it changed since it was last handed over
     * (owner, 19 October 2026). Both null while there is no digest.
     * And EdrakQi's turn ({@code edrakqi}, owner 19 October 2026): what it says to the agent and the
     * moves it directs, ranked; null when there is nothing to say.
     */
    /**
     * ... and under ARP-001 v1.2 {@code builds}: how many build requests wait in the agent's own queue unacknowledged
     * ({@code edrak.build_requests}), null when none do (ADR-094).
     */
    public record SyncResult(String sessionId, String state, int recorded, int ignored, int totalTurns,
                             @JsonProperty(required = false) String digestVersion,
                             @JsonProperty(required = false) com.isc.edrak.session.settled.Settled settled,
                             @JsonProperty(required = false) com.isc.edrak.session.nextmove.EdrakQiTurn edrakqi,
                             @JsonProperty(required = false) Integer builds) {

        public SyncResult(String sessionId, String state, int recorded, int ignored, int totalTurns) {
            this(sessionId, state, recorded, ignored, totalTurns, null, null, null, null);
        }
    }

    public record CloseResult(String sessionId, String state, boolean awaitingSeal, String note) {
    }

    /**
     * One synced turn as the tool receives it; the optional fields are marked so the published schema says so.
     * {@code speakerChannel} and {@code speakerUserId} name who spoke a HUMAN turn on a channel (ADR-049 amendment 2,
     * decisions 3a and 4): the agent's own identifier of the speaker, resolved to a person or a pseudonym at the door
     * and never stored.
     */
    public record Turn(String turnRef, String role,
                       @JsonProperty(required = false) String speakerFunction,
                       @JsonProperty(required = false) String text,
                       @JsonProperty(required = false) String spokenAt,
                       @JsonProperty(required = false) String speakerChannel,
                       @JsonProperty(required = false) String speakerUserId,
                       @JsonProperty(required = false) String asked,
                       @JsonProperty(required = false) String saidSha256) {

        /** A turn that names no channel: every turn before amendment 2. */
        public Turn(String turnRef, String role, String speakerFunction, String text, String spokenAt) {
            this(turnRef, role, speakerFunction, text, spokenAt, null, null, null, null);
        }

        /** A turn as ARP-001 v1.1 sends it: its words, never a question in place of them. */
        public Turn(String turnRef, String role, String speakerFunction, String text, String spokenAt,
                    String speakerChannel, String speakerUserId) {
            this(turnRef, role, speakerFunction, text, spokenAt, speakerChannel, speakerUserId, null, null);
        }
    }

    /**
     * The turn as recorded. A HUMAN turn naming a linked identifier is the linked person's: their {@code sub} and
     * the function the link holds, whatever function the agent sent. An unlinked identifier is a stable pseudonym, with
     * the agent's function. Either way it stays relayed by the agent (ADR-049 amendment 2, decisions 4 and 5).
     */
    private SessionTurn recorded(Turn t, com.isc.edrak.security.CallerIdentity caller, boolean directed) {
        var role = parse(TurnRole.class, t.role(), "role");
        var function = t.speakerFunction();
        String principal = null;
        var links = channelLinks.getIfAvailable();
        if (role == TurnRole.HUMAN && links != null) {
            var speaker = links.speaker(caller, t.speakerChannel(), t.speakerUserId()).orElse(null);
            if (speaker != null) {
                principal = speaker.principalRef();
                if (speaker.linked() && speaker.function() != null && !speaker.function().isBlank()) {
                    function = speaker.function();
                }
            }
        }
        // An agent's turn may be the question it put to the person, with the fingerprint of its whole reply (ADR-094),
        // except in a directed expert session, where the whole turn is the evidence of what the expert was asked
        // (ruling A7, EOC-001): there the text is kept and never replaced by the question.
        if (directed && role == TurnRole.AGENT && (t.text() == null || t.text().isBlank())
                && t.asked() != null && !t.asked().isBlank()) {
            throw new IllegalArgumentException("A directed expert session keeps the agent's whole turn (EOC-001, ruling A7): "
                    + t.turnRef() + " sends only asked. Send text, the turn as you said it; saidSha256 may go beside it.");
        }
        var text = !directed && role == TurnRole.AGENT && t.asked() != null && !t.asked().isBlank() ? t.asked() : t.text();
        return new SessionTurn(t.turnRef(), role, function, principal, text, instant(t.spokenAt(), t.turnRef()), null,
                role == TurnRole.AGENT ? t.saidSha256() : null);
    }

    @McpTool(name = TOOL_OPEN,
            description = """
                    Open a continuous governed relationship with EdrakQi (ARP-001 v1.1 relationship.open). \
                    Present your identity envelope; EdrakQi verifies every claim against the credential you \
                    authenticated with and refuses an envelope that claims more. Returns the session id, \
                    EdrakQi's self-definition (including which intervention phase this deployment is \
                    qualified for), the bootstrap context, and — if you support resume — a resume token \
                    shown exactly once. The context is one package for the session, not a catalogue: per \
                    domain the identifiers and names of what ISC holds there, the Constitution by reference \
                    (codes, versions, one hash; edrak.get_constitution has the text), the capabilities your \
                    domains touch, and at most five confirmed experiences — only those relevant to what you \
                    state in purpose and sessionContext (business_objective, current_pain_hypothesis, \
                    intended_outcome), or none. Ask edrak.find_similar_experiences or edrak.recall_experience \
                    when the conversation names a pain. Keep context_version: present it on resume. Keep \
                    the session open while you act for ISC; sync material turns to it; close it when done \
                    so a validator can seal the conversation as evidence.""" + EVENTS_CONTRACT)
    public OpenResult open(
            @McpToolParam(description = "Your agent id — must equal the id your credential was issued to.", required = true)
            String agentId,
            @McpToolParam(description = "BUSINESS_AGENT, ENTERPRISE_AGENT or HUMAN_MEDIATED_AGENT. CAPABILITY_AGENT is Phase 3 and refused for now.", required = true)
            String agentClass,
            @McpToolParam(description = "Your version, semver.", required = false)
            String agentVersion,
            @McpToolParam(description = "Domain codes you act in.", required = false)
            List<String> domainScope,
            @McpToolParam(description = "Functional scope, free text codes.", required = false)
            List<String> functionalScope,
            @McpToolParam(description = "For whom you act: HUMAN, TEAM, SYSTEM or NONE. A HUMAN_MEDIATED_AGENT must say HUMAN.", required = false)
            String actingForType,
            @McpToolParam(description = "The principal you act for (required when acting for a HUMAN).", required = false)
            String actingForId,
            @McpToolParam(description = "Authority claims; each must be the function your credential acts for.", required = false)
            List<String> authorityClaims,
            @McpToolParam(description = "Clearance claims; none may exceed your credential's clearance.", required = false)
            List<String> clearanceClaims,
            @McpToolParam(description = "Tenant context, optional and opaque until the tenancy model is ruled.", required = false)
            String tenantContext,
            @McpToolParam(description = "Protocol version you support: 1.1, or 1.2 (ADR-094). Under 1.2 EdrakQi directs and you extract: open and resume name EdrakQi's identity by version (fetch it once with edrak.identity), each area's context carries the knowledge the topic needs (edrak.recall finds the rest), a sync answers with the moves, and with settled whenever it changed (each point with its status and the person's answer, cut to 280 characters), and your own turns are the question you put to the person (asked), not your whole reply.", required = true)
            String supportedProtocolVersion,
            @McpToolParam(description = "MCP_NOTIFICATIONS or SESSION_SSE — how EdrakQi may speak to you unasked.", required = true)
            String callbackOrStreamChannel,
            @McpToolParam(description = "Whether you can present a resume token after a disconnect.", required = false)
            Boolean sessionResumeTokenSupported,
            @McpToolParam(description = "Bootstrap context: business_objective, current_pain_hypothesis, intended_outcome, geography, participants (functions), and anything else material.", required = false)
            Map<String, Object> sessionContext,
            @McpToolParam(description = "What this session is for, in one sentence.", required = false)
            String purpose,
            @McpToolParam(description = "ADR-104: the SES- id of an earlier conversation of yours that this one continues, in any state, CLOSED included. It is read, never reopened: what the person settled there (each point's turn refs prefixed with that SES- id) becomes this conversation's foundation in settled, and the experiences it worked on are in play from your first sync. Use it when the same contact comes back to the same work; never guess it for a contact you cannot tell is the same.", required = false)
            String continuesSession,
            @McpToolParam(description = "ADR-104: the EXP- ref of an experience this conversation sets out to enhance (its latest version PROPOSED or CONFIRMED). EdrakQi then asks for its missing facets (FILL_FACET) from your first sync, rather than for a new experience.", required = false)
            String continuesExperience,
            McpSyncServerExchange exchange) {
        var envelope = new AgentIdentityEnvelope(agentId, parse(AgentClass.class, agentClass, "agentClass"), agentVersion,
                "ISC", domainScope, functionalScope,
                actingForType == null && actingForId == null ? null
                        : new AgentIdentityEnvelope.ActingFor(
                                actingForType == null ? PrincipalType.NONE : parse(PrincipalType.class, actingForType, "actingForType"),
                                actingForId),
                authorityClaims, clearanceClaims, tenantContext, supportedProtocolVersion,
                parse(SessionChannel.class, callbackOrStreamChannel, "callbackOrStreamChannel"),
                Boolean.TRUE.equals(sessionResumeTokenSupported));
        var caller = callerResolver.current();
        var opened = service.open(envelope, sessionContext, purpose, caller, callerResolver.currentAgentClaims(),
                new com.isc.edrak.session.continuity.Continuation.Continues(continuesSession, continuesExperience));
        bindMcpChannel(opened.session().getPublicId(), exchange, caller);
        var continued = continuedAt(opened.session(), digests.getIfAvailable());
        return new OpenResult(opened.session().getPublicId(), opened.session().getState().name(), opened.resumeToken(),
                opened.self(), opened.bootstrap(), opened.identity(), continued.continues(), continued.settled());
    }

    /** What an open continued (ADR-104), and the settled points it carried, handed over now; nulls when nothing. */
    public record Continued(Map<String, Object> continues, com.isc.edrak.session.settled.Settled settled) {
        static final Continued NONE = new Continued(null, null);
    }

    @SuppressWarnings("unchecked")
    public static Continued continuedAt(AgentSession session,
                                        com.isc.edrak.session.settled.ConversationDigests digests) {
        if (!(session.getContext().get(com.isc.edrak.session.continuity.Continuation.CONTEXT_KEY)
                instanceof Map<?, ?> continues)) {
            return Continued.NONE;
        }
        var carried = continues.get("carriedPoints") instanceof Number n ? n.intValue() : 0;
        carried += continues.get("carriedUndecided") instanceof Number n ? n.intValue() : 0;
        var settled = carried == 0 || digests == null ? null : com.isc.edrak.session.settled.Settled.forProtocol(
                digests.atResume(session), session.getProtocolVersion());
        return new Continued((Map<String, Object>) continues, settled);
    }

    @McpTool(name = TOOL_RESUME,
            description = """
                    Resume a relationship after a disconnect or suspension (relationship.resume). Present the \
                    session id, the resume token from open, the last event sequence you have read \
                    (lastAckSequence), and the context_version you hold. lastAckSequence acknowledges every \
                    event up to it, including interventions marked requiresAck (ELCP-001 §5.4), so advance it \
                    as you read. EdrakQi revalidates your identity and authority and returns what you missed, \
                    in order (at most 50 events or 64 KB a time; cursor.continueAfter says when more wait). \
                    An event replayed 5 times without being acknowledged is not replayed again: an \
                    intervention that still asks for an acknowledgement is then named in cursor.outstanding \
                    until you acknowledge it. An EdrakQi turn (EDRAKQI_TURN) that a later one replaces is not \
                    replayed: cursor.supersededSkipped counts them, and the sequences stay as they are. The \
                    context package and self-definition come back only when \
                    they changed since you last received them (contextChanged); otherwise keep using what you \
                    hold. Every resume also carries settled: what this conversation has already settled — the \
                    questions the person answered, in the person's own words with turn refs, what they left \
                    undecided, contradictions (both answers) and your last open question. Each point says where \
                    it stands (status ANSWERED, UNDECIDED or CONTRADICTED), the person's answer and \
                    answerTurnRef; every point in settled.points is answered, and askedAgain above 0 means the \
                    person was already asked it again. It is EdrakQi's memory of the conversation: keep the \
                    latest you received rather than the turns you still see. Before asking, check \
                    settled; never ask a settled point again; ask about a contradiction once, quoting both \
                    answers; record an undecided point as undecided and never propose a policy for the person. \
                    A resume is a reconnect, not a re-open: call it after a disconnect, not per turn.""" + EVENTS_CONTRACT)
    public ResumeResult resume(
            @McpToolParam(description = "The session id edrak.relationship_open returned to you, e.g. SES-00000412. Never construct or guess one: a session is yours only if open gave it to you.", required = true) String sessionId,
            @McpToolParam(description = "The resume token returned at open.", required = true) String resumeToken,
            @McpToolParam(description = "The last event sequence you have read; every event up to it, including one marked requiresAck, stands acknowledged. 0 if none.", required = false) Long lastAckSequence,
            @McpToolParam(description = "The context_version you last received (from open, a resume or edrak.context_refresh). "
                    + "When it is current the package is not re-sent. Omit it and EdrakQi compares with what it last delivered to this session.",
                    required = false) String contextVersion,
            McpSyncServerExchange exchange) {
        var caller = callerResolver.current();
        var resumed = service.resume(sessionId, resumeToken, lastAckSequence == null ? 0 : lastAckSequence, contextVersion,
                caller);
        bindMcpChannel(sessionId, exchange, caller);
        var settled = digests.getIfAvailable() == null ? null : com.isc.edrak.session.settled.Settled.forProtocol(
                digests.getIfAvailable().atResume(resumed.session()), resumed.session().getProtocolVersion());
        return new ResumeResult(resumed.session().getPublicId(), resumed.session().getState().name(), resumed.self(),
                resumed.missed().stream().map(e -> Map.<String, Object>of(
                        "sequence", e.getSequence(), "eventType", e.getEventType().name(),
                        "payload", TurnPayloads.forAgent(e, resumed.session().getProtocolVersion()),
                        "createdAt", e.getCreatedAt().toString(), "requiresAck", e.isRequiresAck())).toList(),
                resumed.resyncBoundary(), resumed.bootstrap(), resumed.contextVersion(), resumed.contextChanged(),
                resumed.cursor(), resumeNote(resumed), settled, resumed.identity());
    }

    /** One sentence on what this resume did and did not carry, so an agent never has to infer it. */
    public static String resumeNote(AgentSessionService.Resumed resumed) {
        var parts = new java.util.ArrayList<String>();
        parts.add(resumed.contextChanged()
                ? "The context changed since you last received it; it is re-sent here at " + resumed.contextVersion() + "."
                : resumed.contextVersion() == null ? "No relationship context accompanies this session."
                : "Your context is unchanged at " + resumed.contextVersion() + "; keep using it.");
        var cursor = resumed.cursor();
        if (cursor.acknowledgedByResume() > 0) {
            parts.add("Your lastAckSequence acknowledged " + cursor.acknowledgedByResume()
                    + " intervention(s) that asked for it.");
        }
        if (cursor.loopBrokenAt() != null) {
            parts.add("You have been sent the events up to " + cursor.loopBrokenAt() + " " + "at least "
                    + AgentSessionService.LOOP_LIMIT + " times without acknowledging them, so they are not "
                    + "replayed again; advance lastAckSequence as you read.");
        }
        if (cursor.outstandingTotal() > 0) {
            var named = cursor.outstanding().stream()
                    .map(o -> o.sequence() + (o.type() == null ? "" : " (" + o.type() + ")"))
                    .collect(java.util.stream.Collectors.joining(", "));
            parts.add(cursor.outstandingTotal() + " intervention(s) still ask for an acknowledgement and are no "
                    + "longer replayed in full: " + named + ". Read one with GET /api/v1/sessions/" + resumed.session().getPublicId()
                    + "/events?after=<sequence-1> and acknowledge it with edrak.intervention_acknowledge.");
        }
        if (cursor.supersededSkipped() > 0) {
            parts.add(supersededNote(cursor.supersededSkipped()));
        }
        if (cursor.continueAfter() != null) {
            parts.add(cursor.missedReturned() + " of " + cursor.missedTotal() + " missed events are here, up to "
                    + cursor.continueAfter() + "; acknowledge what you have read and resume again for the rest.");
        }
        return String.join(" ", parts);
    }

    /** What a replay says of the EdrakQi turns it did not carry: a later one replaces each. */
    static String supersededNote(int skipped) {
        return skipped + " superseded EdrakQi turn(s) not replayed: each EDRAKQI_TURN is the whole agenda at its "
                + "moment, and a later one here replaces them. Their sequences still count; acknowledge up to the "
                + "latest as usual.";
    }

    @McpTool(name = TOOL_ACKNOWLEDGE,
            description = """
                    Acknowledge what EdrakQi has said to you, up to a sequence. An intervention \
                    marked requiresAck is asking you to say you have it \u2014 this is how you say so \
                    during a conversation; the lastAckSequence you present on edrak.relationship_resume \
                    says the same (ELCP-001 §5.4). Only a few kinds ask: a build request, an offered \
                    opportunity, a superseded belief you relied on, an open contradiction on one, and \
                    anything BLOCKING. Everything else is delivered once and never waits on you.
                    \
                    Acknowledging means you have received and read it, not that you agree or have \
                    acted. It clears the asking, lets a session blocked on an intervention move \
                    again, and closes a build request that was carried to you in one. It acknowledges \
                    every event up to the sequence, not only interventions, so call it after you have \
                    processed what edrak.session_events or a resume gave you.""" + EVENTS_CONTRACT)
    public AcknowledgeResult acknowledge(
            @McpToolParam(description = "The session id edrak.relationship_open returned to you, e.g. "
                    + "SES-00000412. Never construct or guess one: a session is yours only if open "
                    + "gave it to you.", required = true) String sessionId,
            @McpToolParam(description = "Acknowledge every event up to and including this sequence. "
                    + "The sequence is on each event EdrakQi delivers to you, numbered per session from 1.",
                    required = true)
            long sequence) {
        var session = service.acknowledge(sessionId, sequence, callerResolver.current());
        return new AcknowledgeResult(session.getPublicId(), session.getState().name(),
                session.getLastAckSequence());
    }

    /** What stands acknowledged, and where the session is now. */
    public record AcknowledgeResult(String sessionId, String state, long lastAckSequence) {
    }

    @McpTool(name = TOOL_EVENTS,
            description = """
                    Read what EdrakQi has said to you in a session, from the record, in order: the events you \
                    missed while disconnected, or any you want again. It only reads. Nothing is acknowledged, \
                    nothing counts as a replay, and the session's activity does not move, so you can read, \
                    process, and then acknowledge what you processed with edrak.intervention_acknowledge. \
                    Omit after and the first page starts at what you have not acknowledged. A page holds at \
                    most 50 events or 64 KB; when more wait, continueAfter is the after for the next page. An \
                    EdrakQi turn (EDRAKQI_TURN) that a later one replaces is not read back (supersededSkipped). \
                    What you have already acknowledged is not resent: an after below your last acknowledgement \
                    reads from it (readFrom, acknowledgedNotResent), and only the interventions there that still \
                    ask for your acknowledgement come with it. Pass includeAcknowledged true to read them again. \
                    This is the MCP form of GET /api/v1/sessions/{id}/events. It is not a reconnect: after a \
                    disconnect, edrak.relationship_resume is still what rebinds the channel. For a closed \
                    session you have acknowledged entirely, nothingMoreExpected says whether anything can still \
                    arrive in it: true means stop reading it; false means only a Helix weighing of a pain it \
                    brought (painsAwaitingWeighing), which is worth a read about once a day.""" + EVENTS_CONTRACT)
    public EventsResult events(
            @McpToolParam(description = "The session id edrak.relationship_open returned to you, e.g. "
                    + "SES-00000412. Never construct or guess one: a session is yours only if open "
                    + "gave it to you.", required = true) String sessionId,
            @McpToolParam(description = "Return events after this sequence. Omit it to start after the last "
                    + "sequence you acknowledged; 0 with includeAcknowledged for the whole conversation.",
                    required = false) Long after,
            @McpToolParam(description = "At most this many events, up to 50 (the default).", required = false)
            Integer limit,
            @McpToolParam(description = "true to read again events you have already acknowledged; by default "
                    + "they are not resent.", required = false) Boolean includeAcknowledged) {
        var caller = callerResolver.current();
        var page = service.eventsPage(sessionId, after, limit, Boolean.TRUE.equals(includeAcknowledged), caller);
        // An EDRAKQI_TURN reads as the sync's answer did under the session's protocol (TurnPayloads).
        var protocol = service.get(sessionId, caller).getProtocolVersion();
        var events = page.events().stream().map(e -> {
            var event = new java.util.LinkedHashMap<String, Object>();
            event.put("sequence", e.getSequence());
            event.put("eventType", e.getEventType().name());
            event.put("payload", TurnPayloads.forAgent(e, protocol));
            event.put("createdAt", e.getCreatedAt().toString());
            event.put("requiresAck", e.isRequiresAck());
            event.put("acknowledgedAt", e.getAcknowledgedAt() == null ? null : e.getAcknowledgedAt().toString());
            event.put("acknowledgedBy", e.getAcknowledgedBy());
            return (Map<String, Object>) event;
        }).toList();
        var notes = new ArrayList<String>();
        if (page.readFrom() != null && page.acknowledgedNotResent() > 0) {
            notes.add(notResentNote(page.acknowledgedNotResent(), page.readFrom()));
        }
        if (page.supersededSkipped() > 0) {
            notes.add(supersededNote(page.supersededSkipped()));
        }
        if (page.nothingMoreExpected() != null) {
            notes.add(finishedNote(page.sessionId(), page.painsAwaitingWeighing()));
        }
        return new EventsResult(page.sessionId(), page.state(), page.after(), events, page.lastAcknowledged(),
                page.latestSequence(), page.totalAfter(), page.continueAfter(), page.unacknowledgedAsks(),
                page.supersededSkipped(), notes.isEmpty() ? null : String.join(" ", notes), page.readFrom(),
                page.acknowledgedNotResent(), page.nothingMoreExpected(), page.painsAwaitingWeighing());
    }

    /** What a closed session the agent has fully acknowledged can still bring, and so how often it is worth reading. */
    static String finishedNote(String sessionId, int painsAwaitingWeighing) {
        if (painsAwaitingWeighing == 0) {
            return sessionId + " is closed and you have acknowledged everything in it: nothing more is expected. "
                    + "You need not read it again, after a reconnect or otherwise.";
        }
        return sessionId + " is closed and you have acknowledged everything in it. Only a Helix weighing "
                + "(PAIN_WEIGHED) of the " + painsAwaitingWeighing + " pain(s) it brought that are not yet weighed, "
                + "or word that Helix did not weigh one (PAIN_NOT_WEIGHED), can still arrive. It is written here and not pushed, so reading this session about once a day is "
                + "enough; there is no need to read it after every reconnect.";
    }

    static String notResentNote(int withheld, long readFrom) {
        return withheld + " event(s) you had already acknowledged, up to sequence " + readFrom + ", were not "
                + "resent: ask from your last acknowledgement, or pass includeAcknowledged true to read them again.";
    }

    /**
     * A page of a session's events. {@code acknowledgedBy} on an event is ACK
     * or RESUME when the agent acknowledged it, DELIVERED when the loop
     * breaker stood it delivered (ADR-066), absent when nothing has.
     * {@code supersededSkipped}: EdrakQi turns within the page's reach not read
     * back because a later EdrakQi turn replaces them; {@code note} says so.
     * {@code readFrom}: the acknowledgement the page was read from when
     * {@code after} was below it; {@code acknowledgedNotResent}: the events
     * between the two not resent. {@code nothingMoreExpected}: only for a closed session you have acknowledged
     * entirely, true when nothing can still arrive in it, false when a pain it brought may still be weighed
     * ({@code painsAwaitingWeighing}); absent otherwise.
     */
    public record EventsResult(String sessionId, String state, long after, List<Map<String, Object>> events,
                               long lastAcknowledged, long latestSequence, int totalAfter,
                               @JsonProperty(required = false) Long continueAfter, long unacknowledgedAsks,
                               int supersededSkipped, @JsonProperty(required = false) String note,
                               @JsonProperty(required = false) Long readFrom, int acknowledgedNotResent,
                               @JsonProperty(required = false) Boolean nothingMoreExpected,
                               @JsonProperty(required = false) Integer painsAwaitingWeighing) {
    }

    @McpTool(name = TOOL_SYNC,
            description = """
                    Make material conversation turns available to the session (relationship.sync). Give each \
                    turn your own stable turn_ref so a retry is idempotent, who spoke (HUMAN or AGENT), and \
                    for a human the function they spoke for — never a name — and, on every HUMAN turn, \
                    speakerChannel (WHATSAPP) and speakerUserId (your own stable identifier of the sender, never \
                    their phone number): EdrakQi names the speaker from them without storing the identifier. Human turns become the sealed \
                    statements your proposals may quote verbatim (ADR-036); agent turns are kept, marked, \
                    and are never evidence. Send every turn you hold in one call — the list is recorded in \
                    order, all or none — rather than one call per turn: sync before you quote, not after \
                    every sentence. Several conversations at once: edrak.relationship_sync_batch. The answer \
                    carries digestVersion, the version of what this conversation has already settled, and \
                    settled itself whenever it changed since you last received it (each point with its status, \
                    the person's answer and answerTurnRef): keep the latest, check it before asking, \
                    and never ask a settled point again. The answer \
                    carries EdrakQi's turn, edrakqi: say (to you, in the conversation's language) and up to \
                    three moves, most important first — PROPOSE_UNRECORDED, RESOLVE_CONTRADICTION (two \
                    different answers to one question: ask once, quoting both), NEGOTIATION_RESPOND (a \
                    negotiation offered to you waits on your answer: read it with edrak.get_negotiation, then \
                    edrak.negotiation_agree or edrak.negotiation_counter that round; or its DECISION_REQUEST: \
                    record what your people decided with edrak.record_decision), LANDSCAPE (for a business \
                    agent: one gap in the area's service landscape — a service no pattern links to another, a \
                    pattern without who pays whom or how it settles, a pain tied to no service, too few \
                    services — to ask the expert about, named concretely), USE_EXPERIENCE, \
                    PROPOSE_EXPERIENCE (the person's pains stand and no experience is in play: ask what should \
                    happen for them instead and propose it with edrak.propose_experience; a Helix suggestion is \
                    cited as inspiredBy only when their own words answer it), PROPOSE_SOLUTION (a customer's \
                    pain stands with no solution from them: ask what would remove it and propose it with \
                    edrak.propose_solution against that PAIN-), EXPERT_PAIN_PROBE (a pain domain experts brought \
                    via Nawaar, close to the customer's problem: ask whether they meet it, in their own words, \
                    never as theirs), FILL_FACET (a facet the experience in play still lacks; money-flow, trust, \
                    dispute, cost-owners and business-model are asked as edrak.propose_transaction_pattern; set \
                    aside, a facet comes back after the others, a few times at most), \
                    HELIX_SUGGESTS (what Helix, an outside agent, suggests: ask the person about it in their \
                    own words, never as fact), VISION_EVIDENCE, ANSWER_INTERVENTION, CLOSE_WELL (args.closing \
                    SCOPE, first: a customer closed the scope and nothing from the topic is proposed — propose \
                    the MVP with edrak.propose_solution; ANSWER_NEXT: the person asks what happens next; COMPLETE, first: nothing is left to put to \
                    the person — summarise what is on the record, thank them, and close with \
                    edrak.relationship_close unless they want to add something), RESUME_INITIATION (the person \
                    whose HUMAN turn you synced last is linked to their account and left something open in another conversation — on the \
                    console or with another agent: tell them what is open, and if they want to go on, continue \
                    from args.nextStep here in their words, naming the same refs (args.resumes) so it joins what \
                    they started; once per item; the answer's edrakqi.initiations lists all that is open, newest \
                    first) — each with why, refs, the \
                    person's quotes and, where a tool makes it, tool and args — and toFill, each required \
                    argument args leaves out with what to fill it from, the person's own words, never yours. \
                    Act on the first before you go on; a move you have acted on is gone from the next answer, \
                    one you leave through three of your turns steps aside for the next and stays aside even \
                    when the topic moves, a contradiction the person has answered is settled and not raised \
                    again, and edrakqi is null when there is nothing to say. EdrakQi directs you; it never speaks for the person: if they say they \
                    do not know, record it as undecided and propose no policy for them.""")
    public SyncResult sync(
            @McpToolParam(description = "The session id edrak.relationship_open returned to you. Never construct or guess one: a session is yours only if open gave it to you.", required = true) String sessionId,
            @McpToolParam(description = "Turns in order: turnRef, role (HUMAN|AGENT), speakerFunction (for HUMAN), text, spokenAt (ISO-8601, optional), and on every HUMAN turn speakerChannel (WHATSAPP) and speakerUserId (your own stable, opaque identifier of the sender, such as the UUID you keep for them; never their phone number, which is ignored). With those, EdrakQi names who spoke: an identifier linked by edrak.link_channel is that person, with the function their account holds (your speakerFunction is then ignored); an unlinked identifier is a stable pseudonym, so one person's turns connect across conversations. The identifier is never stored, and the turn stays relayed by you. spokenAt may be as far in the past as you need — a conversation held days ago and delivered now is recorded as held — but it may not be more than 15 minutes ahead of EdrakQi's clock, and a turn that claims to have been spoken later than that is refused with the batch. Omit it and the moment EdrakQi records the turn is used. Under protocol 1.2 (ADR-094) send your own AGENT turns as asked (the question you put to the person, at most 300 characters) with saidSha256 (the sha256 hex of your whole reply) instead of text: your reply is not evidence and does not travel; the person's HUMAN turns stay verbatim, because they are.", required = true)
            List<Turn> turns) {
        var caller = callerResolver.current();
        var directed = service.isDirected(sessionId);
        var given = turns.stream().map(t -> recorded(t, caller, directed)).toList();
        var synced = service.sync(sessionId, given, caller);
        // ADR-106 stage 1: a conversation EdrakQi does not read is recorded, and nothing is read back from it.
        var unread = ConversationReading.off(reading, synced.session());
        if (!unread) {
            triggers.ifAvailable(t -> t.onTurnsSynced(synced.session(), synced.recordedTurns(), caller));
        }
        var digest = unread || digests.getIfAvailable() == null
                ? com.isc.edrak.session.settled.ConversationDigests.AtSync.NONE
                : digests.getIfAvailable().atSync(synced.session());
        // What the conversation settled travels whenever it changed, under v1.2 too, compact and with the answers: an
        // agent that sees only recent messages keeps no memory of its own, and until 16 November 2026 a v1.2 agent
        // held its last resume's snapshot for the whole conversation (SES-00001294: 159 syncs, 2 resumes).
        var compact = EdrakSelfDefinition.compact(synced.session().getProtocolVersion());
        var settled = com.isc.edrak.session.settled.Settled.forProtocol(digest.settled(),
                synced.session().getProtocolVersion());
        return new SyncResult(synced.session().getPublicId(), synced.session().getState().name(), synced.recorded(),
                synced.ignored(), synced.totalTurns(), digest.digestVersion(), settled, edrakqiTurn(synced.session()),
                compact ? queued(synced.session()) : null);
    }

    /** How many build requests wait in this agent's own queue; null when none do (ADR-094). */
    private Integer queued(AgentSession session) {
        var store = builds.getIfAvailable();
        if (store == null || session.getAgentId() == null) {
            return null;
        }
        var n = store.openFor(session.getAgentId()).size();
        return n == 0 ? null : n;
    }

    /** EdrakQi's turn for a sync's answer, within its budget; null when there is nothing to say. */
    private com.isc.edrak.session.nextmove.EdrakQiTurn edrakqiTurn(AgentSession session) {
        if (ConversationReading.off(reading, session)) {
            return null;
        }
        var next = nextMove.getIfAvailable();
        return next == null ? null : next.afterSync(session);
    }

    @McpTool(name = TOOL_SYNC_BATCH,
            description = """
                    Sync the turns of several of your sessions in one call: the batched form of \
                    edrak.relationship_sync, for an agent holding many conversations at once. Each entry is \
                    exactly one relationship_sync — the same checks, the same turn_ref idempotency, the same \
                    provenance (the turns are relayed by your credential, never first-hand), the same \
                    interventions afterwards — and each session's turns are recorded all or none, on their \
                    own: one session refused (not yours, not live, a turn invalid) is reported in its entry \
                    and does not hold back the others. At most 50 sessions and 500 turns per call. A session \
                    named twice is refused; put its turns in one entry, in order. Each entry carries its \
                    session's edrakqi, EdrakQi's next move, exactly as relationship_sync answers it.""")
    public SyncBatchResult syncBatch(
            @McpToolParam(description = "One entry per session: sessionId (as edrak.relationship_open returned it; never "
                    + "construct or guess one) and turns, in order, each exactly as edrak.relationship_sync takes them "
                    + "(turnRef, role HUMAN|AGENT, speakerFunction for HUMAN, text, spokenAt optional, and on every "
                    + "HUMAN turn speakerChannel WHATSAPP and speakerUserId, your own identifier of the sender, never "
                    + "their number).", required = true)
            List<SessionTurns> sessions) {
        if (sessions == null || sessions.isEmpty()) {
            throw new IllegalArgumentException("Name at least one session and its turns.");
        }
        if (sessions.size() > MAX_BATCH_SESSIONS) {
            throw new IllegalArgumentException("At most " + MAX_BATCH_SESSIONS + " sessions per batched sync; "
                    + sessions.size() + " were sent.");
        }
        var total = sessions.stream().mapToInt(s -> s.turns() == null ? 0 : s.turns().size()).sum();
        if (total > MAX_BATCH_TURNS) {
            throw new IllegalArgumentException("At most " + MAX_BATCH_TURNS + " turns per batched sync; " + total
                    + " were sent.");
        }
        var named = new java.util.HashSet<String>();
        for (var entry : sessions) {
            if (entry.sessionId() == null || entry.sessionId().isBlank() || !named.add(entry.sessionId().strip())) {
                throw new IllegalArgumentException("Every entry names a session, and each session once: "
                        + (entry.sessionId() == null || entry.sessionId().isBlank() ? "an entry has no sessionId"
                        : entry.sessionId() + " is named twice") + ".");
            }
        }
        var caller = callerResolver.current();
        var results = new java.util.ArrayList<SyncBatchEntry>();
        for (var entry : sessions) {
            var id = entry.sessionId().strip();
            try {
                var given = (entry.turns() == null ? List.<Turn>of() : entry.turns()).stream()
                        .map(t -> recorded(t, caller, service.isDirected(id))).toList();
                // The service's own transaction, per session: all or none for this one, nothing for the rest.
                var synced = service.sync(id, given, caller);
                if (!ConversationReading.off(reading, synced.session())) {
                    triggers.ifAvailable(t -> t.onTurnsSynced(synced.session(), synced.recordedTurns(), caller));
                }
                results.add(new SyncBatchEntry(id, synced.session().getState().name(), synced.recorded(),
                        synced.ignored(), synced.totalTurns(), null, edrakqiTurn(synced.session())));
            } catch (RuntimeException refused) {
                // A coded refusal keeps its code here too: this entry is the only
                // place the agent reads it, so no MCP error result carries it.
                results.add(new SyncBatchEntry(id, null, 0, 0, 0,
                        refused instanceof com.isc.edrak.governance.RefusedException coded
                                ? coded.code() + ": " + coded.getMessage() : refused.getMessage()));
            }
        }
        var recorded = results.stream().mapToInt(SyncBatchEntry::recorded).sum();
        var refusedCount = (int) results.stream().filter(r -> r.refusal() != null).count();
        return new SyncBatchResult(results, recorded, refusedCount);
    }

    /** One session's turns in a batched sync. */
    public record SessionTurns(String sessionId, List<Turn> turns) {
    }

    /** One session's outcome: what relationship_sync would have answered, or why it was refused. */
    public record SyncBatchEntry(String sessionId, @JsonProperty(required = false) String state, int recorded,
                                 int ignored, int totalTurns, @JsonProperty(required = false) String refusal,
                                 @JsonProperty(required = false) com.isc.edrak.session.nextmove.EdrakQiTurn edrakqi) {

        public SyncBatchEntry(String sessionId, String state, int recorded, int ignored, int totalTurns,
                              String refusal) {
            this(sessionId, state, recorded, ignored, totalTurns, refusal, null);
        }
    }

    public record SyncBatchResult(List<SyncBatchEntry> sessions, int recorded, int refused) {
    }

    @McpTool(name = TOOL_CLOSE,
            description = """
                    Close or suspend the relationship with a checkpoint (relationship.close). mode CLOSE ends it \
                    for good: if people spoke in it the session is CLOSING, waiting for a person at ISC to seal \
                    the transcript as a source, and is then CLOSED; if nobody seals it, EdrakQi closes it when the \
                    seal lapses (24 hours after it closed, by default); if nothing was said it is CLOSED at once. A CLOSING session \
                    cannot be resumed or synced again, and every attempt is refused with code \
                    SESSION_NOT_RESUMABLE. Send CLOSE only when the person is finished with this piece of work. \
                    mode SUSPEND keeps it resumable with your resume token, within the retention policy: use it \
                    when the conversation pauses, or when you are not sure the person is finished.""")
    public CloseResult close(
            @McpToolParam(description = "The session id edrak.relationship_open returned to you. Never construct or guess one: a session is yours only if open gave it to you.", required = true) String sessionId,
            @McpToolParam(description = "CLOSE or SUSPEND.", required = false) String mode,
            @McpToolParam(description = "Why, in one sentence.", required = false) String reason) {
        var caller = callerResolver.current();
        if ("SUSPEND".equalsIgnoreCase(mode)) {
            var s = service.suspend(sessionId, reason, caller);
            return new CloseResult(s.getPublicId(), s.getState().name(), false, "Suspended; resume with your token.");
        }
        var closed = service.close(sessionId, reason, caller);
        return new CloseResult(closed.session().getPublicId(), closed.session().getState().name(), closed.awaitingSeal(),
                closed.awaitingSeal() ? "Closing: a person at ISC seals the transcript as a source, then the session is "
                        + "CLOSED. It cannot be resumed; read edrak.session_events for it at most once a day to see it end."
                        : "Closed; nothing was said, so there is nothing to seal.");
    }

    @McpTool(name = TOOL_CONTEXT_REFRESH,
            description = """
                    Rebuild the governed context package for your session (the pull form of \
                    context.bootstrap, ARP-001 v1.2 §8; ADR-064). One package, not one per domain: the \
                    Constitution by reference (codes, versions, hash), the capabilities your domains touch, \
                    at most five confirmed experiences relevant to what your session states (or none), and \
                    per domain the ids and names of confirmed knowledge, active policies and decisions, open \
                    contradictions, structural gaps, counts, and the invalidation topics a CONTEXT_UPDATE \
                    event names. It carries contextVersion; present it to edrak.relationship_resume. Ask for \
                    it after a CONTEXT_UPDATE, or whenever you need to be sure; correctness never depends on \
                    polling.""")
    public com.isc.edrak.session.context.DomainContextService.SessionContextPackage contextRefresh(
            @McpToolParam(description = "The session id edrak.relationship_open returned to you. Never construct or guess one: a session is yours only if open gave it to you.", required = true) String sessionId) {
        return service.contextPackages(sessionId, callerResolver.current());
    }

    @McpTool(name = TOOL_IDENTITY,
            description = """
                    EdrakQi's self-definition, whole: its charter, purpose, what it expects of every kind of agent \
                    and what you may expect of it, its faculties, and the definitions of the words it uses. Under \
                    ARP-001 v1.2 open and resume name it by version (identity.version) instead of sending it: call \
                    this once when you do not hold that version, and keep it. Read-only; takes no arguments.""")
    public IdentityResult identity() {
        var self = service.selfDefinition();
        var ref = AgentSessionService.identityRef(self);
        return new IdentityResult(ref.version(), ref.sha256(), self,
                com.isc.edrak.session.context.DomainContextService.definitions());
    }

    @McpTool(name = TOOL_KNOWLEDGE_CONFIRM,
            description = """
                    Confirm a proposed knowledge version on behalf of the human you act for (ARP-001 v1.1 §7.5,                     knowledge.confirm). Works only in a HUMAN_MEDIATED_AGENT session for which that person has                     issued an execution grant with their own credential; their function's authority over the                     proposal's domains is what is checked, and the record names them as validator and you as                     executor. Without a grant this is refused — propose, and let a human decide.""")
    public GovernanceResult knowledgeConfirm(
            @McpToolParam(description = "The session id edrak.relationship_open returned to you. Never construct or guess one: a session is yours only if open gave it to you.", required = true) String sessionId,
            @McpToolParam(description = "Knowledge public id, e.g. KN-00000012.", required = true) String publicId,
            @McpToolParam(description = "The proposed version number.", required = true) Long version,
            @McpToolParam(description = "The reason, in the person's words or yours as their pen.", required = true) String reason) {
        var caller = callerResolver.current();
        var done = com.isc.edrak.session.OriginSession.in(sessionId, () -> governance.confirmKnowledge(sessionId, publicId, version, reason, caller));
        return new GovernanceResult("CONFIRM", publicId, done.result().getVersion(), done.result().getState().name(),
                done.execution().human().function(), caller.subject(), PEN_AND_SIGNATURE);
    }

    @McpTool(name = TOOL_KNOWLEDGE_REJECT,
            description = "Reject a proposed knowledge version on behalf of the human you act for, with the reason (knowledge.reject). Same conditions as knowledge_confirm: a human-mediated session and an execution grant from that person.")
    public GovernanceResult knowledgeReject(
            @McpToolParam(description = "The session id edrak.relationship_open returned to you. Never construct or guess one: a session is yours only if open gave it to you.", required = true) String sessionId,
            @McpToolParam(description = "Knowledge public id.", required = true) String publicId,
            @McpToolParam(description = "The proposed version number.", required = true) Long version,
            @McpToolParam(description = "Why it is rejected.", required = true) String reason) {
        var caller = callerResolver.current();
        var done = com.isc.edrak.session.OriginSession.in(sessionId, () -> governance.rejectKnowledge(sessionId, publicId, version, reason, caller));
        return new GovernanceResult("REJECT", publicId, done.result().getVersion(), done.result().getState().name(),
                done.execution().human().function(), caller.subject(), PEN_AND_SIGNATURE);
    }

    @McpTool(name = TOOL_KNOWLEDGE_DEFER,
            description = """
                    Defer a proposed knowledge version on behalf of the human you act for (knowledge.defer). DEFER is a                     disposition, not a state: the proposal stays PROPOSED, the reason and an optional return date go on                     the record, and salience raises it again when due. Same conditions as knowledge_confirm.""")
    public DeferResult knowledgeDefer(
            @McpToolParam(description = "The session id edrak.relationship_open returned to you. Never construct or guess one: a session is yours only if open gave it to you.", required = true) String sessionId,
            @McpToolParam(description = "Knowledge public id.", required = true) String publicId,
            @McpToolParam(description = "The proposed version number.", required = true) Long version,
            @McpToolParam(description = "Why the decision waits.", required = true) String reason,
            @McpToolParam(description = "When it should come back, ISO-8601; optional.", required = false) String nextReviewAt) {
        var caller = callerResolver.current();
        var d = com.isc.edrak.session.OriginSession.in(sessionId, () -> governance.deferKnowledge(sessionId, publicId, version, reason,
                nextReviewAt == null || nextReviewAt.isBlank() ? null : Instant.parse(nextReviewAt), caller));
        return new DeferResult(publicId, version, "PROPOSED", d.getStatus(), d.getNextReviewAt() == null ? null : d.getNextReviewAt().toString(),
                d.getDecidedByFunction(), PEN_AND_SIGNATURE);
    }

    @McpTool(name = TOOL_CONTRADICTION_RAISE,
            description = """
                    Record that two governed objects cannot both hold as stated (contradiction.raise, ADR-038). This is a                     proposal under your own credential — no grant needed: a CONTRADICTS relationship, PROPOSED, with your                     rationale and evidence (fragment ids or the speaker's verbatim words). An authority acknowledges it;                     resolving it is a separate act. Both sides stay on the record; nothing is overwritten.""")
    public ContradictionResult contradictionRaise(
            @McpToolParam(description = "One side, e.g. KN-00000002.", required = true) String leftPublicId,
            @McpToolParam(description = "The other side, e.g. KN-00000022.", required = true) String rightPublicId,
            @McpToolParam(description = "Why the two cannot both hold as stated.", required = true) String rationale,
            @McpToolParam(description = "Domain codes the contradiction is filed under; they decide who may acknowledge it.", required = false) List<String> domainCodes,
            @McpToolParam(description = "Source fragment ids evidencing it.", required = false) List<String> sourceFragmentIds,
            @McpToolParam(description = "The speaker's verbatim words evidencing it, bound at seal.", required = false) List<String> sourceQuotes) {
        var r = governance.raiseContradiction(leftPublicId, rightPublicId, rationale, domainCodes, sourceFragmentIds, sourceQuotes, callerResolver.current());
        return new ContradictionResult(r.getPublicId(), r.getState().name(), leftPublicId, rightPublicId,
                "Proposed; a function with authority over its domains acknowledges it, and later resolves it.");
    }

    @McpTool(name = TOOL_CONTRADICTION_RESOLVE,
            description = """
                    Resolve an acknowledged contradiction on behalf of the human you act for (contradiction.resolve). Give                     the finding — scope_difference, temporal_change, source_disagreement or true_conflict — the reason, and                     optionally the side that stands. The contradiction is archived with all of it on the record; the                     losing side is not deleted. Same conditions as knowledge_confirm.""")
    public ContradictionResult contradictionResolve(
            @McpToolParam(description = "The session id edrak.relationship_open returned to you. Never construct or guess one: a session is yours only if open gave it to you.", required = true) String sessionId,
            @McpToolParam(description = "The relationship id, e.g. REL-00000013.", required = true) String relationshipPublicId,
            @McpToolParam(description = "scope_difference | temporal_change | source_disagreement | true_conflict", required = false) String finding,
            @McpToolParam(description = "What settled it.", required = true) String reason,
            @McpToolParam(description = "The public id of the side that stands, if one does.", required = false) String survivorPublicId) {
        var r = com.isc.edrak.session.OriginSession.in(sessionId, () -> governance.resolveContradiction(sessionId, relationshipPublicId, finding, reason, survivorPublicId, callerResolver.current()));
        return new ContradictionResult(r.getPublicId(), r.getState().name(), null, null, PEN_AND_SIGNATURE);
    }

    /**
     * A turn's {@code spokenAt}, or null when the agent did not say.
     *
     * <p>{@code Instant.parse} was called bare here, and
     * {@code DateTimeParseException} is a {@code DateTimeException} rather than
     * an {@code IllegalArgumentException}, so no handler claimed it: a
     * mistyped timestamp came back as an unhandled failure instead of a
     * refusal naming the turn. Everything else in this method already refuses
     * by saying which field and what was permitted.
     */
    private static Instant instant(String value, String turnRef) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(value.trim());
        } catch (java.time.format.DateTimeParseException malformed) {
            throw new IllegalArgumentException("Turn " + turnRef + " has spokenAt '" + value
                    + "', which is not an ISO-8601 instant. Expected something like 2026-10-09T09:12:03Z.");
        }
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Enum.valueOf(type, value.trim().toUpperCase());
        } catch (IllegalArgumentException unknown) {
            // Naming the value alone left Labeeb's integrator guessing three
            // times in a row. A refusal that lists what is permitted is the
            // difference between a contract and a lock.
            throw new IllegalArgumentException("Unknown " + field + " '" + value + "'. Permitted: "
                    + java.util.Arrays.stream(type.getEnumConstants()).map(Enum::name)
                            .collect(java.util.stream.Collectors.joining(", ")) + ".");
        }
    }
}
