package com.isc.edrak.api;

import com.isc.edrak.common.Classification;
import com.isc.edrak.security.CallerIdentityResolver;
import com.isc.edrak.session.AgentIdentityEnvelope;
import com.isc.edrak.session.AgentSession;
import com.isc.edrak.session.AgentSessionEvent;
import com.isc.edrak.session.AgentSessionService;
import com.isc.edrak.session.AgentSessionTurn;
import com.isc.edrak.session.EdrakSelfDefinition;
import com.isc.edrak.session.SessionTurn;
import com.isc.edrak.session.delivery.DeliverySinks;
import com.isc.edrak.session.delivery.EdrakEvent;
import com.isc.edrak.session.delivery.SessionDeliveryDispatcher;
import com.isc.edrak.session.delivery.SseSink;
import com.isc.edrak.session.settled.ConversationDigests;
import com.isc.edrak.session.settled.Settled;
import com.isc.edrak.wire.HeardStream;
import com.isc.edrak.wire.WireTap;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.ObjectMapper;
import java.util.concurrent.TimeUnit;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * Agent sessions over REST (ARP-001 v1.1 §11, WP1) — the same service the
 * MCP tools call, so the two surfaces cannot enforce different rules. The
 * console's Sessions tab reads and governs here; agents mostly use the tools.
 */
@RestController
@RequestMapping("/api/v1/sessions")
public class AgentSessionController {

    private final AgentSessionService service;
    private final CallerIdentityResolver callerResolver;
    private final DeliverySinks sinks;
    private final SessionDeliveryDispatcher delivery;
    private final ObjectMapper json;
    private final com.isc.edrak.session.governance.GovernanceInSessionService governance;
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.session.intervention.InterventionTriggers> triggers;
    private final org.springframework.beans.factory.ObjectProvider<WireTap> wire;
    private final org.springframework.beans.factory.ObjectProvider<ConversationDigests> digests;
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.session.nextmove.SyncNextMove> nextMove;
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.withdrawal.ProposalWithdrawals> withdrawals;
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.withdrawal.TestRunWithdrawal> testRuns;

    public AgentSessionController(AgentSessionService service, CallerIdentityResolver callerResolver,
                                  DeliverySinks sinks, SessionDeliveryDispatcher delivery, ObjectMapper json,
                                  com.isc.edrak.session.governance.GovernanceInSessionService governance,
                                  org.springframework.beans.factory.ObjectProvider<com.isc.edrak.session.intervention.InterventionTriggers> triggers,
                                  org.springframework.beans.factory.ObjectProvider<WireTap> wire,
                                  org.springframework.beans.factory.ObjectProvider<ConversationDigests> digests,
                                  org.springframework.beans.factory.ObjectProvider<com.isc.edrak.session.nextmove.SyncNextMove> nextMove,
                                  org.springframework.beans.factory.ObjectProvider<com.isc.edrak.withdrawal.ProposalWithdrawals> withdrawals,
                                  org.springframework.beans.factory.ObjectProvider<com.isc.edrak.withdrawal.TestRunWithdrawal> testRuns) {
        this.withdrawals = withdrawals;
        this.testRuns = testRuns;
        this.digests = digests;
        this.triggers = triggers;
        this.nextMove = nextMove;
        this.wire = wire;
        this.service = service;
        this.callerResolver = callerResolver;
        this.sinks = sinks;
        this.delivery = delivery;
        this.json = json;
        this.governance = governance;
    }

    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.session.nextmove.AgendaTrace> agendaTrace;

    @org.springframework.beans.factory.annotation.Autowired
    void setAgendaTrace(org.springframework.beans.factory.ObjectProvider<com.isc.edrak.session.nextmove.AgendaTrace> agendaTrace) {
        this.agendaTrace = agendaTrace;
    }

    public record GrantRequest(Integer ttlMinutes) {
    }

    public record GrantResponse(String publicId, String session, String humanSubject, String function, String clearance,
                                String issuedAt, String expiresAt, String revokedAt, String revokedReason, int executions, boolean usable) {
        static GrantResponse from(com.isc.edrak.session.governance.SessionExecutionGrant g, String session, java.time.Instant now) {
            return new GrantResponse(g.getPublicId(), session, g.getHumanSubject(), g.getFunction(), g.getClearance().name(),
                    g.getIssuedAt().toString(), g.getExpiresAt().toString(),
                    g.getRevokedAt() == null ? null : g.getRevokedAt().toString(), g.getRevokedReason(), g.getExecutions(),
                    g.getRevokedAt() == null && g.getExpiresAt().isAfter(now));
        }
    }

    /**
     * WP4 §7.5 — the signature: the human this session acts for lets its agent
     * execute governance decisions on their behalf for a while. Issued with
     * the human's own credential; every act is recorded as theirs.
     */
    @PostMapping("/{publicId}/grants")
    @ResponseStatus(HttpStatus.CREATED)
    public GrantResponse grant(@PathVariable String publicId, @RequestBody(required = false) GrantRequest request) {
        var grant = governance.issueGrant(publicId, request == null || request.ttlMinutes() == null ? null
                : java.time.Duration.ofMinutes(request.ttlMinutes()), callerResolver.current());
        return GrantResponse.from(grant, publicId, java.time.Instant.now());
    }

    @GetMapping("/{publicId}/grants")
    public List<GrantResponse> grants(@PathVariable String publicId) {
        var now = java.time.Instant.now();
        return governance.grantsOf(publicId, callerResolver.current()).stream().map(g -> GrantResponse.from(g, publicId, now)).toList();
    }

    @PostMapping("/grants/{grantId}/revoke")
    public GrantResponse revokeGrant(@PathVariable String grantId, @RequestBody(required = false) ReasonRequest request) {
        var grant = governance.revokeGrant(grantId, request == null ? null : request.reason(), callerResolver.current());
        return GrantResponse.from(grant, null, java.time.Instant.now());
    }

    /** How long an SSE stream stays open before the client is expected to reconnect (§13 resume). */
    static final long STREAM_TIMEOUT_MS = 30 * 60 * 1000L;

    /** The stream's name on the wire: the route it was opened on, as Track R names REST rows. */
    static final String STREAM_ROUTE = "GET /api/v1/sessions/{publicId}/stream";

    /** {@code continuesSession} / {@code continuesExperience}: what this conversation continues, both optional (ADR-104). */
    public record OpenRequest(@NotNull AgentIdentityEnvelope agentIdentity, Map<String, Object> sessionContext, String purpose,
                              String continuesSession, String continuesExperience) {
    }

    /** {@code identity}: under ARP-001 v1.2 the self-definition by reference, and {@code edrakqiIdentity} null (ADR-094). */
    public record OpenedResponse(SessionResponse session, String resumeToken, EdrakSelfDefinition edrakqiIdentity,
                                 Map<String, Object> sessionContext,
                                 com.isc.edrak.session.AgentSessionService.IdentityRef identity,
                                 Map<String, Object> continues, Settled settled) {
    }

    /** {@code contextVersion}: the context_version the agent holds; optional (ADR-064). Named apart from the directed session's ResumeRequest, which has no such field, so the published schemas do not merge. */
    public record SessionResumeRequest(String resumeToken, Long lastAckSequence, String contextVersion) {
    }

    /**
     * {@code edrakqiIdentity} and {@code sessionContext} only when {@code contextChanged} (ADR-064); {@code settled},
     * what the conversation has already settled, always (owner, 19 October 2026).
     */
    public record ResumedResponse(SessionResponse session, EdrakSelfDefinition edrakqiIdentity,
                                  List<EventResponse> missedEvents, long resyncBoundary, Map<String, Object> sessionContext,
                                  String contextVersion, boolean contextChanged,
                                  com.isc.edrak.session.AgentSessionService.ReplayCursor cursor, String note,
                                  Settled settled, com.isc.edrak.session.AgentSessionService.IdentityRef identity) {
    }

    public record SyncRequest(List<SyncTurn> turns) {
    }

    /**
     * A turn as an agent may report it.
     *
     * <p>Deliberately not {@link SessionTurn}: that carries {@code composedBy},
     * which records that EdrakQi wrote a sentence and the speaker only selected
     * it. EdrakQi observes that about its own offer; it is not a claim an agent
     * can make about somebody's words, and a caller able to set it could mark
     * real testimony as composed and take it out of the evidence a seal binds.
     * The same holds for {@code speakerPrincipalRef} (ADR-049 amendment 2): an
     * agent able to set it could make its conversation read as held with any
     * person, and so show it in that person's own conversations.
     * Keeping it off this record keeps it out of the published contract too,
     * rather than documenting a field that is accepted and then ignored.
     */
    public record SyncTurn(String turnRef, com.isc.edrak.session.TurnRole role, String speakerFunction,
                           String text, java.time.Instant spokenAt) {
    }

    /**
     * The receipt; {@code digestVersion} of what the conversation settled, {@code settled} only when it changed since
     * handed over; and EdrakQi's turn ({@code edrakqi}): its next move, as {@code edrak.relationship_sync} answers it.
     */
    public record SyncedResponse(SessionResponse session, int recorded, int ignored, int totalTurns, String digestVersion,
                                 Settled settled, com.isc.edrak.session.nextmove.EdrakQiTurn edrakqi) {
    }

    public record AckRequest(long sequence) {
    }

    public record ReasonRequest(String reason) {
    }

    public record SealRequest(Classification classification) {
    }

    public record SealedResponse(SessionResponse session, String sourcePublicId, int statements,
                                 int citationsResolved, int citationsConsidered,
                                 List<String> citationsUnresolved) {
    }

    public record SessionResponse(String publicId, String agentId, String agentClass, String agentVersion,
                                  List<String> domainScope, List<String> functionalScope, String actingForType,
                                  String actingForId, String tenantContext, String protocolVersion, String channel,
                                  boolean resumeSupported, String function, String clearance, List<String> scopes,
                                  String state, String purpose, Map<String, Object> context, long lastAckSequence,
                                  long nextSequence, String openedAt, String lastActivityAt, String suspendedAt,
                                  String closedAt, String closeReason, boolean sealed, String suspendReason,
                                  String lastReconnectedAt, boolean awaitingSeal, boolean discarded,
                                  String discardedAt, String discardedBy, String discardReason, boolean testRun,
                                  String testRunAt, String testRunBy, String testRunReason,
                                  com.isc.edrak.session.attribution.SessionAttribution attribution) {
        static SessionResponse from(AgentSession s) {
            return from(s, null);
        }

        /**
         * {@code attribution}: whose testimony a business agent's session is (ADR-097), on the session read and the
         * list; null for every other session and on the other answers.
         */
        static SessionResponse from(AgentSession s, com.isc.edrak.session.attribution.SessionAttribution attribution) {
            return new SessionResponse(s.getPublicId(), s.getAgentId(), s.getAgentClass().name(), s.getAgentVersion(),
                    s.getDomainScope(), s.getFunctionalScope(), s.getActingForType().name(), s.getActingForId(),
                    s.getTenantContext(), s.getProtocolVersion(), s.getChannel().name(), s.isResumeSupported(),
                    s.getFunction(), s.getClearance().name(), s.getScopes(), s.getState().name(), s.getPurpose(),
                    s.getContext(), s.getLastAckSequence(), s.getNextSequence(), s.getOpenedAt().toString(),
                    s.getLastActivityAt().toString(), str(s.getSuspendedAt()), str(s.getClosedAt()), s.getCloseReason(),
                    s.getSealedArtifactId() != null, s.getSuspendReason(), str(s.getLastReconnectedAt()),
                    s.isAwaitingSeal(), s.isDiscarded(), str(s.getDiscardedAt()), s.getDiscardedBy(),
                    s.getDiscardReason(), s.isTestRun(), str(s.getTestRunAt()), s.getTestRunBy(),
                    s.getTestRunReason(), attribution);
        }

        private static String str(Object o) {
            return o == null ? null : o.toString();
        }
    }

    /**
     * @param testimony for a HUMAN turn, {@code FIRST_HAND} when the person put
     *                  it on the record while signed in, {@code RELAYED} when
     *                  an agent did; null for an AGENT turn
     * @param relayedBy the agent that relayed a HUMAN turn, when one did
     */
    public record TurnResponse(int sequence, String turnRef, String role, String speakerFunction, String text,
                               String spokenAt, String testimony, String relayedBy) {
        static TurnResponse from(AgentSessionTurn t) {
            var human = t.getRole() == com.isc.edrak.session.TurnRole.HUMAN;
            return new TurnResponse(t.getSequence(), t.getTurnRef(), t.getRole().name(), t.getSpeakerFunction(),
                    t.getText(), t.getSpokenAt().toString(),
                    human ? (t.isFirstHand() ? "FIRST_HAND" : "RELAYED") : null,
                    human ? t.getRelayedBy() : null);
        }
    }

    public record EventResponse(String eventId, long sequence, String eventType, String correlationId,
                                Map<String, Object> payload, String governanceState, List<String> provenanceRefs,
                                boolean requiresAck, String createdAt, String acknowledgedAt) {
        /** The event as the session's agent is sent it: an EDRAKQI_TURN as its protocol reads (TurnPayloads). */
        static EventResponse from(AgentSessionEvent e, String protocolVersion) {
            return new EventResponse(e.getId().toString(), e.getSequence(), e.getEventType().name(), e.getCorrelationId(),
                    com.isc.edrak.session.TurnPayloads.forAgent(e, protocolVersion), e.getGovernanceState(), e.getProvenanceRefs(), e.isRequiresAck(),
                    e.getCreatedAt().toString(), e.getAcknowledgedAt() == null ? null : e.getAcknowledgedAt().toString());
        }
    }

    @GetMapping("/self")
    public EdrakSelfDefinition self() {
        return service.selfDefinition();
    }

    @GetMapping
    public List<SessionResponse> list() {
        var caller = callerResolver.current();
        var list = service.list(caller);
        var attributed = attributionsOf(list.stream().filter(s -> s.getAgentClass()
                == com.isc.edrak.session.AgentClass.BUSINESS_AGENT).map(AgentSession::getPublicId).toList(), caller);
        return list.stream().map(s -> SessionResponse.from(s, attributed.get(s.getPublicId()))).toList();
    }

    @GetMapping("/{publicId}")
    public SessionResponse get(@PathVariable String publicId) {
        var caller = callerResolver.current();
        var session = service.get(publicId, caller);
        return SessionResponse.from(session, session.getAgentClass() == com.isc.edrak.session.AgentClass.BUSINESS_AGENT
                ? attributionsOf(List.of(session.getPublicId()), caller).get(session.getPublicId()) : null);
    }

    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.session.attribution.SessionAttributions> attributions;

    @org.springframework.beans.factory.annotation.Autowired
    void setAttributions(org.springframework.beans.factory.ObjectProvider<com.isc.edrak.session.attribution.SessionAttributions> attributions) {
        this.attributions = attributions;
    }

    /** Each business agent's session's attribution; as an agent may read it when the caller is one (ADR-097). */
    private Map<String, com.isc.edrak.session.attribution.SessionAttribution> attributionsOf(List<String> ids,
                                                                                            com.isc.edrak.security.CallerIdentity caller) {
        var register = attributions == null ? null : attributions.getIfAvailable();
        if (register == null || ids.isEmpty()) {
            return Map.of();
        }
        var found = register.of(ids);
        if (!caller.isAgent()) {
            return found;
        }
        var out = new java.util.LinkedHashMap<String, com.isc.edrak.session.attribution.SessionAttribution>();
        found.forEach((k, v) -> out.put(k, v.forAgent()));
        return out;
    }

    /**
     * Whose testimony each business agent's session is (ADR-097; audit backlog item 12): TEST, EXPERT (a person,
     * and whether they are a named expert of the session's areas) or UNATTRIBUTED, newest first, with the counts of
     * each. {@code agent} narrows to one agent (nawaar), {@code state} to one status. For a person holding
     * {@code edrak.validate}.
     */
    @GetMapping("/attribution")
    public com.isc.edrak.session.attribution.SessionAttributions.AttributionListing attribution(
            @RequestParam(name = "agent", required = false) String agent,
            @RequestParam(name = "state", required = false) String state) {
        return attributions.getObject().list(agent, state, callerResolver.current());
    }

    /**
     * {@code kind} TEST or EXPERT; {@code personSub} (and optionally {@code personName}) for EXPERT; {@code reason}
     * always.
     */
    public record AttributionRequest(String kind, String personSub, String personName, String reason) {
    }

    /**
     * A person says whose testimony a business agent's session is (ADR-097): TEST marks it an integration test
     * (ADR-082) and offers, never runs, the withdrawal of what it proposed ({@code withdrawalOffer}, carried out with
     * {@code POST /api/v1/sessions/{id}/test-run}); EXPERT names a person EdrakQi knows. By a person holding
     * {@code edrak.validate}; an agent is refused. Audited {@code SESSION_ATTRIBUTED}.
     */
    @PostMapping("/{publicId}/attribution")
    public com.isc.edrak.session.attribution.SessionAttributions.SessionAttributed attribute(
            @PathVariable String publicId, @RequestBody AttributionRequest request) {
        return attributions.getObject().attribute(publicId, request == null ? null : request.kind(),
                request == null ? null : request.personSub(), request == null ? null : request.personName(),
                request == null ? null : request.reason(), callerResolver.current());
    }

    @GetMapping("/{publicId}/turns")
    public List<TurnResponse> turns(@PathVariable String publicId) {
        return service.turns(publicId, callerResolver.current()).stream().map(TurnResponse::from).toList();
    }

    /**
     * What the person took back in this conversation (ADR-081): every proposal its agent withdrew or superseded here,
     * with the reason and the person's words and the turns they were spoken in, oldest first — so a reader of the
     * transcript can mark "taken back here" on those turns. Read under the rule that reads the turns.
     */
    @GetMapping("/{publicId}/withdrawals")
    public List<com.isc.edrak.withdrawal.ProposalWithdrawals.InSession> withdrawals(@PathVariable String publicId) {
        var session = service.get(publicId, callerResolver.current());
        var register = withdrawals.getIfAvailable();
        return register == null ? List.of() : register.inSession(session.getPublicId());
    }

    /**
     * What the conversation has already settled (owner, 19 October 2026): the agent's questions with the person's
     * answers, verbatim, what was left undecided, contradictions and the last open question, as the caller's clearance
     * may read it. Read by the agent that holds the session and by validators (the console's Agent conversations);
     * reading it hands nothing over to the agent. 404 when the session is not a relationship conversation.
     */
    @GetMapping("/{publicId}/settled")
    public Settled settled(@PathVariable String publicId) {
        var caller = callerResolver.current();
        var session = service.get(publicId, caller);
        var keeper = digests.getIfAvailable();
        var settled = keeper == null ? null : keeper.settled(session, caller.clearance(), true);
        if (settled == null) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.NOT_FOUND,
                    "No digest is kept for " + publicId + ": it is not a relationship conversation, or keeping "
                            + "digests is switched off (EDRAK_SETTLED_ENABLED).");
        }
        return settled;
    }

    /**
     * The agenda trace (audit backlog item 6, 3 November 2026): each agenda EdrakQi recorded in the conversation, in
     * order, with its version, the one it replaced, and what caused each of its moves — so why the moves changed is
     * read, not inferred by diffing one {@code EDRAKQI_TURN} against the next. {@code from} is the first agenda
     * version to return (1 by default), {@code limit} how many (at most and by default 200), oldest first. An agenda recorded before
     * moves carried their causes is {@code derived}: numbered by its place, its causes null. Read by a person under the
     * rule that reads the session's events; never by an agent, its own included: the trace numbers agendas by their
     * place, which is not what {@code agendaVersion} means on the agent's wire, and it shows the retirements EdrakQi
     * keeps to itself (independent review, 3 November 2026).
     */
    @GetMapping("/{publicId}/agenda-trace")
    public com.isc.edrak.session.nextmove.AgendaTrace.Trace agendaTrace(@PathVariable String publicId,
                                                                        @RequestParam(defaultValue = "1") long from,
                                                                        @RequestParam(defaultValue = "200") int limit) {
        var caller = callerResolver.current();
        if (caller.isAgent()) {
            throw new com.isc.edrak.governance.RefusedException("TRACE_IS_FOR_PEOPLE", 403,
                    "The agenda trace is read by a person reviewing the conversation, not by an agent.",
                    "Read the session's events; they carry what the protocol gives you.");
        }
        var session = service.get(publicId, caller);
        var trace = agendaTrace == null ? null : agendaTrace.getIfAvailable();
        return trace == null ? new com.isc.edrak.session.nextmove.AgendaTrace.Trace(session.getPublicId(), List.of())
                : trace.of(session, from, limit);
    }

    @GetMapping("/{publicId}/events")
    public List<EventResponse> events(@PathVariable String publicId, @RequestParam(defaultValue = "0") long after) {
        var caller = callerResolver.current();
        var protocol = service.get(publicId, caller).getProtocolVersion();
        return service.events(publicId, after, caller).stream().map(e -> EventResponse.from(e, protocol)).toList();
    }

    /**
     * The session-bound SSE channel of ARP-001 v1.1 §12 (ruling 3, fallback).
     * Replays every event after {@code after} from the log, then streams what
     * follows, in order, with a keep-alive comment every fifteen seconds.
     * Reconnect with the last sequence received and nothing is missed or
     * duplicated (scenario A11).
     *
     * <p>An agent's stream is heard on the wire (ADR-073): its opening, every
     * frame as written, replayed or live, and its close with the keep-alives
     * counted. A person's is not; the console watches through SessionWatch.
     */
    @GetMapping(value = "/{publicId}/stream", produces = "text/event-stream")
    public SseEmitter stream(@PathVariable String publicId, @RequestParam(defaultValue = "0") long after) {
        var caller = callerResolver.current();
        var session = service.get(publicId, caller);
        var emitter = new SseEmitter(STREAM_TIMEOUT_MS);
        var heard = HeardStream.of(wire.getIfAvailable(), WireTap.Channel.SSE, STREAM_ROUTE, caller,
                session.getPublicId(), null).opened(emitter, Map.of("after", after));
        var sink = new SseSink(emitter, json, heard);
        Runnable detach = () -> sinks.detach(session.getPublicId(), sink);
        emitter.onCompletion(detach);
        emitter.onTimeout(detach);
        emitter.onError(e -> detach.run());
        // Replay first, from the record; then attach, so nothing written in between is missed —
        // the actor flushes its pending set on attach and never re-sends below what was replayed.
        long last = after;
        for (var event : service.events(publicId, after, caller)) {
            if (!sink.send(EdrakEvent.of(session.getPublicId(), event, session.getProtocolVersion()))) {
                return emitter;
            }
            last = event.getSequence();
        }
        sinks.attach(session.getPublicId(), sink);
        delivery.acknowledgedForReplay(session.getPublicId(), last);
        delivery.sinkAttached(session.getPublicId());
        return emitter;
    }

    /** The §8.1 context package for the session, rebuilt from the record on request (WP5; ADR-064). */
    @GetMapping("/{publicId}/context/package")
    public com.isc.edrak.session.context.DomainContextService.SessionContextPackage contextPackage(@PathVariable String publicId) {
        return service.contextPackages(publicId, callerResolver.current());
    }

    /**
     * What the delivery layer holds for a session right now: sinks by channel, events pending.
     * {@code lastDelivered} is the last event written to a live channel, not one the agent is known to
     * have: a push can be written into a dead connection. Receipt is {@code lastAcknowledged}, and the
     * events a resume or an events read carried (ADR-073).
     */
    @GetMapping("/{publicId}/delivery")
    public Map<String, Object> deliveryStatus(@PathVariable String publicId) throws Exception {
        var session = service.get(publicId, callerResolver.current());
        var status = delivery.status(session.getPublicId()).toCompletableFuture().get(3, TimeUnit.SECONDS);
        return Map.of("sessionId", session.getPublicId(), "channels", sinks.channelsOf(session.getPublicId()),
                "pending", status.pending(), "lastDelivered", status.lastDelivered(),
                "lastAcknowledged", session.getLastAckSequence(), "nextSequence", session.getNextSequence());
    }

    @PostMapping("/open")
    @ResponseStatus(HttpStatus.CREATED)
    public OpenedResponse open(@Valid @RequestBody OpenRequest request) {
        var opened = service.open(request.agentIdentity(), request.sessionContext(), request.purpose(), callerResolver.current(),
                callerResolver.currentAgentClaims(), new com.isc.edrak.session.continuity.Continuation.Continues(
                        request.continuesSession(), request.continuesExperience()));
        var continued = com.isc.edrak.session.SessionMcpTools.continuedAt(opened.session(), digests.getIfAvailable());
        return new OpenedResponse(SessionResponse.from(opened.session()), opened.resumeToken(), opened.self(), opened.bootstrap(),
                opened.identity(), continued.continues(), continued.settled());
    }

    @PostMapping("/{publicId}/resume")
    public ResumedResponse resume(@PathVariable String publicId, @RequestBody SessionResumeRequest request) {
        var resumed = service.resume(publicId, request.resumeToken(),
                request.lastAckSequence() == null ? 0 : request.lastAckSequence(), request.contextVersion(),
                callerResolver.current());
        return new ResumedResponse(SessionResponse.from(resumed.session()), resumed.self(),
                resumed.missed().stream()
                        .map(e -> EventResponse.from(e, resumed.session().getProtocolVersion())).toList(), resumed.resyncBoundary(), resumed.bootstrap(),
                resumed.contextVersion(), resumed.contextChanged(), resumed.cursor(),
                com.isc.edrak.session.SessionMcpTools.resumeNote(resumed),
                digests.getIfAvailable() == null ? null : Settled.forProtocol(
                        digests.getIfAvailable().atResume(resumed.session()), resumed.session().getProtocolVersion()),
                resumed.identity());
    }

    /** Turns, as the agent holding the conversation reports them. See {@link SyncTurn}. */
    @PostMapping("/{publicId}/sync")
    public SyncedResponse sync(@PathVariable String publicId, @RequestBody SyncRequest request) {
        var caller = callerResolver.current();
        var turns = request.turns() == null ? List.<SessionTurn>of() : request.turns().stream()
                // No speaker reference from the agent (ADR-049 amendment 2): who a turn is attributed to decides whose
                // own conversations it shows in, so only EdrakQi sets it, from a link the person made. The MCP sync
                // never took one either.
                .map(t -> new SessionTurn(t.turnRef(), t.role(), t.speakerFunction(), null, t.text(), t.spokenAt()))
                .toList();
        var synced = service.sync(publicId, turns, caller);
        triggers.ifAvailable(t -> t.onTurnsSynced(synced.session(), synced.recordedTurns(), caller));
        var digest = digests.getIfAvailable() == null ? ConversationDigests.AtSync.NONE
                : digests.getIfAvailable().atSync(synced.session());
        var next = nextMove.getIfAvailable();
        return new SyncedResponse(SessionResponse.from(synced.session()), synced.recorded(), synced.ignored(),
                synced.totalTurns(), digest.digestVersion(),
                Settled.forProtocol(digest.settled(), synced.session().getProtocolVersion()),
                next == null ? null : next.afterSync(synced.session()));
    }

    @PostMapping("/{publicId}/ack")
    public SessionResponse ack(@PathVariable String publicId, @RequestBody AckRequest request) {
        return SessionResponse.from(service.acknowledge(publicId, request.sequence(), callerResolver.current()));
    }

    @PostMapping("/{publicId}/context")
    public SessionResponse context(@PathVariable String publicId, @RequestBody Map<String, Object> patch) {
        return SessionResponse.from(service.updateContext(publicId, patch, callerResolver.current()));
    }

    @PostMapping("/{publicId}/suspend")
    public SessionResponse suspend(@PathVariable String publicId, @RequestBody(required = false) ReasonRequest request) {
        return SessionResponse.from(service.suspend(publicId, request == null ? null : request.reason(), callerResolver.current()));
    }

    @PostMapping("/{publicId}/close")
    public Map<String, Object> close(@PathVariable String publicId, @RequestBody(required = false) ReasonRequest request) {
        var closed = service.close(publicId, request == null ? null : request.reason(), callerResolver.current());
        return Map.of("session", SessionResponse.from(closed.session()), "awaitingSeal", closed.awaitingSeal());
    }

    /**
     * What sealing this conversation would do, before anyone does it.
     *
     * <p>A seal binds the quotes it finds and leaves the rest pending. It once
     * judged them — the record would say nobody had been shown to have said
     * those words, and no later seal reconsidered them — and this endpoint was
     * built so that nobody discovered that from a count in a toast afterwards.
     * Binding is the thing to read now: whole-quote containment is not an
     * identifying function, and a citation attached to the wrong statement
     * reads as verified provenance. So this names the statement each quote
     * would be bound to, first. It writes nothing and may be called freely.
     *
     * <p>It reads through the same plan and the same matcher the seal uses, so
     * it cannot describe a different act.
     */
    @GetMapping("/{publicId}/seal-preview")
    public SealPreviewResponse sealPreview(@PathVariable String publicId) {
        var caller = callerResolver.current();
        var foresight = service.foreseeSeal(publicId, caller);
        var byVerdict = foresight.stream().collect(java.util.stream.Collectors.groupingBy(
                com.isc.edrak.provenance.CitationService.Foresight::verdict,
                java.util.stream.Collectors.counting()));
        return new SealPreviewResponse(publicId,
                byVerdict.getOrDefault(com.isc.edrak.provenance.CitationService.Verdict.WILL_RESOLVE, 0L),
                byVerdict.getOrDefault(com.isc.edrak.provenance.CitationService.Verdict.WILL_NOT_RESOLVE, 0L),
                byVerdict.getOrDefault(com.isc.edrak.provenance.CitationService.Verdict.OUTSIDE_THIS_WINDOW, 0L),
                byVerdict.getOrDefault(com.isc.edrak.provenance.CitationService.Verdict.ALREADY_JUDGED, 0L),
                foresight);
    }

    /** Counts first, so the shape of the consequence is readable before the list. */
    public record SealPreviewResponse(String session, long willResolve, long willNotResolve,
                                      long outsideThisWindow, long alreadyJudged,
                                      List<com.isc.edrak.provenance.CitationService.Foresight> quotes) {
    }

    @PostMapping("/{publicId}/seal")
    public SealedResponse seal(@PathVariable String publicId, @RequestBody(required = false) SealRequest request) {
        var caller = callerResolver.current();
        var sealed = service.seal(publicId, request == null ? null : request.classification(), caller);
        return new SealedResponse(SessionResponse.from(service.get(publicId, caller)), sealed.conversation().getPublicId(),
                sealed.statements().size(), sealed.citationsResolved(),
                sealed.citationsConsidered(), sealed.citationsUnresolved());
    }

    /**
     * Ends a conversation without sealing it (V111): a test session, or one
     * that was never testimony. A validator's act, as a seal is, with the
     * reason required. The session is CLOSED and marked discarded; its turns
     * are kept for the audit and it never becomes a source.
     */
    @PostMapping("/{publicId}/discard")
    public SessionResponse discard(@PathVariable String publicId, @Valid @RequestBody DiscardRequest request) {
        return SessionResponse.from(service.discard(publicId, request.reason(), callerResolver.current()));
    }

    /** Why this conversation is not testimony; required, and kept on the session and the audit row. */
    public record DiscardRequest(@jakarta.validation.constraints.NotBlank String reason) {
    }

    /**
     * What withdrawing this conversation as a test run would do (ADR-082): per
     * kind, how many of its proposals still wait and would be withdrawn, and
     * how many a person already decided and would stay. Writes nothing.
     */
    @GetMapping("/{publicId}/test-run")
    public com.isc.edrak.withdrawal.TestRunWithdrawal.Outcome testRunPreview(@PathVariable String publicId) {
        return testRuns.getObject().preview(publicId, callerResolver.current());
    }

    /**
     * Withdraws this conversation as a test run (ADR-082): a validator's act,
     * with the reason required. The session is marked a test run, sealed or
     * not, and closed if open, so it is never a source or demand again; every
     * proposal it brought that still waits is WITHDRAWN (pain links archived).
     * All of it in one transaction. What a person decided stays decided.
     */
    @PostMapping("/{publicId}/test-run")
    public com.isc.edrak.withdrawal.TestRunWithdrawal.Outcome withdrawTestRun(@PathVariable String publicId,
                                                                             @Valid @RequestBody DiscardRequest request) {
        return testRuns.getObject().withdraw(publicId, request.reason(), callerResolver.current());
    }

    /**
     * Seals several conversations, one person's act over a list they were
     * shown (fix 5). Production held 171 sessions waiting for a seal on
     * 17 October 2026 and none had ever been sealed: the act existed only one
     * session at a time. This is the same act repeated, never a new one —
     * each session goes through {@link AgentSessionService#seal} in its own
     * transaction, with the same validator check, the same plan, the same
     * audit row — so one that cannot be sealed is reported and the rest are
     * not held back by it. Only the sessions named are touched; nothing is
     * selected for the person.
     */
    @PostMapping("/seals")
    public SealsResponse sealMany(@Valid @RequestBody SealsRequest request) {
        var caller = callerResolver.current();
        var ids = request.sessions().stream().filter(java.util.Objects::nonNull).map(String::strip)
                .filter(id -> !id.isEmpty()).distinct().toList();
        if (ids.size() > MAX_SEALS) {
            throw new IllegalArgumentException("At most " + MAX_SEALS + " sessions are sealed in one act; "
                    + ids.size() + " were named.");
        }
        var results = new java.util.ArrayList<SealOutcome>();
        for (var id : ids) {
            try {
                var sealed = service.seal(id, request.classification(), caller);
                results.add(new SealOutcome(id, true, sealed.conversation().getPublicId(), sealed.statements().size(),
                        sealed.citationsResolved(), sealed.citationsUnresolved().size(), null));
            } catch (com.isc.edrak.governance.NotAuthorizedException refused) {
                // Not this person's act at all: the first refusal answers for every one.
                throw refused;
            } catch (RuntimeException failed) {
                results.add(new SealOutcome(id, false, null, 0, 0, 0, failed.getMessage()));
            }
        }
        var sealedCount = (int) results.stream().filter(SealOutcome::sealed).count();
        return new SealsResponse(ids.size(), sealedCount, ids.size() - sealedCount, results);
    }

    static final int MAX_SEALS = 200;

    /** The sessions the person read and chose to seal, and the classification for every one (default INTERNAL). */
    public record SealsRequest(@NotNull List<String> sessions, Classification classification) {
    }

    public record SealOutcome(String session, boolean sealed, String sourcePublicId, int statements,
                              int citationsResolved, int citationsUnresolved, String refusal) {
    }

    public record SealsResponse(int named, int sealed, int notSealed, List<SealOutcome> results) {
    }
}
