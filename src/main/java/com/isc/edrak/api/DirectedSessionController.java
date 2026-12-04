package com.isc.edrak.api;

import com.isc.edrak.certification.CertificationService;
import com.isc.edrak.common.Classification;
import com.isc.edrak.directed.DirectedState;
import com.isc.edrak.directed.DirectedSession;
import com.isc.edrak.directed.DirectedSessionService;
import com.isc.edrak.directed.DirectedSseSink;
import com.isc.edrak.directed.UtteranceLine;
import com.isc.edrak.objective.ExitCriteria;
import com.isc.edrak.security.CallerIdentityResolver;
import com.isc.edrak.session.AgentIdentityEnvelope;
import com.isc.edrak.session.AgentSessionService;
import com.isc.edrak.session.delivery.DeliverySinks;
import com.isc.edrak.session.delivery.EdrakEvent;
import com.isc.edrak.session.delivery.SessionDeliveryDispatcher;
import com.isc.edrak.wire.HeardStream;
import com.isc.edrak.wire.WireTap;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Directed sessions (BAIP-001 §7, §9, §10, §11; ADR-055): a profile of
 * relationship sessions in which EdrakQi drives every turn.
 *
 * <table>
 *   <tr><td>POST /api/v1/directed-sessions</td><td>open under an APPROVED objective, acknowledging the EOC hash</td></tr>
 *   <tr><td>POST /{id}/utterances</td><td>the utterance stream in: JSON lines, partial and final, idempotent by turnRef</td></tr>
 *   <tr><td>GET /{id}/stream</td><td>the event stream out: SSE, {@code Last-Event-ID} resumes</td></tr>
 *   <tr><td>POST /{id}/resume · /close · /withdraw</td><td>the lifecycle of §10.2</td></tr>
 *   <tr><td>POST /{id}/seal</td><td>a validator seals the transcript with the map</td></tr>
 *   <tr><td>POST /agents/{agentId}/restore</td><td>a person restores an agent's right to drive (EOC-001 art. 14)</td></tr>
 * </table>
 */
@RestController
@RequestMapping("/api/v1/directed-sessions")
public class DirectedSessionController {

    private final DirectedSessionService service;
    private final AgentSessionService sessions;
    private final CallerIdentityResolver callerResolver;
    private final DeliverySinks sinks;
    private final SessionDeliveryDispatcher delivery;
    private final ObjectMapper json;
    private final org.springframework.beans.factory.ObjectProvider<CertificationService> certifications;
    private final org.springframework.beans.factory.ObjectProvider<WireTap> wire;

    /** The stream's name on the wire: the route it was opened on. */
    static final String STREAM_ROUTE = "GET /api/v1/directed-sessions/{publicId}/stream";

    public DirectedSessionController(DirectedSessionService service, AgentSessionService sessions,
                                     CallerIdentityResolver callerResolver, DeliverySinks sinks,
                                     SessionDeliveryDispatcher delivery, ObjectMapper json,
                                     org.springframework.beans.factory.ObjectProvider<CertificationService> certifications,
                                     org.springframework.beans.factory.ObjectProvider<WireTap> wire) {
        this.certifications = certifications;
        this.wire = wire;
        this.service = service;
        this.sessions = sessions;
        this.callerResolver = callerResolver;
        this.sinks = sinks;
        this.delivery = delivery;
        this.json = json;
    }

    /**
     * §11 step 4.
     *
     * @param objective  {@code OBJ-…}, APPROVED or ACTIVE
     * @param eocSha256  the sha256 of {@code GET /api/v1/constitution/operating} the agent acknowledges
     * @param channel    SSE or MCP. With MCP, bind the stream by calling {@code edrak.relationship_resume} with the
     *                   session id and resume token; events then arrive as {@code notifications/edrak/directive}
     */
    public record OpenRequest(String objective, Integer objectiveVersion, String eocSha256, Expert expert,
                              String channel, AgentIdentityEnvelope agentIdentity, Map<String, Object> sessionContext,
                              String purpose) {
    }

    /**
     * @param key optional: the agent's own key for this expert, a pseudonym and never a name (EOC-001 art. 10).
     *            Demand is counted by expert (D-10); a session without a key counts as its own expert (ADR-057)
     */
    public record Expert(String function, String language, String key) {
    }

    public record OpenedResponse(DirectedSessionResponse session, String resumeToken, String consent, String stream,
                                 String utterances, Map<String, Object> objective, Map<String, Object> constitution) {
    }

    public record DirectedSessionResponse(String sessionId, String profile, String agentId, String objective,
                                          String state, String relationshipState, String consent,
                                          String consentTurnRef, String eoc, String eocSha256,
                                          String expertFunction, String expertLanguage, String channel,
                                          int expertTurns, int directivesIssued, int adherenceBreaches,
                                          long mapVersion, String mapSha256, Map<String, Object> outstandingDirective,
                                          Map<String, Object> agenda, String openedAt, String activatedAt,
                                          String closedAt, String sealedAt, String sealedSource, String withdrawnAt,
                                          String endReason, boolean certified, String admission,
                                          String certificationRef, String agentVersion, String pausedAt) {
        static DirectedSessionResponse from(DirectedSession d, String relationshipState) {
            return new DirectedSessionResponse(d.getSessionPublicId(), d.getProfile(), d.getAgentId(),
                    d.getObjectiveRef() + "@" + d.getObjectiveVersion(), d.getState().name(), relationshipState,
                    d.getConsent().name(), d.getConsentTurnRef(), d.getEocRef(), d.getEocSha256(),
                    d.getExpertFunction(), d.getExpertLanguage(), d.getChannel(), d.getExpertTurns(),
                    d.getDirectivesIssued(), d.getAdherenceBreaches(), d.getMapVersion(), d.getMapSha256(),
                    d.getOutstandingDirective(), d.getAgenda(), str(d.getOpenedAt()), str(d.getActivatedAt()),
                    str(d.getClosedAt()), str(d.getSealedAt()), d.getSealedSource(), str(d.getWithdrawnAt()),
                    d.getEndReason(), d.isCertified(), d.getAdmission(), d.getCertificationRef(), d.getAgentVersion(),
                    str(d.getPausedAt()));
        }
    }

    /** An agent whose right to drive is suspended (EOC-001 art. 14 (4)), waiting for a person's review. */
    public record SuspensionResponse(String agentId, String sessionId, int breaches, String reason, String suspendedAt) {
    }

    /** D-6: a person reviewed a consent-withdrawal flag. */
    public record FlagReviewRequest(String object, String note) {
    }

    public record DetailResponse(DirectedSessionResponse session, List<ExitCriteria.Verdict> criteria,
                                 List<Map<String, Object>> withheld, List<Map<String, Object>> consentFlags) {
    }

    public record MapResponse(String sessionId, long version, String sha256, Map<String, Object> map,
                              List<ExitCriteria.Verdict> criteria) {
    }

    public record UtterancesResponse(String sessionId, String state, int lines,
                                     List<DirectedSessionService.LineResult> results) {
    }

    public record ResumeRequest(String resumeToken, Long lastAckSequence) {
    }

    public record ReasonRequest(String reason) {
    }

    public record SealRequest(Classification classification) {
    }

    public record SealedResponse(DirectedSessionResponse session, String sourcePublicId, int statements,
                                 int citationsResolved) {
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public OpenedResponse open(@RequestBody OpenRequest request) {
        var caller = callerResolver.current();
        var opened = service.open(new DirectedSessionService.OpenCommand(request.objective(), request.objectiveVersion(),
                request.eocSha256(), request.expert() == null ? null : request.expert().function(),
                request.expert() == null ? null : request.expert().language(), request.channel(),
                request.agentIdentity(), request.sessionContext(), request.purpose(),
                request.expert() == null ? null : request.expert().key()), caller,
                callerResolver.currentAgentClaims());
        var id = opened.session().getPublicId();
        return new OpenedResponse(DirectedSessionResponse.from(opened.directed(), opened.session().getState().name()),
                opened.resumeToken(), "pending", "/api/v1/directed-sessions/" + id + "/stream",
                "/api/v1/directed-sessions/" + id + "/utterances",
                Map.of("ref", opened.objective().getPublicId(), "version", opened.objective().getVersion(),
                        "state", opened.objective().getState().name()),
                Map.of("eoc", opened.eoc().ref(), "sha256", opened.eoc().sha256()));
    }

    /**
     * The utterance stream (§9.1): one JSON object per line ({@code application/x-ndjson}), read and acted on as
     * each line arrives, so a chunked upload is directed line by line. Each line is its own transaction; the
     * result lists what happened to every line. Directives arrive on the stream, not here.
     */
    @PostMapping(value = "/{publicId}/utterances", consumes = {"application/x-ndjson", "application/json",
            "application/jsonl", "text/plain"})
    @io.swagger.v3.oas.annotations.parameters.RequestBody(description = "One UtteranceLine per line (JSON lines).",
            content = @Content(mediaType = "application/x-ndjson", schema = @Schema(implementation = UtteranceLine.class)))
    public UtterancesResponse utterances(@PathVariable String publicId, HttpServletRequest request) throws IOException {
        var caller = callerResolver.current();
        var results = new ArrayList<DirectedSessionService.LineResult>();
        var reader = new BufferedReader(new InputStreamReader(request.getInputStream(), StandardCharsets.UTF_8));
        String raw;
        var n = 0;
        while ((raw = reader.readLine()) != null) {
            if (raw.isBlank()) {
                continue;
            }
            n++;
            UtteranceLine line;
            try {
                line = json.readValue(raw, UtteranceLine.class);
            } catch (RuntimeException unreadable) {
                results.add(new DirectedSessionService.LineResult(n, null, null, "REFUSED", "LINE_INVALID",
                        "Line " + n + " is not a JSON object: " + unreadable.getMessage(),
                        "Send one JSON object per line.", null, null));
                continue;
            }
            results.add(service.utter(publicId, n, line, caller));
        }
        var d = service.get(publicId, caller);
        return new UtterancesResponse(publicId, d.getState().name(), n, results);
    }

    /**
     * The event stream (§9.1, §9.2): replays every event after {@code Last-Event-ID} (or {@code after}) from the
     * record, then streams what follows through the session's actor, in order, once. Events are named for their
     * type; {@code id:} is the session sequence.
     *
     * <p>An agent's stream is heard on the wire (ADR-073): the opening, every directive and event as written —
     * the replayed ones marked — and the close, with the heartbeats counted rather than recorded. A person's
     * stream on the same route is an observer's and is not heard.
     */
    @GetMapping(value = "/{publicId}/stream", produces = "text/event-stream")
    public SseEmitter stream(@PathVariable String publicId,
                             @RequestHeader(value = "Last-Event-ID", required = false) String lastEventId,
                             @RequestParam(required = false) Long after) {
        var caller = callerResolver.current();
        var d = service.get(publicId, caller);
        long from = after != null ? after : parse(lastEventId);
        var emitter = new SseEmitter(AgentSessionController.STREAM_TIMEOUT_MS);
        var agentStream = caller.isAgent() && d.getAgentId().equals(caller.agentId());
        var opening = new java.util.LinkedHashMap<String, Object>();
        opening.put("after", from);
        opening.put("lastEventId", lastEventId != null && !lastEventId.isBlank());
        var heard = HeardStream.of(wire.getIfAvailable(), WireTap.Channel.SSE, STREAM_ROUTE, caller,
                d.getSessionPublicId(), null).opened(emitter, opening);
        var sink = new DirectedSseSink(emitter, json, agentStream, heard);
        Runnable detach = () -> sinks.detach(d.getSessionPublicId(), sink);
        emitter.onCompletion(detach);
        emitter.onTimeout(detach);
        emitter.onError(e -> detach.run());
        if (agentStream && d.isCertificationRun() && certifications.getIfAvailable() != null) {
            // B-08's evidence: where the agent's stream resumed from, and whether it said so with Last-Event-ID.
            certifications.getObject().streamOpened(d, from, after == null && lastEventId != null && !lastEventId.isBlank());
        }
        long last = from;
        sink.replaying(true);
        for (var event : sessions.events(publicId, from, caller)) {
            if (!sink.send(EdrakEvent.of(d.getSessionPublicId(), event))) {
                return emitter;
            }
            last = event.getSequence();
        }
        sink.replaying(false);
        sinks.attach(d.getSessionPublicId(), sink);
        delivery.acknowledgedForReplay(d.getSessionPublicId(), last);
        delivery.sinkAttached(d.getSessionPublicId());
        return emitter;
    }

    /**
     * @param state {@code live} for the sessions still being spoken in or waiting for a seal (BRIEFED, ACTIVE,
     *              PAUSED, CLOSING, AWAITING_SEAL), or a comma-separated list of states; empty for all
     */
    @GetMapping
    public List<DirectedSessionResponse> list(@RequestParam(required = false) String state) {
        return service.list(callerResolver.current(), states(state)).stream()
                .map(d -> DirectedSessionResponse.from(d, null)).toList();
    }

    static java.util.Set<DirectedState> states(String state) {
        if (state == null || state.isBlank()) {
            return null;
        }
        if (state.trim().equalsIgnoreCase("live")) {
            return java.util.EnumSet.of(DirectedState.BRIEFED, DirectedState.ACTIVE, DirectedState.PAUSED,
                    DirectedState.CLOSING, DirectedState.AWAITING_SEAL);
        }
        var out = java.util.EnumSet.noneOf(DirectedState.class);
        for (var s : state.split(",")) {
            try {
                out.add(DirectedState.valueOf(s.trim().toUpperCase()));
            } catch (IllegalArgumentException unknown) {
                throw new com.isc.edrak.governance.RefusedException("STATE_INVALID", 422, "'" + s.trim()
                        + "' is not a directed-session state.", "Send live, or states of " + java.util.Arrays.toString(DirectedState.values()) + ".");
            }
        }
        return out;
    }

    /** Agents whose right to drive is suspended, waiting for a person's review (EOC-001 art. 14 (4)). */
    @GetMapping("/suspensions")
    public List<SuspensionResponse> suspensions() {
        return service.suspensions(callerResolver.current()).stream().map(s -> new SuspensionResponse(s.agentId(),
                s.sessionPublicId(), s.breaches(), s.reason(), str(s.suspendedAt()))).toList();
    }

    /** Consent-withdrawal flags no person has reviewed yet (§12.4, D-6). */
    @GetMapping("/consent-flags")
    public List<Map<String, Object>> consentFlags() {
        return service.flagsAwaitingReview(callerResolver.current());
    }

    /** D-6: a person reviewed the flags a session holds on one object; nothing is reopened. */
    @PostMapping("/{publicId}/consent-flags/review")
    public Map<String, Object> reviewFlag(@PathVariable String publicId, @RequestBody FlagReviewRequest request) {
        return service.reviewConsentFlag(publicId, request == null ? null : request.object(),
                request == null ? null : request.note(), callerResolver.current());
    }

    @GetMapping("/{publicId}")
    public DetailResponse get(@PathVariable String publicId) {
        var caller = callerResolver.current();
        var d = service.get(publicId, caller);
        var side = service.sideRecords(d);
        @SuppressWarnings("unchecked")
        var withheld = (List<Map<String, Object>>) side.get("withheld");
        @SuppressWarnings("unchecked")
        var flags = (List<Map<String, Object>>) side.get("consentFlags");
        return new DetailResponse(DirectedSessionResponse.from(d, sessions.get(publicId, caller).getState().name()),
                service.verdicts(d, caller), withheld, flags);
    }

    /**
     * The decomposition map as it stands: working memory, never canonical truth (ADR-033). Its components carry
     * their {@code COMP-} refs once proposed (D-2, ADR-059).
     */
    @GetMapping("/{publicId}/map")
    public MapResponse map(@PathVariable String publicId) {
        var caller = callerResolver.current();
        var d = service.get(publicId, caller);
        return new MapResponse(publicId, d.getMapVersion(), d.getMapSha256(), d.getDecompositionMap(),
                service.verdicts(d, caller));
    }

    @PostMapping("/{publicId}/resume")
    public DirectedSessionResponse resume(@PathVariable String publicId, @RequestBody ResumeRequest request) {
        var caller = callerResolver.current();
        var d = service.resume(publicId, request == null ? null : request.resumeToken(),
                request == null || request.lastAckSequence() == null ? 0 : request.lastAckSequence(), caller);
        return DirectedSessionResponse.from(d, sessions.get(publicId, caller).getState().name());
    }

    @PostMapping("/{publicId}/close")
    public DirectedSessionResponse close(@PathVariable String publicId, @RequestBody(required = false) ReasonRequest request) {
        var caller = callerResolver.current();
        var d = service.close(publicId, request == null ? null : request.reason(), caller);
        return DirectedSessionResponse.from(d, sessions.get(publicId, caller).getState().name());
    }

    @PostMapping("/{publicId}/withdraw")
    public DirectedSessionResponse withdraw(@PathVariable String publicId, @RequestBody(required = false) ReasonRequest request) {
        var caller = callerResolver.current();
        var d = service.withdrawConsent(publicId, request == null ? null : request.reason(), caller);
        return DirectedSessionResponse.from(d, sessions.get(publicId, caller).getState().name());
    }

    /** A validator seals the transcript; the decomposition map is sealed inside it (§5.2). */
    @PostMapping("/{publicId}/seal")
    public SealedResponse seal(@PathVariable String publicId, @RequestBody(required = false) SealRequest request) {
        var caller = callerResolver.current();
        service.get(publicId, caller);
        var sealed = sessions.seal(publicId, request == null ? null : request.classification(), caller);
        var d = service.get(publicId, caller);
        return new SealedResponse(DirectedSessionResponse.from(d, sessions.get(publicId, caller).getState().name()),
                sealed.conversation().getPublicId(), sealed.statements().size(), sealed.citationsResolved());
    }

    /** EOC-001 art. 14 (4): a person reviewed the breaches and restores the agent's right to drive. */
    @PostMapping("/agents/{agentId}/restore")
    public Map<String, Object> restore(@PathVariable String agentId, @RequestBody ReasonRequest request) {
        service.restore(agentId, request == null ? null : request.reason(), callerResolver.current());
        return Map.of("agentId", agentId, "restored", true);
    }

    private static long parse(String lastEventId) {
        if (lastEventId == null || lastEventId.isBlank()) {
            return 0;
        }
        try {
            return Long.parseLong(lastEventId.trim());
        } catch (NumberFormatException notASequence) {
            return 0;
        }
    }

    private static String str(Object value) {
        return value == null ? null : value.toString();
    }
}
