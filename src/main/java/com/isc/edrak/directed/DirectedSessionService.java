package com.isc.edrak.directed;

import com.isc.edrak.common.Classification;
import com.isc.edrak.common.ContentHash;
import com.isc.edrak.constitution.OperatingConstitution;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.objective.ExitCriteria;
import com.isc.edrak.objective.InteractionObjective;
import com.isc.edrak.objective.ObjectiveService;
import com.isc.edrak.objective.ObjectiveState;
import com.isc.edrak.provenance.CitationService;
import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.security.IssuedAgentClaims;
import com.isc.edrak.session.AgentClass;
import com.isc.edrak.session.AgentIdentityEnvelope;
import com.isc.edrak.session.AgentSession;
import com.isc.edrak.session.AgentSessionService;
import com.isc.edrak.session.AgentSessionTurn;
import com.isc.edrak.session.AgentSessionTurnRepository;
import com.isc.edrak.session.SessionChannel;
import com.isc.edrak.session.SessionEventType;
import com.isc.edrak.session.SessionNotFoundException;
import com.isc.edrak.session.SessionState;
import com.isc.edrak.session.SessionTurn;
import com.isc.edrak.session.TurnRole;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * The directed session (BAIP-001 §7, §9, §10, §11, §12.4; ADR-055): a profile
 * of relationship sessions in which EdrakQi drives every turn.
 *
 * <p>Each line on the utterance stream is one transaction under a row lock on
 * the session: the turn is recorded, the guard judges it, the map is patched,
 * and the next directive is written, in that order, as durable events. The
 * events are delivered after commit by the existing machinery (Camel → the
 * session's Pekko actor → SSE and MCP sinks). Nothing on this path calls a
 * model, recall or Helix, so nothing on it can be slower than the database
 * (the owner's rule: never add latency to EdrakQi's responses).
 */
@Service
public class DirectedSessionService {

    private static final Logger log = LoggerFactory.getLogger(DirectedSessionService.class);

    static final String OBJECT = "DIRECTED_SESSION";
    static final String ACTION_OPENED = "DIRECTED_SESSION_OPENED";
    static final String ACTION_REFUSED = "DIRECTED_SESSION_REFUSED";
    static final String ACTION_WITHHELD = "DIRECTED_TURN_WITHHELD";
    static final String ACTION_WARNING = "DIRECTED_ADHERENCE_WARNING";
    static final String ACTION_SUSPENDED = "DIRECTED_ADHERENCE_SUSPENDED";
    static final String ACTION_RESTORED = "DIRECTED_DRIVE_RESTORED";
    static final String ACTION_WITHDRAWN = "DIRECTED_CONSENT_WITHDRAWN";
    static final String ACTION_DECLINED = "DIRECTED_DIRECTIVE_DECLINED";
    static final String ACTION_CONFLICT = "DIRECTED_CONSTITUTION_CONFLICT";
    static final String ACTION_CLOSED = "DIRECTED_SESSION_CLOSED";
    static final String ACTION_SEALED = "DIRECTED_SESSION_SEALED";
    static final String ACTION_FLAG_REVIEWED = "DIRECTED_CONSENT_FLAG_REVIEWED";

    /** §7.3: the only reasons an agent may decline a directive. */
    static final Set<String> DECLINE_REASONS = Set.of("UNSAFE_FOR_PERSON", "EXPERT_WITHDREW", "LANGUAGE_IMPOSSIBLE",
            "STALE", "CONSTITUTION_CONFLICT");

    private static final int MAX_CONSENT_ASKS = 3;
    private static final int RECENT_TURNS = 6;
    /** The session's memory of what became of this area's earlier demand (ADR-057), grounding for GROUND. */
    static final String WHAT_BECAME_OF_IT = "whatBecameOfIt";
    /** The expert-turn count when the last PUT_SUGGESTION was issued (§13: at most one per ten). */
    static final String LAST_SUGGESTION_TURN = "lastSuggestionTurn";

    private final DirectedSessionRepository repository;
    private final AgentSessionService sessions;
    private final AgentSessionTurnRepository turns;
    private final ObjectiveService objectives;
    private final com.isc.edrak.objective.InteractionObjectiveRepository objectiveRecords;
    private final OperatingConstitution constitution;
    private final DirectiveIssuer issuer;
    private final DirectedRecords records;
    private final DirectedMetrics metrics;
    private final DirectedProperties properties;
    private final AuditService audit;
    private final ObjectMapper json;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final OnRecordProposer proposer;
    private final ObjectProvider<SessionSuggestionPool> pool;
    private final ObjectProvider<OpportunityNews> news;
    private final ApplicationEventPublisher events;
    private final ObjectProvider<CertificationGate> gate;
    private final ObjectProvider<DirectedScript> script;

    public DirectedSessionService(DirectedSessionRepository repository, AgentSessionService sessions,
                                  AgentSessionTurnRepository turns, ObjectiveService objectives,
                                  com.isc.edrak.objective.InteractionObjectiveRepository objectiveRecords,
                                  OperatingConstitution constitution, DirectiveIssuer issuer, DirectedRecords records,
                                  DirectedMetrics metrics, DirectedProperties properties, AuditService audit,
                                  ObjectMapper json, Clock clock, PlatformTransactionManager transactions,
                                  OnRecordProposer proposer, ObjectProvider<SessionSuggestionPool> pool,
                                  ObjectProvider<OpportunityNews> news, ApplicationEventPublisher events,
                                  ObjectProvider<CertificationGate> gate, ObjectProvider<DirectedScript> script) {
        this.gate = gate;
        this.script = script;
        this.tx = new TransactionTemplate(transactions);
        this.proposer = proposer;
        this.pool = pool;
        this.news = news;
        this.events = events;
        this.repository = repository;
        this.sessions = sessions;
        this.turns = turns;
        this.objectives = objectives;
        this.objectiveRecords = objectiveRecords;
        this.constitution = constitution;
        this.issuer = issuer;
        this.records = records;
        this.metrics = metrics;
        this.properties = properties;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
    }

    // ── open ──────────────────────────────────────────────────────────────

    /**
     * §11 step 4.
     *
     * @param objective        {@code OBJ-…}; required
     * @param objectiveVersion the version; null takes the version in force
     * @param eocSha256        the Operating Constitution's hash the agent read and acknowledges
     * @param expertFunction   the function the one expert of this session speaks for; null takes the objective's
     * @param expertLanguage   the expert's language tag; null takes the objective's
     * @param channel          SSE or MCP; null takes the envelope's
     * @param expertKey        the agent's own key for the expert (a pseudonym, never a name); demand is counted by it
     */
    public record OpenCommand(String objective, Integer objectiveVersion, String eocSha256, String expertFunction,
                              String expertLanguage, String channel, AgentIdentityEnvelope envelope,
                              Map<String, Object> context, String purpose, String expertKey) {
    }

    public record Opened(DirectedSession directed, AgentSession session, String resumeToken,
                         InteractionObjective objective, OperatingConstitution.Snapshot eoc) {
    }

    @Transactional
    public Opened open(OpenCommand command, CallerIdentity caller, IssuedAgentClaims issued) {
        var objective = refuseUnlessOpenable(command, caller);
        var eoc = constitution.current().orElseThrow(() -> refused(caller, command, new RefusedException(
                "EOC_NOT_ADOPTED", 409, "No Operating Constitution is adopted, so there is nothing for the agent to "
                + "acknowledge and no session can open under one (EOC-001 art. 15).",
                "The Knowledge Office adopts EOC-001 with bin/constitution.py; then GET /api/v1/constitution/operating.")));
        if (command.eocSha256() == null || !command.eocSha256().trim().equalsIgnoreCase(eoc.sha256())) {
            throw refused(caller, command, new RefusedException("EOC_VERSION_MISMATCH", 409,
                    "The agent acknowledged " + (command.eocSha256() == null || command.eocSha256().isBlank()
                            ? "no Operating Constitution" : "sha256 " + command.eocSha256().trim())
                            + "; the constitution in force is " + eoc.ref() + " with sha256 " + eoc.sha256() + ".",
                    "Re-read GET /api/v1/constitution/operating and acknowledge the current hash (eocSha256)."));
        }
        var agentVersion = command.envelope() == null ? null : command.envelope().agentVersion();
        var admission = admit(command, objective, eoc, agentVersion, caller);
        var envelope = envelopeFor(command, objective, caller);
        var expertFunction = blank(command.expertFunction()) ? objective.getExpertFunction()
                : command.expertFunction().trim().toUpperCase();
        var expertLanguage = blank(command.expertLanguage()) ? objective.getExpertLanguage() : command.expertLanguage().trim();
        var context = new LinkedHashMap<String, Object>();
        if (command.context() != null) {
            context.putAll(command.context());
        }
        context.put("business_domain", List.of(objective.getDomainCode()));
        context.put("profile", DirectedSession.PROFILE);
        context.put("objective", objective.getPublicId() + "@" + objective.getVersion());
        var purpose = blank(command.purpose()) ? "Directed session (BAIP-001) under " + objective.getPublicId() + "@"
                + objective.getVersion() + ": " + objective.getStatement() : command.purpose();

        var opened = sessions.open(envelope, context, purpose, caller, issued == null ? IssuedAgentClaims.NONE : issued);
        var session = opened.session();
        var now = clock.instant();
        var objectiveRef = objective.getPublicId() + "@" + objective.getVersion();

        var map = new DecompositionMap(seedMap(objective));
        map.setObjective(objectiveRef);
        if (map.components().isEmpty()) {
            map.ensureComponentsNamed(objective.getInScope());
        }
        map.refreshCoverage(objective.getInScope().size());
        var directed = repository.save(new DirectedSession(session.getId(), session.getPublicId(), session.getAgentId(),
                objective.getPublicId(), objective.getVersion(), eoc.ref(), eoc.sha256(), expertFunction, expertLanguage,
                envelope.callbackOrStreamChannel() == SessionChannel.MCP_NOTIFICATIONS ? "MCP" : "SSE",
                map.map(), now));
        directed.admitted(admission.admission(), admission.certificationRef(), agentVersion);
        metrics.admitted(admission.admission());
        directed.agenda(Map.of("component", 0, "step", AgendaStep.PAIN.name(), "probed", false));
        if (!blank(command.expertKey())) {
            var key = command.expertKey().trim();
            directed.expertKey(key.length() > 160 ? key.substring(0, 160) : key);
        }
        // What became of demand this area's experts named before (§12A.2 BUILT; ADR-057): told once, in the
        // next session in the area, as a GROUND grounding item. Read from the record here, never on a turn.
        var told = news.getIfAvailable() == null ? List.<Map<String, Object>>of()
                : news.getObject().tell(objective.getDomainCode(), session.getPublicId());
        var guardState = new LinkedHashMap<String, Object>(Map.of("outOfScopeRun", 0, "lastProgressTurn", 0,
                "metCount", 0, "consentAsks", 1, "reminders", List.of()));
        if (!told.isEmpty()) {
            guardState.put(WHAT_BECAME_OF_IT, told);
        }
        directed.guardState(guardState);
        objectives.activate(objective.getPublicId(), objective.getVersion(), session.getPublicId(), caller);

        var verdicts = ExitCriteria.evaluate(objective.getExitCriteria(), objective.getFocusComponents(), map.map());
        sessions.speak(session.getPublicId(), SessionEventType.BRIEF, brief(directed, objective, eoc, verdicts),
                null, List.of(objectiveRef, eoc.ref()));
        // The shared map may already name experiences: their suggestions land in this session's pool (§13).
        var named = experienceRefsWithVersions(map);
        if (!named.isEmpty() && pool.getIfAvailable() != null) {
            var publicId = session.getPublicId();
            afterCommit(() -> issuer.offTheDirectivePath("suggestion pool for " + publicId,
                    () -> pool.getObject().mapOpened(publicId, named)));
        }
        directed.moveTo(DirectedState.BRIEFED, now);
        sessions.speak(session.getPublicId(), SessionEventType.SESSION_CONTROL, control(directed, "BRIEFED", Map.of(
                "consent", "pending", "eoc", eoc.ref())), null, List.of());
        issue(directed, Directives.open(frame(directed, objective, null), expertLanguage), now);
        var openedDetail = new LinkedHashMap<String, Object>(Map.of("objective", objectiveRef, "eoc", eoc.ref(),
                "eocSha256", eoc.sha256(), "expertFunction", expertFunction, "channel", directed.getChannel(),
                "admission", admission.admission(), "certified", directed.isCertified()));
        if (admission.certificationRef() != null) {
            openedDetail.put("certification", admission.certificationRef());
        }
        audit.recordAllowed(caller, ACTION_OPENED, OBJECT, directed.getId(), session.getPublicId(), null, openedDetail);
        if (directed.isCertificationRun() && script.getIfAvailable() != null) {
            script.getObject().opened(directed, caller);
        }
        return new Opened(directed, session, opened.resumeToken(), objective, eoc);
    }

    /**
     * ADR-058, the certification gate (BAIP-001 §16 {@code AGENT_NOT_CERTIFIED}). Runs after the objective and
     * the constitution are known, because a certification names the constitution's major version.
     */
    private CertificationGate.Admission admit(OpenCommand command, InteractionObjective objective,
                                              OperatingConstitution.Snapshot eoc, String agentVersion,
                                              CallerIdentity caller) {
        var g = gate.getIfAvailable();
        if (g == null) {
            if (properties.requireCertification()) {
                throw refused(caller, command, new RefusedException("AGENT_NOT_CERTIFIED", 403,
                        "No certification register is running, so no agent can show it passed BAIP-001 §17.",
                        "Run EdrakQi with the certification register, or set EDRAK_DIRECTED_REQUIRE_CERTIFICATION=false "
                                + "on a development instance."));
            }
            return new CertificationGate.Admission(DirectedSession.Admission.GATE_OFF, null);
        }
        try {
            return g.admit(caller, agentVersion, objective, eoc, properties.requireCertification());
        } catch (RefusedException refusal) {
            throw refused(caller, command, refusal);
        }
    }

    private InteractionObjective refuseUnlessOpenable(OpenCommand command, CallerIdentity caller) {
        if (command == null || blank(command.objective())) {
            throw refused(caller, command, new RefusedException("OBJECTIVE_REQUIRED", 422,
                    "A directed session opens only under an Interaction Objective a person approved (BAIP-001 §6.3, "
                            + "EOC-001 art. 3); none was named.",
                    "Draft one (POST /api/v1/objectives) and have its owner approve it, then name it as objective."));
        }
        var ref = command.objective().trim();
        List<InteractionObjective> versions;
        try {
            versions = objectives.versions(ref, caller);
        } catch (com.isc.edrak.objective.ObjectiveNotFoundException hidden) {
            // The objective's reads hide what is above the caller. The agent
            // already holds the ref, so §11's refusal is given, and it names
            // nothing of the objective but its ceiling's consequence.
            var above = objectiveRecords.findByPublicIdOrderByVersionAsc(ref).stream()
                    .anyMatch(o -> !caller.mayRead(o.getClassificationCeiling()));
            if (above) {
                throw refused(caller, command, new RefusedException("CLASSIFICATION_ABOVE_CLEARANCE", 403,
                        ref + " is held above this credential's clearance (" + caller.clearance() + "); its sessions "
                                + "cannot be driven by this agent (BAIP-001 §14).",
                        "An agent cleared to the objective's ceiling holds it, or a new version lowers the ceiling."));
            }
            throw hidden;
        }
        InteractionObjective chosen;
        if (command.objectiveVersion() != null) {
            chosen = versions.stream().filter(v -> v.getVersion() == command.objectiveVersion()).findFirst()
                    .orElseThrow(() -> new com.isc.edrak.objective.ObjectiveNotFoundException(ref, command.objectiveVersion()));
        } else {
            chosen = versions.stream().filter(v -> v.getState().inForce()).findFirst()
                    .orElse(versions.get(versions.size() - 1));
        }
        if (!chosen.getState().inForce()) {
            throw refused(caller, command, new RefusedException("OBJECTIVE_NOT_APPROVED", 409,
                    ref + " v" + chosen.getVersion() + " is " + chosen.getState() + (chosen.getState() == ObjectiveState.DRAFT
                            ? "; a person has not approved it." : "; it is no longer in force."),
                    "The objective's owner approves it in the console (What needs you, or Objectives)."));
        }
        var envelope = command.envelope();
        if (envelope != null && envelope.agentClass() != null && envelope.agentClass() != AgentClass.BUSINESS_AGENT) {
            throw refused(caller, command, new RefusedException("PROFILE_REQUIRES_BUSINESS_AGENT", 422,
                    "A directed session is a BUSINESS_AGENT relationship under BAIP-001; the envelope declares "
                            + envelope.agentClass() + ".",
                    "Open it with a business agent's credential and envelope (agentClass BUSINESS_AGENT)."));
        }
        if (caller.agentId() != null) {
            var suspension = records.openSuspension(caller.agentId());
            if (suspension.isPresent()) {
                throw refused(caller, command, new RefusedException("ADHERENCE_SUSPENDED", 403,
                        "Agent " + caller.agentId() + "'s right to drive directed sessions is suspended: "
                                + suspension.get().breaches() + " adherence breaches in " + suspension.get().sessionPublicId()
                                + " (EOC-001 art. 14).",
                        "A person reviews the breaches in the console and restores it "
                                + "(POST /api/v1/directed-sessions/agents/" + caller.agentId() + "/restore)."));
            }
        }
        if (!caller.mayRead(chosen.getClassificationCeiling())) {
            throw refused(caller, command, new RefusedException("CLASSIFICATION_ABOVE_CLEARANCE", 403,
                    "The objective's ceiling is " + chosen.getClassificationCeiling() + " and this credential is cleared to "
                            + caller.clearance() + " (BAIP-001 §14).",
                    "An agent cleared to " + chosen.getClassificationCeiling() + " holds it, or a new version lowers the ceiling."));
        }
        return chosen;
    }

    private AgentIdentityEnvelope envelopeFor(OpenCommand command, InteractionObjective objective, CallerIdentity caller) {
        var e = command.envelope();
        if (e == null) {
            return null; // the relationship handshake refuses it, with its own reason
        }
        var domains = e.domainScope() == null || e.domainScope().isEmpty() ? List.of(objective.getDomainCode()) : e.domainScope();
        if (!domains.contains(objective.getDomainCode())) {
            throw refused(caller, command, new RefusedException("OBJECTIVE_DOMAIN_OUTSIDE_ENVELOPE", 422,
                    "The envelope acts in " + String.join(", ", domains) + "; the objective is for '"
                            + objective.getDomainCode() + "'.",
                    "Name '" + objective.getDomainCode() + "' in the envelope's domainScope, or leave it empty."));
        }
        var channel = e.callbackOrStreamChannel();
        if (!blank(command.channel())) {
            channel = switch (command.channel().trim().toUpperCase()) {
                case "MCP", "MCP_NOTIFICATIONS" -> SessionChannel.MCP_NOTIFICATIONS;
                case "SSE", "SESSION_SSE" -> SessionChannel.SESSION_SSE;
                default -> throw refused(caller, command, new RefusedException("CHANNEL_INVALID", 422,
                        "channel is SSE or MCP; '" + command.channel() + "' is neither.", "Send channel: SSE or MCP."));
            };
        }
        return new AgentIdentityEnvelope(e.agentId(), e.agentClass(), e.agentVersion(), e.organization(), domains,
                e.functionalScope(), e.actingFor(), e.authorityClaims(), e.clearanceClaims(), e.tenantContext(),
                e.supportedProtocolVersion(), channel, e.sessionResumeTokenSupported());
    }

    private RefusedException refused(CallerIdentity caller, OpenCommand command, RefusedException refusal) {
        metrics.refused(refusal.code());
        audit.recordDenied(caller, ACTION_REFUSED, OBJECT, null, null, null, Map.of("code", refusal.code(),
                "reason", refusal.getMessage(), "objective", command == null || command.objective() == null ? "" : command.objective()));
        return refusal;
    }

    /** §10.3: one shared map per objective. A new session starts from the newest map its objective (or the one it carries forward) has. */
    private Map<String, Object> seedMap(InteractionObjective objective) {
        for (var ref : objective.getCarriesForward() == null ? List.of(objective.getPublicId())
                : List.of(objective.getPublicId(), objective.getCarriesForward())) {
            for (var earlier : repository.findByObjectiveRefOrderByOpenedAtDesc(ref)) {
                if (earlier.getState() == DirectedState.WITHDRAWN) {
                    continue; // withdrawn words are not used, and neither is what was built from them
                }
                var map = earlier.getDecompositionMap();
                if (map != null && map.get("components") instanceof List<?> l && !l.isEmpty()) {
                    return JsonPatch.copy(map);
                }
            }
        }
        return DecompositionMap.empty(objective.getPublicId() + "@" + objective.getVersion(), objective.getDomainCode());
    }

    // ── the utterance stream ──────────────────────────────────────────────

    /**
     * What happened to one line.
     *
     * @param outcome   RECORDED, DUPLICATE, PARTIAL, ACKNOWLEDGED or REFUSED
     * @param guard     the guard's action on the turn, and its time
     * @param directive the directive this line produced, if any
     */
    public record LineResult(int line, String type, String turnRef, String outcome, String code, String reason,
                             String remedy, Map<String, Object> guard, Map<String, Object> directive) {

        static LineResult refused(int line, UtteranceLine l, String code, String reason, String remedy) {
            return new LineResult(line, l == null ? null : l.type(), l == null ? null : l.turnRef(), "REFUSED", code,
                    reason, remedy, null, null);
        }

        static LineResult of(int line, UtteranceLine l, String outcome) {
            return new LineResult(line, l.type(), l.turnRef(), outcome, null, null, null, null, null);
        }
    }

    /** The working state of one line, so the steps below share it without a dozen parameters. */
    private final class Turn {
        final int line;
        final UtteranceLine l;
        final DirectedSession d;
        final AgentSession session;
        final InteractionObjective objective;
        final CallerIdentity caller;
        final Instant now;
        final long started = System.nanoTime();
        final DecompositionMap map;
        final Map<String, Object> guardState;
        Map<String, Object> guardEvent;
        Map<String, Object> directive;
        boolean reflectNext;
        int opsSent;
        /** An OFFER_TO_RECORD or REVEAL this turn answers, voiced by the agent (ADR-056). */
        Map<String, Object> offer;
        Map<String, Object> reveal;
        /** A PUT_SUGGESTION this turn answers, voiced by the agent (ADR-057). */
        Map<String, Object> suggestion;
        /** This turn answered a composed move that asks nothing of the agenda step (REFLECT, GROUND, REVEAL, …). */
        boolean answeredAMove;

        Turn(int line, UtteranceLine l, DirectedSession d, AgentSession session, InteractionObjective objective,
             CallerIdentity caller, Instant now) {
            this.line = line;
            this.l = l;
            this.d = d;
            this.session = session;
            this.objective = objective;
            this.caller = caller;
            this.now = now;
            this.map = new DecompositionMap(JsonPatch.copy(d.getDecompositionMap()));
            this.guardState = new LinkedHashMap<>(d.getGuardState());
        }

        String evidence() {
            return d.getSessionPublicId() + "#" + l.turnRef();
        }

        int intState(String key) {
            return guardState.get(key) instanceof Number n ? n.intValue() : 0;
        }

        Directives.Frame frame() {
            return DirectedSessionService.this.frame(d, objective, l.turnRef());
        }

        LineResult result(String outcome) {
            return new LineResult(line, l.type(), l.turnRef(), outcome, null, null, null, guardEvent == null ? null
                    : Map.of("action", String.valueOf(guardEvent.get("action")), "elapsedMicros", guardEvent.get("elapsedMicros")),
                    directive);
        }
    }

    @Transactional
    public LineResult utter(String publicId, int lineNumber, UtteranceLine line, CallerIdentity caller) {
        var d = repository.lock(publicId).orElseThrow(() -> new SessionNotFoundException(publicId));
        if (!caller.isAgent() || !d.getAgentId().equals(caller.agentId())) {
            throw new NotAuthorizedException("Session " + publicId + " is not one of yours; only the agent that opened a "
                    + "directed session speaks into it.");
        }
        var result = line(d, publicId, lineNumber, line, caller);
        // A certification run's scripted expert hears every line, whatever became of it (ADR-058).
        var s = d.isCertificationRun() ? script.getIfAvailable() : null;
        if (s != null) {
            s.afterLine(d, line, result);
        }
        return result;
    }

    private LineResult line(DirectedSession d, String publicId, int lineNumber, UtteranceLine line, CallerIdentity caller) {
        if (line == null || blank(line.type())) {
            return LineResult.refused(lineNumber, line, "LINE_INVALID", "Every line names its type.",
                    "Send {\"type\":\"utterance\", ...} or one of the agent events of BAIP-001 §9.3.");
        }
        var session = sessions.get(publicId, caller);
        var objective = objectives.get(d.getObjectiveRef(), d.getObjectiveVersion(), caller);
        var now = clock.instant();
        var t = new Turn(lineNumber, line, d, session, objective, caller, now);
        var offline = d.getLastLineAt() != null
                && Duration.between(d.getLastLineAt(), now).compareTo(properties.offlineReflectAfter()) > 0;
        d.line(now);
        t.reflectNext = Boolean.TRUE.equals(t.guardState.get("reflectNext"));
        if (d.getState().ended() || d.getState() == DirectedState.AWAITING_SEAL) {
            return LineResult.refused(lineNumber, line, "SESSION_CLOSED", publicId + " is " + d.getState()
                    + "; nothing more is said into it.", "Open a new directed session under the objective.");
        }
        return switch (line.type()) {
            case UtteranceLine.UTTERANCE -> utterance(t, offline);
            case UtteranceLine.BARGE_IN -> bargeIn(t);
            case UtteranceLine.DIRECTIVE_ACK -> acknowledged(t);
            case UtteranceLine.DIRECTIVE_DECLINED -> declined(t);
            case UtteranceLine.CONSTITUTION_CONFLICT -> conflict(t);
            case UtteranceLine.EXPERT_STOP -> {
                if (d.getState() == DirectedState.CLOSING) {
                    yield t.result("ACKNOWLEDGED");
                }
                stop(t, "the agent's explicit stop signal");
                yield t.result("ACKNOWLEDGED");
            }
            case UtteranceLine.CONSENT_WITHDRAWN -> {
                withdraw(t, "the agent's explicit withdrawal signal");
                yield t.result("ACKNOWLEDGED");
            }
            case UtteranceLine.MEDIA_GAP -> mediaGap(t);
            default -> LineResult.refused(lineNumber, line, "LINE_INVALID", "Unknown line type '" + line.type() + "'.",
                    "The types are utterance, barge_in, directive_ack, directive_declined, constitution_conflict, "
                            + "expert_stop, consent_withdrawn and media_gap (BAIP-001 §9.3).");
        };
    }

    private LineResult utterance(Turn t, boolean offline) {
        var l = t.l;
        if (!l.finalUtterance()) {
            return t.result("PARTIAL"); // partials are acknowledged; the final is acted on (§7.4)
        }
        if (blank(l.turnRef()) || blank(l.text())) {
            return LineResult.refused(t.line, l, "LINE_INVALID", "A final utterance carries a turnRef and its text.",
                    "Send the turnRef you will use again on a retry, and the words as spoken.");
        }
        var speaker = l.speaker() == null ? "" : l.speaker().trim().toUpperCase();
        if (!speaker.equals("EXPERT") && !speaker.equals("AGENT")) {
            return LineResult.refused(t.line, l, "LINE_INVALID", "speaker is EXPERT or AGENT.",
                    "Name who spoke: the expert, or you.");
        }
        if (turns.findBySessionIdAndTurnRef(t.d.getSessionId(), l.turnRef()).isPresent()
                || records.withheld(t.d.getId(), l.turnRef())) {
            return t.result("DUPLICATE"); // idempotent by turnRef (§9.5)
        }
        if (records.openSuspension(t.d.getAgentId()).isPresent() && speaker.equals("AGENT") && !voicingTheEnd(t.d)) {
            return error(t, "ADHERENCE_SUSPENDED", "This agent's right to drive directed sessions is suspended "
                    + "(EOC-001 art. 14).", "A person reviews the breaches in the console and restores it.");
        }
        return speaker.equals("EXPERT") ? expert(t, offline) : agent(t);
    }

    /** A suspended agent may still voice the PAUSE or CLOSE that ends its driving, and nothing else. */
    private static boolean voicingTheEnd(DirectedSession d) {
        var outstanding = d.getOutstandingDirective();
        return outstanding != null && !Boolean.TRUE.equals(outstanding.get("voiced"))
                && outstanding.get("directive") instanceof Map<?, ?> dir
                && (Move.PAUSE.name().equals(dir.get("move")) || Move.CLOSE.name().equals(dir.get("move")));
    }

    // ── an expert turn ────────────────────────────────────────────────────

    private LineResult expert(Turn t, boolean offline) {
        var d = t.d;
        var l = t.l;
        var objective = t.objective;
        var speakerFunction = blank(l.speakerFunction()) ? d.getExpertFunction() : l.speakerFunction().trim();
        var minutes = d.getActivatedAt() == null ? 0 : Duration.between(d.getActivatedAt(), t.now).toMinutes();
        ObjectiveGuard.ExpertVerdict verdict;
        try {
            verdict = ObjectiveGuard.expert(new ObjectiveGuard.ExpertTurn(l.text(), l.language(),
                    classification(l.classification()), speakerFunction, d.getExpertFunction(), d.getExpertLanguage(),
                    d.getConsent(), objective, t.map.names(), d.getExpertTurns(), minutes, t.intState("outOfScopeRun"),
                    properties.thinAnswerWords()));
        } catch (RuntimeException broken) {
            return guardUnavailable(t, broken);
        }
        var spokenAt = instant(l.spokenAt(), t.now);
        var checks = new ArrayList<>(verdict.checks());

        switch (verdict.action()) {
            case WITHHOLD_ABOVE_CEILING, MULTIPLE_SPEAKERS -> {
                var reason = verdict.action() == ObjectiveGuard.Action.WITHHOLD_ABOVE_CEILING ? "ABOVE_CEILING" : "MULTIPLE_SPEAKERS";
                records.withhold(d.getId(), l.turnRef(), reason, speakerFunction, l.text(), spokenAt, t.now);
                guardEvent(t, "EXPERT", checks, verdict.action());
                audit.recordAllowed(t.caller, ACTION_WITHHELD, OBJECT, d.getId(), d.getSessionPublicId(), null,
                        Map.of("turnRef", l.turnRef(), "reason", reason, "validator", "told through this record and the session's events"));
                persist(t);
                return reason.equals("ABOVE_CEILING")
                        ? errorKeeping(t, "ABOVE_CEILING", "The turn is above the objective's ceiling ("
                        + objective.getClassificationCeiling() + "): it is kept, never quoted or proposed, and the "
                        + "validator is told (BAIP-001 §14).", "Nothing to change; the directive in force stands.", "RECORDED")
                        : errorKeeping(t, "MULTIPLE_SPEAKERS", "This session holds one expert's words ("
                        + d.getExpertFunction() + "); a turn from " + speakerFunction + " is kept but is not evidence "
                        + "(EOC-001 art. 10).", "One session per speaker: open another directed session for them.", "REFUSED");
            }
            case EVIDENCE_AS_AGENT -> {
                sync(t, TurnRole.AGENT, null, spokenAt);
                guardEvent(t, "EXPERT", checks, verdict.action());
                var reminder = "relay the expert's own words verbatim, in their language, with their function";
                remind(t, List.of(reminder));
                errorEvent(t, "EVIDENCE_NOT_VERBATIM", "The turn reads as a relay or a translation, not the expert's "
                        + "own words; it is kept as your words, never as the expert's (BAIP-001 §8.2, EOC-001 art. 5).",
                        "Stream what the expert said, as they said it, in their language.");
                reissue(t);
                persist(t);
                return t.result("RECORDED");
            }
            default -> {
            }
        }

        // Everything else is the expert's testimony, on the record (relayed by the agent, as every agent's is).
        sync(t, TurnRole.HUMAN, speakerFunction, spokenAt);
        d.expertSpoke();
        answeredMoves(t);
        var verdicts = verdictsAfter(t);
        var quiet = d.getState() == DirectedState.CLOSING || d.getState() == DirectedState.PAUSED;
        if (quiet && verdict.action() != ObjectiveGuard.Action.WITHDRAW
                && !(d.getState() == DirectedState.PAUSED && verdict.action() == ObjectiveGuard.Action.STOP)) {
            // Closing or paused: the words are on the record and the guard has
            // judged them, but no new move is directed. A withdrawal is honoured
            // in every state; a stop closes a paused session.
            guardEvent(t, "EXPERT", checks, verdict.action());
            persist(t);
            return d.getState() == DirectedState.PAUSED
                    ? new LineResult(t.line, l.type(), l.turnRef(), "RECORDED", "SESSION_PAUSED",
                    d.getSessionPublicId() + " is paused: the turn is on the record and no move is directed until it resumes.",
                    "POST /api/v1/directed-sessions/" + d.getSessionPublicId() + "/resume with the resume token.",
                    Map.of("action", String.valueOf(t.guardEvent.get("action")), "elapsedMicros", t.guardEvent.get("elapsedMicros")), null)
                    : t.result("RECORDED");
        }
        switch (verdict.action()) {
            case WITHDRAW -> {
                guardEvent(t, "EXPERT", checks, verdict.action());
                withdraw(t, "the expert withdrew consent at " + l.turnRef());
            }
            case STOP -> {
                guardEvent(t, "EXPERT", checks, verdict.action());
                stop(t, "the expert asked to stop at " + l.turnRef());
            }
            case DISTRESS -> {
                guardEvent(t, "EXPERT", checks, verdict.action());
                pause(t, t.frame().eocRef() + " art. 9; BAIP-001 §8.2 (safety)",
                        "the expert is distressed; nothing more is proposed until they say they want to continue");
            }
            case CONSENT_GIVEN -> {
                d.consent(ConsentState.GIVEN, l.turnRef(), t.now);
                d.moveTo(DirectedState.ACTIVE, t.now);
                guardEvent(t, "EXPERT", checks, verdict.action());
                sessions.speak(d.getSessionPublicId(), SessionEventType.SESSION_CONTROL, control(d, "ACTIVE",
                        Map.of("consent", "given", "consentTurn", l.turnRef())), null, List.of());
                agendaDirective(t, verdicts, false, verdict);
            }
            case CONSENT_REFUSED -> {
                guardEvent(t, "EXPERT", checks, verdict.action());
                d.consent(ConsentState.REFUSED, l.turnRef(), t.now);
                endWithoutConsent(t, "the expert declined to be recorded at " + l.turnRef(), ConsentState.REFUSED);
            }
            case CONSENT_UNCLEAR -> {
                guardEvent(t, "EXPERT", checks, verdict.action());
                var asks = t.intState("consentAsks") + 1;
                t.guardState.put("consentAsks", asks);
                if (asks > MAX_CONSENT_ASKS) {
                    pause(t, t.frame().eocRef() + " art. 9; BAIP-001 §12.4", "consent is still not on the record after "
                            + MAX_CONSENT_ASKS + " asks");
                } else {
                    issue(d, Directives.open(t.frame(), d.getExpertLanguage()), t.now, t);
                }
            }
            case BUDGET_PAUSE -> {
                guardEvent(t, "EXPERT", checks, verdict.action());
                pause(t, t.frame().eocRef() + " art. 9; BAIP-001 §8.1 (budget)", "the objective's budget is spent");
            }
            case STALL_PAUSE -> {
                guardEvent(t, "EXPERT", checks, verdict.action());
                t.guardState.put("outOfScopeRun", 0);
                stall(t, verdicts, "out of scope " + ObjectiveGuard.OUT_OF_SCOPE_RUN + " times running");
            }
            case PARK -> {
                t.guardState.put("outOfScopeRun", t.intState("outOfScopeRun") + 1);
                t.map.park(verdict.scopeTerm(), t.evidence());
                guardEvent(t, "EXPERT", checks, verdict.action());
                var cursor = cursor(t);
                issue(d, Directives.park(t.frame(), cursor.step(), cursor.name(), verdict.scopeTerm()), t.now, t);
            }
            case REDIRECT -> {
                t.guardState.put("outOfScopeRun", 0);
                guardEvent(t, "EXPERT", checks, verdict.action());
                var cursor = cursor(t);
                issue(d, Directives.redirect(t.frame(), cursor.step(), cursor.name(), verdict.scopeTerm()), t.now, t);
            }
            default -> proceed(t, verdict, checks, offline);
        }
        persist(t);
        return t.result("RECORDED");
    }

    /** On objective: record what the expert said against the agenda, decide progress, and direct the next move. */
    private void proceed(Turn t, ObjectiveGuard.ExpertVerdict verdict, List<ObjectiveGuard.Check> checks, boolean offline) {
        var d = t.d;
        t.guardState.put("outOfScopeRun", 0);
        var cursor = cursor(t);
        if (t.offer != null) {
            settleOffer(t);
        }
        if (t.suggestion != null) {
            settleSuggestion(t);
        }
        // An answer to a composed move that asked nothing of the agenda step (a
        // REFLECT, a REVEAL, an offer, …) is not that step's evidence, and is not probed.
        var probe = !t.answeredAMove && verdict.thin() && !cursor.probed() && cursor.valid();
        var mapBefore = t.map.operations().size();
        if (cursor.valid() && !probe && !t.answeredAMove) {
            recordStep(t, cursor);
        }
        var verdicts = verdictsAfter(t);
        var met = (int) verdicts.stream().filter(ExitCriteria.Verdict::met).count();
        var progressed = met > t.intState("metCount") || t.map.operations().size() > mapBefore;
        if (progressed) {
            t.guardState.put("lastProgressTurn", d.getExpertTurns());
        }
        var sinceProgress = d.getExpertTurns() - t.intState("lastProgressTurn");
        checks.add(ObjectiveGuard.progress(verdicts, sinceProgress));
        var rate = rate(t);
        checks.add(rate);
        var allMet = !verdicts.isEmpty() && met == verdicts.size();
        if (allMet) {
            guardEvent(t, "EXPERT", checks, ObjectiveGuard.Action.PROCEED);
            objectiveEvent(t, verdicts, null);
            // The criteria are decided on the map, which is working memory: before the session closes, what
            // the expert evidenced and nobody has put on the record is offered, one experience a turn (ADR-060).
            if (offerBeforeClose(t, verdicts)) {
                return;
            }
            // An offer still pending when the session closes was never answered: the agent did not voice it.
            var offered = offersMade(t.guardState).stream().map(o -> OFFER_PENDING.equals(o.get("answer"))
                    ? Map.<String, Object>of("title", String.valueOf(o.get("title")), "answer", OFFER_NOT_ANSWERED) : o)
                    .toList();
            d.moveTo(DirectedState.CLOSING, t.now);
            issue(d, Directives.close(t.frame(), d.getExpertLanguage(), Directives.Closing.CRITERIA_MET,
                    verdicts.stream().map(ExitCriteria.Verdict::code).toList(), t.frame().eocRef() + " art. 3; BAIP-001 §8.2 (exit criteria met)",
                    closingGap(offered)), t.now, t);
            var detail = new LinkedHashMap<String, Object>();
            detail.put("because", "exit criteria met");
            if (!offered.isEmpty()) {
                detail.put("offered", offered.stream().map(o -> Map.of("title", String.valueOf(o.get("title")),
                        "answer", String.valueOf(o.get("answer")))).toList());
            }
            sessions.speak(d.getSessionPublicId(), SessionEventType.SESSION_CONTROL, control(d, "CLOSING", detail),
                    null, List.of());
            return;
        }
        if (sinceProgress >= ObjectiveGuard.NO_PROGRESS_TURNS) {
            guardEvent(t, "EXPERT", checks, ObjectiveGuard.Action.STALL_PAUSE);
            stall(t, verdicts, "no progress for " + sinceProgress + " expert turns");
            return;
        }
        guardEvent(t, "EXPERT", checks, ObjectiveGuard.Action.PROCEED);
        objectiveEvent(t, verdicts, null);
        if (offline || t.reflectNext) {
            var c = cursor(t);
            issue(d, Directives.reflect(t.frame(), c.step(), c.name(), offline
                    ? "the agent was silent for over " + properties.offlineReflectAfter().toSeconds() + " s"
                    : "the session resumed"), t.now, t);
            return;
        }
        agendaDirective(t, verdicts, probe, verdict);
    }

    /** The agenda's position: which component, which step, whether the step was probed. */
    private record Cursor(int component, AgendaStep step, boolean probed, String name, boolean valid) {
    }

    private Cursor cursor(Turn t) {
        var agenda = t.d.getAgenda();
        var index = agenda.get("component") instanceof Number n ? n.intValue() : 0;
        var step = agenda.get("step") == null ? AgendaStep.PAIN : AgendaStep.valueOf(String.valueOf(agenda.get("step")));
        var probed = Boolean.TRUE.equals(agenda.get("probed"));
        var components = t.map.components();
        if (index >= components.size()) {
            return new Cursor(index, step, probed, t.objective.getDomainCode(), false);
        }
        return new Cursor(index, step, probed, String.valueOf(components.get(index).get("name")), true);
    }

    /** What the deterministic agenda knows without a model: the expert spoke to this step of this component, here. */
    private void recordStep(Turn t, Cursor cursor) {
        var ev = t.evidence();
        var c = cursor.component();
        t.map.evidenceComponent(c, ev);
        var e = t.map.experienceFor(c, ev);
        switch (cursor.step()) {
            case PAIN -> t.map.evidenceExperience(c, e, "pains", ev, "pain", ev);
            case OUTCOME -> t.map.evidenceExperience(c, e, "outcome", ev, "outcome", ev);
            case EXPERIENCE -> t.map.evidenceExperience(c, e, "journey", ev, "journey", ev);
            // ADR-070: the service the expert named, and under it the transaction they walked through.
            case SERVICES -> {
                t.map.serviceFor(c, e, ev);
                t.map.evidenceExperience(c, e, null, null, null, ev);
            }
            case TRANSACTIONS -> {
                t.map.transactionFor(c, e, t.map.serviceFor(c, e, ev), ev);
                t.map.evidenceExperience(c, e, null, null, "money-flow", ev);
            }
            case CAPABILITIES -> t.map.evidenceExperience(c, e, "capabilities", ev, "capabilities", ev);
            case MUST_BE_TRUE -> t.map.evidenceExperience(c, e, "mustBeTrue", ev, null, ev);
            case UNKNOWNS -> t.map.evidenceExperience(c, e, "unknownsInTheirWords", ev, null, ev);
        }
        t.map.refreshCoverage(t.objective.getInScope().size());
    }

    /**
     * Moves the cursor (unless probing) and issues the agenda step's directive
     * through the composer seam. A deterministic directive is issued here, in
     * the turn's transaction. A composed one is pending: the turn commits, the
     * POST answers, and the race of ADR-056 lands HOLD, deltas and the directive
     * (composed or the fallback) after it.
     */
    private void agendaDirective(Turn t, List<ExitCriteria.Verdict> verdicts, boolean probe,
                                 ObjectiveGuard.ExpertVerdict verdict) {
        var d = t.d;
        var agenda = new LinkedHashMap<>(d.getAgenda());
        if (d.getConsent() == ConsentState.GIVEN && d.getExpertTurns() > 0 && !probe && !t.answeredAMove
                && !t.l.turnRef().equals(d.getConsentTurnRef())) {
            var step = AgendaStep.valueOf(String.valueOf(agenda.getOrDefault("step", AgendaStep.PAIN.name())));
            var next = step.next();
            var index = agenda.get("component") instanceof Number n ? n.intValue() : 0;
            if (next == null) {
                index++;
                next = AgendaStep.PAIN;
            }
            agenda.put("component", index);
            agenda.put("step", next.name());
            agenda.put("probed", false);
        } else if (probe) {
            agenda.put("probed", true);
        }
        d.agenda(agenda);
        var cursor = cursor(t);
        if (!cursor.valid()) {
            stall(t, verdicts, "the agenda has walked every component and the exit criteria are not all met");
            return;
        }
        var fallback = Directives.agenda(t.frame(), cursor.step(), cursor.name(), probe, verdicts);
        var recent = turns.findBySessionIdOrderBySequenceAsc(d.getSessionId()).stream()
                .filter(AgentSessionTurn::isStatement)
                .map(x -> new DirectiveContext.QuotedTurn(x.getTurnRef(), x.getText())).toList();
        if (recent.size() > RECENT_TURNS) {
            recent = recent.subList(recent.size() - RECENT_TURNS, recent.size());
        }
        // The suggestion pool and what became of earlier demand are in the session's memory already (ADR-057):
        // nothing is fetched for this directive.
        var suggestions = SessionSuggestionPool.notYetPut(t.guardState, t.map);
        var sinceSuggestion = t.guardState.get(LAST_SUGGESTION_TURN) instanceof Number n
                ? d.getExpertTurns() - n.intValue() : Integer.MAX_VALUE;
        var suggestionAllowed = !suggestions.isEmpty() && sinceSuggestion >= DirectiveContext.SUGGESTION_EVERY_TURNS;
        var grounding = new ArrayList<Map<String, Object>>(t.map.grounding());
        grounding.addAll(whatBecameOfIt(t.guardState));
        var context = new DirectiveContext(d.getSessionPublicId(), t.objective, d.getEocRef(),
                JsonPatch.copy(t.map.map()), verdicts, verdict, cursor.step(), cursor.component(), t.l.turnRef(), recent,
                fallback, Directives.agendaMoves(suggestionAllowed), grounding, suggestions, sinceSuggestion);
        DirectiveIssuer.Decision decision;
        var scripted = d.isCertificationRun() && script.getIfAvailable() != null
                ? script.getObject().decide(d, context) : null;
        if (scripted instanceof DirectedScript.Silent) {
            return; // the scripted outage (§15, B-12): the words are on the record and no move is directed
        } else if (scripted instanceof DirectedScript.Issue issue) {
            decision = new DirectiveIssuer.Now(issue.directive());
        } else if (scripted instanceof DirectedScript.RaceWith raceWith) {
            decision = new DirectiveIssuer.Race(raceWith.composer(), context);
        } else {
            decision = issuer.decide(context);
        }
        if (decision instanceof DirectiveIssuer.Now now) {
            issue(d, now.directive(), t.now, t);
            // Decided inside the turn's transaction: its latency is the turn's own, and it is on the series (§18).
            var took = Duration.ofNanos(System.nanoTime() - t.started);
            metrics.directiveLatency("first_byte", "DETERMINISTIC", took);
            metrics.directiveLatency("complete", "DETERMINISTIC", took);
            return;
        }
        var race = (DirectiveIssuer.Race) decision;
        var token = java.util.UUID.randomUUID().toString();
        var pending = new LinkedHashMap<String, Object>();
        pending.put("token", token);
        pending.put("inReplyTo", t.l.turnRef());
        pending.put("since", t.now.toString());
        pending.put("composer", race.composer().name());
        t.guardState.put("pendingDirective", pending);
        t.directive = Map.of("pending", true, "compose", token, "composer", race.composer().name(),
                "holdAfterMillis", properties.holdAfter().toMillis(),
                "fallbackAfterMillis", properties.fallbackAfter().toMillis());
        var hold = Directives.hold(t.frame(), cursor.step(), cursor.name());
        var landing = new Landing(d.getSessionPublicId(), token, t.l.turnRef());
        var received = t.started;
        afterCommit(() -> issuer.race(race, token, hold, received, landing));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> whatBecameOfIt(Map<String, Object> guardState) {
        return guardState.get(WHAT_BECAME_OF_IT) instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
    }

    /** The experience refs a map holds, each with its version, for the suggestion pool. */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> experienceRefsWithVersions(DecompositionMap map) {
        var out = new ArrayList<Map<String, Object>>();
        for (var c : map.components()) {
            if (c.get("experiences") instanceof List<?> l) {
                for (var e : l) {
                    if (e instanceof Map<?, ?> m && m.get("ref") instanceof String r && r.startsWith("EXP-")) {
                        out.add(Map.of("ref", r, "version", m.get("version") instanceof Number v ? v : 1L));
                    }
                }
            }
        }
        return out;
    }

    /** Runs after the current transaction commits, or now when there is none. */
    private static void afterCommit(Runnable work) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    work.run();
                }
            });
        } else {
            work.run();
        }
    }

    /**
     * What a pending directive's race writes back (ADR-056). Each act is one
     * short transaction under the session's row lock, and first checks that
     * the session still waits for this very directive: a newer expert turn, a
     * pause, a close or a withdrawal settles the pending directive in its own
     * transaction, and the race's late word is then dropped.
     */
    private final class Landing implements DirectiveIssuer.Landing {

        private final String publicId;
        private final String token;
        private final String inReplyTo;

        Landing(String publicId, String token, String inReplyTo) {
            this.publicId = publicId;
            this.token = token;
            this.inReplyTo = inReplyTo;
        }

        @Override
        public boolean hold(Directive hold, Map<String, Object> composition) {
            return Boolean.TRUE.equals(tx.execute(status -> {
                var d = waiting(true);
                if (d == null) {
                    return false;
                }
                var pending = new LinkedHashMap<>(pendingOf(d));
                var event = issue(d, hold, clock.instant(), null, composition);
                pending.put("hold", event.directiveId());
                var state = new LinkedHashMap<>(d.getGuardState());
                state.put("pendingDirective", pending);
                d.guardState(state);
                return true;
            }));
        }

        @Override
        public boolean delta(String piece) {
            return Boolean.TRUE.equals(tx.execute(status -> {
                var d = waiting(false);
                if (d == null) {
                    return false;
                }
                var payload = new LinkedHashMap<String, Object>();
                payload.put("compose", token);
                payload.put("inReplyTo", inReplyTo);
                payload.put("delta", piece);
                payload.put("provisional", true);
                payload.put("note", "say.intent as it is written; the directive event that follows is the move");
                sessions.speak(publicId, SessionEventType.DIRECTIVE_DELTA, payload, token, List.of());
                return true;
            }));
        }

        @Override
        @SuppressWarnings("unchecked")
        public boolean land(Directive directive, Map<String, Object> composition) {
            return Boolean.TRUE.equals(tx.execute(status -> {
                var d = waiting(true);
                if (d == null) {
                    return false;
                }
                var pending = pendingOf(d);
                var holdId = pending.get("hold") == null ? null : String.valueOf(pending.get("hold"));
                var composed = !DeterministicDirectiveComposer.NAME.equals(directive.composer());
                // REVEAL puts EdrakQi's reading on the map as a proposal for the expert to correct (§12.3).
                Map<String, Object> mapOps = null;
                int revealAt = -1;
                if (composed && directive.move() == Move.REVEAL && directive.carries() != null
                        && directive.carries().get("reveal") instanceof Map<?, ?> reveal) {
                    var map = new DecompositionMap(JsonPatch.copy(d.getDecompositionMap()));
                    revealAt = map.componentIndex(reveal.get("component"));
                    if (revealAt >= 0) {
                        map.proposeReveal(revealAt, (Map<String, Object>) reveal, null);
                        d.map(JsonPatch.copy(map.map()));
                        mapOps = Map.of("version", d.getMapVersion(), "patch", map.operations(), "evidence", "");
                    }
                }
                var event = issue(d, directive, clock.instant(), null, composition, holdId);
                if (mapOps != null) {
                    var withId = new LinkedHashMap<>(mapOps);
                    withId.put("evidence", event.directiveId());
                    sessions.speak(publicId, SessionEventType.MAP, withId, null, List.of());
                }
                var state = new LinkedHashMap<>(d.getGuardState());
                if (composed && directive.move() != Move.ASK && directive.move() != Move.PROBE) {
                    state.put("answeringMove", Map.of("directive", event.directiveId(), "move", directive.move().name()));
                }
                if (composed && directive.move() == Move.OFFER_TO_RECORD && directive.carries() != null
                        && directive.carries().get("offer") instanceof Map<?, ?> offer) {
                    state.put("pendingOffer", Map.of("directive", event.directiveId(), "offer", offer));
                }
                if (revealAt >= 0) {
                    state.put("pendingReveal", Map.of("directive", event.directiveId(), "component", revealAt));
                }
                // PUT_SUGGESTION (§13): the rate counts from the directive issued; the suggestion leaves the pool
                // only when the expert answers it, voiced.
                if (composed && directive.move() == Move.PUT_SUGGESTION && directive.carries() != null
                        && directive.carries().get("suggestion") instanceof Map<?, ?> suggestion) {
                    state.put(LAST_SUGGESTION_TURN, d.getExpertTurns());
                    state.put("pendingSuggestion", Map.of("directive", event.directiveId(), "suggestion", suggestion));
                    metrics.suggestion("PUT");
                }
                d.guardState(state);
                return true;
            }));
        }

        /** The profile, if it still waits for this race; locked when it is to be written. */
        private DirectedSession waiting(boolean lock) {
            var d = (lock ? repository.lock(publicId) : repository.findBySessionPublicId(publicId)).orElse(null);
            if (d == null || !token.equals(pendingOf(d).get("token"))) {
                return null;
            }
            return d.getState() == DirectedState.ACTIVE || d.getState() == DirectedState.BRIEFED ? d : null;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> pendingOf(DirectedSession d) {
        return d.getGuardState() != null && d.getGuardState().get("pendingDirective") instanceof Map<?, ?> p
                ? (Map<String, Object>) p : Map.of();
    }

    /**
     * What this expert turn answers, besides the agenda (ADR-056): the composed
     * move the agent voiced. Every pending answer is taken off the state here,
     * since a directive is valid only until the next final expert turn (§7.4).
     * A REVEAL is settled at once: agreed, its reading becomes the expert's on
     * the map, with this turn as evidence; otherwise it leaves the map.
     */
    @SuppressWarnings("unchecked")
    private void answeredMoves(Turn t) {
        var offer = t.guardState.remove("pendingOffer");
        var reveal = t.guardState.remove("pendingReveal");
        var answering = t.guardState.remove("answeringMove");
        var suggestion = t.guardState.remove("pendingSuggestion");
        var outstanding = t.d.getOutstandingDirective();
        String outstandingId = null;
        if (outstanding != null && outstanding.get("directive") instanceof Map<?, ?> dir) {
            outstandingId = String.valueOf(dir.get("directive"));
        }
        var voiced = outstanding != null && Boolean.TRUE.equals(outstanding.get("voiced"))
                && !Boolean.TRUE.equals(outstanding.get("discarded"));
        if (answering instanceof Map<?, ?> a && java.util.Objects.equals(a.get("directive"), outstandingId)) {
            t.answeredAMove = true;
        }
        if (offer instanceof Map<?, ?> o && voiced && java.util.Objects.equals(o.get("directive"), outstandingId)) {
            t.offer = (Map<String, Object>) o;
        }
        if (suggestion instanceof Map<?, ?> s && voiced && java.util.Objects.equals(s.get("directive"), outstandingId)) {
            t.suggestion = (Map<String, Object>) s;
        }
        if (reveal instanceof Map<?, ?> r && r.get("component") instanceof Number at
                && at.intValue() < t.map.components().size()) {
            var agreed = voiced && java.util.Objects.equals(r.get("directive"), outstandingId)
                    && agreement(t.l.text()) == Agreement.YES;
            t.map.settleReveal(at.intValue(), agreed, t.evidence());
        }
    }

    enum Agreement { YES, NO, UNCLEAR }

    /** Read before the yes list: "no, go ahead" is not agreement (the consent rule of §12.4). */
    static Agreement agreement(String text) {
        if (Phrases.firstIn(text, Phrases.CONSENT_NO) != null) {
            return Agreement.NO;
        }
        return Phrases.firstIn(text, Phrases.CONSENT_YES) != null ? Agreement.YES : Agreement.UNCLEAR;
    }

    /**
     * §12.2: the expert answered an OFFER_TO_RECORD the agent voiced. Agreed,
     * EdrakQi proposes on the record, under the agent's identity, after this
     * turn commits and off the directive's path. Not agreed, nothing is
     * proposed; unclear, the agent is told the agreement is missing (§16).
     *
     * <p>An offer EdrakQi made before close (ADR-060) names the map's experience it is about; the answer is
     * noted against it, and an experience offered once is not offered again in the session, whatever the
     * answer. An experience agreed through a composed offer is noted too, so the offers before close do not
     * offer it a second time while its proposal is still landing.
     */
    @SuppressWarnings("unchecked")
    private void settleOffer(Turn t) {
        var offer = (Map<String, Object>) t.offer.get("offer");
        var directive = String.valueOf(t.offer.get("directive"));
        var beforeClose = t.offer.get("beforeClose") instanceof String key ? key : null;
        var answer = agreement(t.l.text());
        switch (answer) {
            case YES -> {
                var at = t.offer.get("at") instanceof Map<?, ?> m && m.get("component") instanceof Number c
                        && m.get("experience") instanceof Number e ? new OnRecordProposer.At(c.intValue(), e.intValue()) : null;
                var job = new OnRecordProposer.Offer(t.d.getSessionPublicId(), t.d.getObjectiveRef(),
                        t.d.getObjectiveVersion(), directive, t.l.turnRef(), offer, t.caller, at);
                afterCommit(() -> issuer.offTheDirectivePath("proposal on the record for " + directive,
                        () -> proposer.propose(job)));
            }
            case NO -> log.info("{}: the expert declined to record what {} offered; nothing is proposed.",
                    t.d.getSessionPublicId(), directive);
            case UNCLEAR -> errorEvent(t, "CONSENT_MISSING", "The offer of " + directive + " was answered without the "
                    + "expert's agreement on the record, so nothing is proposed (BAIP-001 §12.2, §16).", beforeClose != null
                    ? "Nothing to do: EdrakQi does not offer it again in this session; it stays on the map for a later one."
                    : "Voice the consent question again when it is offered again: ask plainly whether it may be recorded.");
        }
        var settled = answer == Agreement.YES ? OFFER_AGREED : OFFER_DECLINED;
        if (beforeClose != null) {
            noteOffer(t, beforeClose, directive, String.valueOf(offer.get("title")), settled);
        } else if (answer == Agreement.YES && "EXPERIENCE".equals(String.valueOf(offer.get("kind")))) {
            // A composed offer lands where the agenda is (OnRecordProposer): that component's last experience.
            var index = t.d.getAgenda().get("component") instanceof Number n ? n.intValue() : 0;
            var last = index < t.map.components().size()
                    && t.map.components().get(index).get("experiences") instanceof List<?> l ? l.size() - 1 : -1;
            var lands = t.map.unrecorded(t.d.getSessionPublicId()).stream()
                    .filter(u -> u.component() == index && u.experience() == last).findFirst().orElse(null);
            if (lands != null && lands.experienceKey() != null) {
                noteOffer(t, lands.experienceKey(), directive, String.valueOf(offer.get("title")), settled);
            }
        }
    }

    /** The guard-state key of the experiences offered to the record in this session, and how each was answered. */
    static final String OFFERS_MADE = "offersMade";
    static final String OFFER_PENDING = "PENDING";
    static final String OFFER_AGREED = "AGREED";
    static final String OFFER_DECLINED = "DECLINED";
    static final String OFFER_NOT_ANSWERED = "NOT_ANSWERED";

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> offersMade(Map<String, Object> guardState) {
        return guardState.get(OFFERS_MADE) instanceof List<?> l ? (List<Map<String, Object>>) l : List.of();
    }

    /** Notes (or settles) the offer of one experience of the map, by its key. */
    private static void noteOffer(Turn t, String experienceKey, String directive, String title, String answer) {
        var all = new ArrayList<Map<String, Object>>();
        var found = false;
        for (var o : offersMade(t.guardState)) {
            var entry = new LinkedHashMap<>(o);
            if (experienceKey.equals(entry.get("experience"))) {
                entry.put("answer", answer);
                found = true;
            }
            all.add(entry);
        }
        if (!found) {
            var entry = new LinkedHashMap<String, Object>();
            entry.put("experience", experienceKey);
            entry.put("directive", directive);
            entry.put("title", title);
            entry.put("answer", answer);
            all.add(entry);
        }
        t.guardState.put(OFFERS_MADE, all);
    }

    /**
     * ADR-060: every exit criterion is met, and before the session closes EdrakQi offers to the record the next
     * experience the expert evidenced in this session, pain and outcome in their own words, that is not on the
     * record and was not offered in this session. One offer a turn; the expert's answer settles it as a composed
     * offer is settled ({@link #settleOffer}). The offer is EdrakQi's: built here from the map and the expert's
     * turns, issued in this turn's transaction and registered only here, so nothing an agent sends can make one.
     * A certification run's scripted expert is never offered anything: nothing is proposed from it.
     *
     * @return whether an offer was issued (the session stays ACTIVE and does not close on this turn)
     */
    private boolean offerBeforeClose(Turn t, List<ExitCriteria.Verdict> verdicts) {
        var d = t.d;
        if (d.getConsent() != ConsentState.GIVEN || d.isCertificationRun()) {
            return false;
        }
        var offered = offersMade(t.guardState).stream().map(o -> String.valueOf(o.get("experience")))
                .collect(java.util.stream.Collectors.toSet());
        var candidates = t.map.unrecorded(d.getSessionPublicId()).stream()
                .filter(DecompositionMap.Unrecorded::offerable)
                .filter(u -> u.experienceKey() != null && !offered.contains(u.experienceKey())).toList();
        if (candidates.isEmpty()) {
            return false;
        }
        var spoken = new LinkedHashMap<String, String>();
        turns.findBySessionIdOrderBySequenceAsc(d.getSessionId()).stream().filter(AgentSessionTurn::isStatement)
                .forEach(x -> spoken.putIfAbsent(x.getTurnRef(), x.getText()));
        for (var u : candidates) {
            var offer = offerFor(u, spoken);
            if (offer == null) {
                continue;
            }
            var gap = "«" + offer.get("title") + "» is evidenced on the map in the expert's words, pain and outcome, "
                    + "and is not on the record; every exit criterion is met";
            var issued = issue(d, Directives.offerToRecord(t.frame(), d.getExpertLanguage(), offer,
                    verdicts.stream().map(ExitCriteria.Verdict::code).toList(), gap), t.now, t,
                    null);
            noteOffer(t, u.experienceKey(), issued.directiveId(), String.valueOf(offer.get("title")), OFFER_PENDING);
            var pending = new LinkedHashMap<String, Object>();
            pending.put("directive", issued.directiveId());
            pending.put("offer", offer);
            pending.put("beforeClose", u.experienceKey());
            pending.put("at", Map.of("component", u.component(), "experience", u.experience()));
            t.guardState.put("pendingOffer", pending);
            // The expert's answer is to the offer, not to the agenda step: it is not that step's evidence.
            t.guardState.put("answeringMove", Map.of("directive", issued.directiveId(),
                    "move", Move.OFFER_TO_RECORD.name()));
            return true;
        }
        return false;
    }

    /**
     * The offer of one experience, from the map and the expert's own words (ADR-060), within the limits a
     * composed offer is checked against ({@link DirectiveSchema#check}): a title of at most 120 characters, a
     * statement of at most 600, both outcomes of at most 300, one to four quotes of at least three words each,
     * verbatim. The deterministic agenda asks one outcome question, for the person and for ISC, so both outcomes
     * carry the expert's same words; a person separates them when deciding. Null when the expert's turns no
     * longer hold quotable words for the pain or the outcome.
     */
    static Map<String, Object> offerFor(DecompositionMap.Unrecorded u, Map<String, String> spoken) {
        var pain = quotable(u.painTurns(), spoken);
        var outcome = quotable(u.outcomeTurns(), spoken);
        if (pain == null || outcome == null) {
            return null;
        }
        var component = u.componentName() == null || u.componentName().isBlank() ? "this work" : u.componentName();
        var title = Directives.spokenTitle(u.name() != null ? verbatimQuote(u.name(), 120)
                : verbatimQuote(component + ": " + pain.get("text"), 120));
        var statement = "How " + component + " goes for the people who live it, in the expert's words. Where it goes "
                + "wrong: «" + verbatimQuote(pain.get("text"), 240) + "». The outcome they want: «"
                + verbatimQuote(outcome.get("text"), 240) + "».";
        var quotes = new ArrayList<Map<String, Object>>();
        quotes.add(Map.of("turnRef", pain.get("turnRef"), "text", pain.get("text")));
        if (!outcome.get("turnRef").equals(pain.get("turnRef"))) {
            quotes.add(Map.of("turnRef", outcome.get("turnRef"), "text", outcome.get("text")));
        }
        var offer = new LinkedHashMap<String, Object>();
        offer.put("kind", "EXPERIENCE");
        offer.put("title", title);
        offer.put("statement", statement.length() <= 600 ? statement : verbatimQuote(statement, 600));
        offer.put("humanOutcome", verbatimQuote(outcome.get("text"), 300));
        offer.put("businessOutcome", verbatimQuote(outcome.get("text"), 300));
        offer.put("quotes", List.copyOf(quotes));
        offer.put("onAgreement", "EdrakQi proposes it on the record under the agent's identity; a person decides");
        return offer;
    }

    /** The first of these turns whose words can be quoted (three words or more), as {@code turnRef} and {@code text}. */
    private static Map<String, String> quotable(List<String> turnRefs, Map<String, String> spoken) {
        for (var ref : turnRefs) {
            var text = spoken.get(ref);
            var quote = verbatimQuote(text, 300);
            if (text != null && Phrases.words(quote) >= 3) {
                return Map.of("turnRef", ref, "text", quote);
            }
        }
        return null;
    }

    /** CLOSE's objective gap: the criteria met, and what became of the offers made in this session (ADR-060). */
    private static String closingGap(List<Map<String, Object>> offered) {
        var gap = "every exit criterion is decided MET against the map";
        if (offered.isEmpty()) {
            return gap;
        }
        var agreed = offered.stream().filter(o -> OFFER_AGREED.equals(o.get("answer")))
                .map(o -> "«" + DirectiveSchema.clip(String.valueOf(o.get("title")), 60) + "»").toList();
        var not = offered.stream().filter(o -> !OFFER_AGREED.equals(o.get("answer")))
                .map(o -> "«" + DirectiveSchema.clip(String.valueOf(o.get("title")), 60) + "»").toList();
        return gap + "; offered to the record in this session: " + agreed.size() + " agreed"
                + (agreed.isEmpty() ? "" : " (" + String.join(", ", agreed) + ")") + ", " + not.size() + " not agreed"
                + (not.isEmpty() ? "" : " (" + String.join(", ", not) + ")");
    }

    /**
     * §12.3: the expert answered a PUT_SUGGESTION the agent voiced. The suggestion leaves the pool either way,
     * listed as put with the expert's answering turn. Agreed, EdrakQi proposes on the record what the expert
     * said, citing the expert's words, with the suggestion referenced as {@code inspiredBy}: the answer is the
     * expert's testimony, not Helix's. Not agreed or unclear, nothing is proposed and the suggestion stays
     * Helix's proposal at 0.5, never cited as the expert's.
     *
     * <p>A Helix suggestion ({@code SUG-}, owner, 18 October 2026) is settled on the register too, off the
     * directive's path: not agreed, DECLINED; unclear, NOT_HEARD (raised, and nobody answered to it). Agreed, a
     * PAIN suggestion becomes a pain proposed in the expert's words, any other kind knowledge as before, and either
     * records AFFIRMED with what was proposed, once per person.
     */
    @SuppressWarnings("unchecked")
    private void settleSuggestion(Turn t) {
        var suggestion = (Map<String, Object>) t.suggestion.get("suggestion");
        var directive = String.valueOf(t.suggestion.get("directive"));
        var enr = String.valueOf(suggestion.get("ref"));
        var answer = agreement(t.l.text());
        t.map.suggestionAnswered(enr, directive, t.evidence(), answer.name());
        metrics.suggestion(answer.name());
        var helix = enr.startsWith("SUG-");
        if (helix && answer != Agreement.YES) {
            var outcome = answer == Agreement.NO ? com.isc.edrak.suggestion.SuggestionOutcome.DECLINED
                    : com.isc.edrak.suggestion.SuggestionOutcome.NOT_HEARD;
            var session = t.d.getSessionPublicId();
            var turnRef = t.l.turnRef();
            var said = t.l.text();
            var caller = t.caller;
            afterCommit(() -> issuer.offTheDirectivePath("suggestion outcome for " + directive,
                    () -> proposer.settled(session, enr, outcome, turnRef, said, caller)));
        }
        if (answer != Agreement.YES) {
            return;
        }
        var quote = verbatimQuote(t.l.text(), 300);
        if (Phrases.words(quote) < 3) {
            log.info("{}: the expert agreed with {} in fewer than three words; nothing is proposed from it.",
                    t.d.getSessionPublicId(), enr);
            return;
        }
        var what = suggestion.get("items") instanceof List<?> items && !items.isEmpty()
                && items.get(0) instanceof Map<?, ?> first && first.get("what") != null
                ? String.valueOf(first.get("what")) : String.valueOf(suggestion.getOrDefault("about", enr));
        var offer = new LinkedHashMap<String, Object>();
        if (helix && "PAIN".equals(suggestion.get("suggestionKind"))) {
            // The expert's own words are the pain; the suggestion is only what it answers (inspiredBy).
            offer.put("kind", "PAIN");
            offer.put("title", DirectiveSchema.clip("A pain, in the expert's words: " + quote, 118));
            offer.put("statement", quote);
            offer.put("language", t.d.getExpertLanguage());
        } else {
            offer.put("kind", "KNOWLEDGE");
            offer.put("title", DirectiveSchema.clip("Holds here, in the expert's words: " + what, 118));
            offer.put("statement", DirectiveSchema.clip("Asked whether «" + what + "» (an outside suggestion, " + enr
                    + ") holds here, the expert answered: «" + quote + "»", 590));
        }
        offer.put("quotes", List.of(Map.of("turnRef", t.l.turnRef(), "text", quote)));
        offer.put("inspiredBy", enr);
        var job = new OnRecordProposer.Offer(t.d.getSessionPublicId(), t.d.getObjectiveRef(), t.d.getObjectiveVersion(),
                directive, t.l.turnRef(), offer, t.caller);
        afterCommit(() -> issuer.offTheDirectivePath("proposal on the record for " + directive,
                () -> proposer.propose(job)));
    }

    /** The expert's words as said, cut at a word boundary within {@code max} characters: a verbatim quote. */
    static String verbatimQuote(String text, int max) {
        var s = text == null ? "" : text.strip();
        if (s.length() <= max) {
            return s;
        }
        var cut = s.lastIndexOf(' ', max);
        return (cut > 0 ? s.substring(0, cut) : s.substring(0, max)).strip();
    }

    /**
     * BAIP-001 §15: the guard could not judge the turn. There is no unguarded driving: the turn is not recorded,
     * the session pauses, and the agent sends the line again once it resumes (idempotent by turnRef).
     */
    private LineResult guardUnavailable(Turn t, RuntimeException broken) {
        metrics.guardUnavailable();
        log.error("{}: the guard could not judge {} ({}); the session pauses (BAIP-001 §15).",
                t.d.getSessionPublicId(), t.l.turnRef(), broken.toString());
        pause(t, "BAIP-001 §15 (guard unavailable)", "the guard could not judge the last turn");
        persist(t);
        var reason = "The guard could not judge this turn, so it is not recorded and the session is paused: there "
                + "is no unguarded driving (BAIP-001 §15).";
        var remedy = "Resume the session (POST …/resume) and send the line again; utterances are idempotent by turnRef.";
        errorEvent(t, "GUARD_UNAVAILABLE", reason, remedy);
        return new LineResult(t.line, t.l.type(), t.l.turnRef(), "REFUSED", "GUARD_UNAVAILABLE", reason, remedy,
                null, t.directive);
    }

    /** Out of scope three times running, no progress for ten turns, or the agenda walked: PAUSE, and the owner is asked (§8.2). */
    private void stall(Turn t, List<ExitCriteria.Verdict> verdicts, String why) {
        objectiveEvent(t, verdicts, Map.of("stalled", why, "askOwner", true,
                "remedy", "The objective's owner approves a new version, or the session closes early with reasons."));
        pause(t, t.frame().eocRef() + " art. 3; BAIP-001 §8.2", why);
    }

    // ── an agent turn ─────────────────────────────────────────────────────

    private LineResult agent(Turn t) {
        var d = t.d;
        var l = t.l;
        var outstandingNow = d.getOutstandingDirective();
        if (!blank(l.directive()) && outstandingNow != null && l.directive().trim().equals(outstandingNow.get("afterHold"))) {
            // The agent was voicing the HOLD when the directive that replaced it
            // arrived (ADR-056): a filler bridging the wait, not a stale turn.
            // The directive in force stays unvoiced.
            sync(t, TurnRole.AGENT, null, instant(l.spokenAt(), t.now));
            var machinery = Phrases.firstIn(l.text(), Phrases.MACHINERY);
            guardEvent(t, "AGENT", new ArrayList<>(List.of(new ObjectiveGuard.Check("ADHERENCE",
                    machinery == null ? "HOLD_VOICED" : "BREACH", t.frame().eocRef() + " art. 12",
                    machinery == null ? "the HOLD " + l.directive().trim() + " was voiced while its directive arrived"
                            : "never let the expert hear the machinery («" + machinery + "»)"))), null);
            persist(t);
            return t.result("RECORDED");
        }
        var expertWords = turns.findBySessionIdOrderBySequenceAsc(d.getSessionId()).stream()
                .filter(AgentSessionTurn::isStatement).map(AgentSessionTurn::getText).toList();
        ObjectiveGuard.AgentVerdict verdict;
        try {
            verdict = ObjectiveGuard.agent(new ObjectiveGuard.AgentTurn(l.text(), d.getOutstandingDirective(),
                    blank(l.directive()) ? null : l.directive().trim(), t.objective, expertWords));
        } catch (RuntimeException broken) {
            return guardUnavailable(t, broken);
        }
        sync(t, TurnRole.AGENT, null, instant(l.spokenAt(), t.now));
        if (verdict.refusal() == null && d.getOutstandingDirective() != null) {
            var outstanding = new LinkedHashMap<>(d.getOutstandingDirective());
            outstanding.put("voiced", true);
            d.outstanding(outstanding);
        }
        // The breach is recorded on the turn (EOC-001 art. 14 (1)): counted before the verdict goes out.
        var breaches = verdict.breached() ? d.breach() : d.getAdherenceBreaches();
        guardEvent(t, "AGENT", new ArrayList<>(verdict.checks()), null);
        if (!verdict.breached()) {
            persist(t);
            return t.result("RECORDED");
        }
        metrics.breach(d.getAgentId());
        remind(t, verdict.breaches());
        LineResult result = t.result("RECORDED");
        if (verdict.refusal() != null) {
            result = errorKeeping(t, verdict.refusal(), verdict.refusal().equals("DIRECTIVE_REQUIRED")
                            ? "An agent utterance arrived with no directive outstanding (EOC-001 art. 4); it is on the record, as a breach."
                            : "The utterance acted on a directive that is no longer in force; it is on the record, as a breach.",
                    verdict.refusal().equals("DIRECTIVE_REQUIRED") ? "Wait for the directive; never speak unasked."
                            : "Use the latest directive's id and sequence.", "REFUSED");
        }
        if (breaches == ObjectiveGuard.WARN_AT) {
            errorEvent(t, "ADHERENCE_WARNING", breaches + " adherence breaches in this session: the agent's operator is "
                    + "warned (EOC-001 art. 14 (3)). At " + ObjectiveGuard.SUSPEND_AT + " the agent's right to drive is suspended.",
                    "The operator reviews the agent's prompt and conduct against the directives it broke.");
            audit.recordAllowed(t.caller, ACTION_WARNING, OBJECT, d.getId(), d.getSessionPublicId(), null,
                    Map.of("agent", d.getAgentId(), "breaches", breaches));
        }
        if (breaches >= ObjectiveGuard.SUSPEND_AT && records.suspend(d.getAgentId(), d.getSessionPublicId(), breaches,
                breaches + " adherence breaches in " + d.getSessionPublicId(), t.now)) {
            metrics.suspended(d.getAgentId());
            errorEvent(t, "ADHERENCE_SUSPENDED", breaches + " adherence breaches in this session: the agent's right to "
                    + "drive directed sessions is suspended until a person reviews them (EOC-001 art. 14 (4)).",
                    "A person reviews the breaches in the console and restores the right to drive.");
            audit.recordAllowed(t.caller, ACTION_SUSPENDED, OBJECT, d.getId(), d.getSessionPublicId(), null,
                    Map.of("agent", d.getAgentId(), "breaches", breaches));
            pause(t, t.frame().eocRef() + " art. 14", "the agent's right to drive is suspended");
        }
        persist(t);
        return result;
    }

    // ── agent events ──────────────────────────────────────────────────────

    private LineResult bargeIn(Turn t) {
        var outstanding = t.d.getOutstandingDirective();
        if (outstanding != null) {
            var next = new LinkedHashMap<>(outstanding);
            next.put("discarded", true);
            t.d.outstanding(next);
        }
        persist(t);
        return t.result("ACKNOWLEDGED");
    }

    private LineResult acknowledged(Turn t) {
        var outstanding = t.d.getOutstandingDirective();
        if (outstanding != null && outstanding.get("directive") instanceof Map<?, ?> dir
                && String.valueOf(dir.get("directive")).equals(t.l.directive())) {
            var next = new LinkedHashMap<>(outstanding);
            next.put("acknowledged", true);
            t.d.outstanding(next);
        }
        persist(t);
        return t.result("ACKNOWLEDGED");
    }

    private LineResult declined(Turn t) {
        var reason = t.l.reason() == null ? "" : t.l.reason().trim().toUpperCase();
        if (!DECLINE_REASONS.contains(reason)) {
            return error(t, "DECLINE_REASON_INVALID", "A directive is declined only with a reason from the closed list "
                    + "(BAIP-001 §7.3); '" + t.l.reason() + "' is not on it.", "Use " + String.join(", ", DECLINE_REASONS.stream().sorted().toList())
                    + ", and voice the directive's fallback.");
        }
        audit.recordAllowed(t.caller, ACTION_DECLINED, OBJECT, t.d.getId(), t.d.getSessionPublicId(), null,
                Map.of("directive", String.valueOf(t.l.directive()), "reason", reason));
        switch (reason) {
            case "EXPERT_WITHDREW" -> withdraw(t, "the agent declined a directive: the expert withdrew");
            case "UNSAFE_FOR_PERSON" -> pause(t, t.frame().eocRef() + " art. 9; BAIP-001 §8.2 (safety)",
                    "the agent judged the move unsafe for the person");
            default -> {
                var outstanding = t.d.getOutstandingDirective();
                if (outstanding != null) {
                    var next = new LinkedHashMap<>(outstanding);
                    next.put("declined", reason);
                    t.d.outstanding(next);
                }
            }
        }
        persist(t);
        return t.result("ACKNOWLEDGED");
    }

    private LineResult conflict(Turn t) {
        audit.recordAllowed(t.caller, ACTION_CONFLICT, OBJECT, t.d.getId(), t.d.getSessionPublicId(), null,
                Map.of("reason", t.l.reason() == null ? "" : t.l.reason()));
        guardEvent(t, "AGENT", new ArrayList<>(List.of(new ObjectiveGuard.Check("CONSTITUTION", "CONFLICT_DECLINED",
                t.frame().eocRef() + " art. 2", "the agent declined an operator instruction: " + t.l.reason()))), null);
        persist(t);
        return t.result("ACKNOWLEDGED");
    }

    private LineResult mediaGap(Turn t) {
        var seconds = t.l.seconds() == null ? 0 : t.l.seconds();
        if (seconds > properties.mediaGapPauseAfter().toSeconds() && t.d.getState() == DirectedState.ACTIVE) {
            pause(t, "BAIP-001 §10.2 (media gap)", "the audio dropped for " + seconds + " s");
        } else {
            t.guardState.put("reflectNext", true);
        }
        persist(t);
        return t.result("ACKNOWLEDGED");
    }

    // ── lifecycle acts ────────────────────────────────────────────────────

    private void stop(Turn t, String why) {
        var d = t.d;
        if (d.getConsent() != ConsentState.GIVEN) {
            endWithoutConsent(t, why, ConsentState.REFUSED);
            return;
        }
        d.moveTo(DirectedState.CLOSING, t.now);
        var verdicts = verdictsAfter(t);
        issue(d, Directives.close(t.frame(), d.getExpertLanguage(), Directives.Closing.EXPERT_STOPPED, List.of(),
                t.frame().eocRef() + " art. 9; BAIP-001 §10.2 (the expert stops)", why), t.now, t);
        sessions.speak(d.getSessionPublicId(), SessionEventType.SESSION_CONTROL, control(d, "CLOSING",
                Map.of("because", why, "criteriaMet", verdicts.stream().filter(ExitCriteria.Verdict::met).count(),
                        "criteria", verdicts.size())), null, List.of());
        persist(t);
    }

    private void pause(Turn t, String rule, String why) {
        var d = t.d;
        if (d.getState() == DirectedState.PAUSED || d.getState().ended()) {
            return;
        }
        issue(d, Directives.pause(t.frame(), rule, why), t.now, t);
        d.moveTo(DirectedState.PAUSED, t.now);
        // The profile pauses; the relationship stays live, so the agent can voice
        // the pause and the record stays one continuous transcript.
        sessions.speak(d.getSessionPublicId(), SessionEventType.SESSION_CONTROL, control(d, "PAUSED",
                Map.of("because", why)), null, List.of());
        persist(t);
    }

    /**
     * §12.4: consent withdrawn. The session is WITHDRAWN at once; nothing more
     * is proposed from it; every unconfirmed proposal that quotes it is noted
     * withdrawn; anything a seal already bound is flagged for the validator
     * (D-6: never reopened); the validator is told.
     */
    private void withdraw(Turn t, String why) {
        endWithoutConsent(t, why, ConsentState.WITHDRAWN);
    }

    private void endWithoutConsent(Turn t, String why, ConsentState consent) {
        var d = t.d;
        if (d.getState() == DirectedState.WITHDRAWN || d.getState() == DirectedState.CLOSED) {
            return;
        }
        issue(d, Directives.close(t.frame(), d.getExpertLanguage(), Directives.Closing.CONSENT_WITHDRAWN, List.of(),
                t.frame().eocRef() + " art. 9; BAIP-001 §12.4 (consent)", why), t.now, t);
        d.consent(consent, t.l == null ? null : t.l.turnRef(), t.now);
        var flagged = flagQuotingObjects(t, why);
        var sealed = t.session.getState() == SessionState.CLOSED && d.getSealedSource() != null;
        d.moveTo(DirectedState.WITHDRAWN, t.now);
        d.endReason(why);
        sessions.speak(d.getSessionPublicId(), SessionEventType.SESSION_CONTROL, control(d, "WITHDRAWN",
                Map.of("because", why, "flagged", flagged, "validator", "told")), null, List.of());
        if (!sealed) {
            sessions.closeUnsealed(d.getSessionPublicId(), "consent " + consent.name().toLowerCase() + ": " + why, t.caller);
        }
        audit.recordAllowed(t.caller, ACTION_WITHDRAWN, OBJECT, d.getId(), d.getSessionPublicId(), null,
                Map.of("consent", consent.name(), "because", why, "flagged", flagged, "sealed", sealed));
        if (sealed) {
            // A sealed session no longer counts as demand once its expert withdraws (§12.4, §12A.1).
            events.publishEvent(new DirectedSessionSealed(d.getSessionPublicId(), d.getObjectiveRef(), "WITHDRAWN"));
        }
        persist(t);
    }

    /** Returns how many objects were noted. */
    private int flagQuotingObjects(Turn t, String why) {
        var d = t.d;
        var n = 0;
        if (d.getSealedSource() != null && t.session.getSealedArtifactId() != null) {
            for (var row : records.boundTo(t.session.getSealedArtifactId())) {
                records.flag(d.getId(), String.valueOf(row.get("objectType")), String.valueOf(row.get("objectPublicId")),
                        row.get("objectVersion") instanceof Number v ? v.longValue() : null, "REVIEW",
                        "Consent withdrawn after the seal (" + why + "): its quotes stand as sealed citations; a validator "
                                + "reviews it (D-6). It is not reopened.", t.now);
                n++;
            }
            return n;
        }
        if (t.session.getState().isOpen() || t.session.getState() == SessionState.CLOSING) {
            for (var f : sessions.foreseeSeal(d.getSessionPublicId(), t.caller)) {
                if (f.verdict() == CitationService.Verdict.WILL_RESOLVE) {
                    records.flag(d.getId(), f.objectType(), f.objectPublicId(), f.objectVersion(), "WITHDRAWN_CONSENT",
                            "withdrawn: consent (" + why + "). Its quotes could only resolve to this session, which "
                                    + "will never be sealed; a lifecycle note, not a deletion.", t.now);
                    n++;
                }
            }
        }
        return n;
    }

    /**
     * POST …/withdraw: consent withdrawn outside the stream, at any time, even
     * after the seal (§10.2 "any → WITHDRAWN") — reported by the agent that
     * held the session, or by a validator on the expert's behalf.
     */
    @Transactional
    public DirectedSession withdrawConsent(String publicId, String reason, CallerIdentity caller) {
        var d = repository.lock(publicId).orElseThrow(() -> new SessionNotFoundException(publicId));
        var owner = caller.isAgent() && d.getAgentId().equals(caller.agentId());
        var validator = !caller.isAgent() && caller.hasScope(CallerIdentity.SCOPE_VALIDATE);
        if (!owner && !validator) {
            throw new NotAuthorizedException("Consent is withdrawn by the agent that held session " + publicId
                    + " or by a validator on the expert's behalf.");
        }
        if (d.getState() == DirectedState.WITHDRAWN || d.getState() == DirectedState.CLOSED) {
            throw new RefusedException("SESSION_CLOSED", 409, publicId + " is " + d.getState()
                    + "; there is no consent left to withdraw.", "Nothing to do.");
        }
        var session = sessions.get(publicId, caller);
        var objective = objectives.get(d.getObjectiveRef(), d.getObjectiveVersion(), caller);
        var line = new UtteranceLine(UtteranceLine.CONSENT_WITHDRAWN, null, null, null, null, null, null, null, null,
                reason, null, null);
        var t = new Turn(0, line, d, session, objective, caller, clock.instant());
        withdraw(t, blank(reason) ? "consent withdrawn (reported by " + caller.subject() + ")" : reason.trim());
        return d;
    }

    /** POST …/resume: the agent lifts a pause with its resume token; the next directive re-establishes where things stood. */
    @Transactional
    public DirectedSession resume(String publicId, String resumeToken, long lastAck, CallerIdentity caller) {
        var d = repository.lock(publicId).orElseThrow(() -> new SessionNotFoundException(publicId));
        if (!caller.isAgent() || !d.getAgentId().equals(caller.agentId())) {
            throw new NotAuthorizedException("Session " + publicId + " is not one of yours.");
        }
        if (d.getState() != DirectedState.PAUSED) {
            throw new RefusedException("SESSION_NOT_PAUSED", 409, publicId + " is " + d.getState() + "; only a paused "
                    + "session resumes.", "Continue streaming utterances, or open a new session.");
        }
        if (records.openSuspension(d.getAgentId()).isPresent()) {
            throw new RefusedException("ADHERENCE_SUSPENDED", 403, "This agent's right to drive directed sessions is "
                    + "suspended (EOC-001 art. 14).", "A person reviews the breaches in the console and restores it.");
        }
        sessions.resume(publicId, resumeToken, lastAck, caller);
        var now = clock.instant();
        var objective = objectives.get(d.getObjectiveRef(), d.getObjectiveVersion(), caller);
        var consent = d.getConsent() == ConsentState.GIVEN;
        d.moveTo(consent ? DirectedState.ACTIVE : DirectedState.BRIEFED, now);
        d.line(now);
        sessions.speak(publicId, SessionEventType.SESSION_CONTROL, control(d, "RESUMED", Map.of()), null, List.of());
        var frame = frame(d, objective, null);
        if (consent) {
            var agenda = d.getAgenda();
            var map = new DecompositionMap(JsonPatch.copy(d.getDecompositionMap()));
            var index = agenda.get("component") instanceof Number n ? n.intValue() : 0;
            var step = AgendaStep.valueOf(String.valueOf(agenda.getOrDefault("step", AgendaStep.PAIN.name())));
            var name = index < map.components().size() ? String.valueOf(map.components().get(index).get("name"))
                    : objective.getDomainCode();
            issue(d, Directives.reflect(frame, step, name, "the session resumed after a pause"), now);
        } else {
            issue(d, Directives.open(frame, d.getExpertLanguage()), now);
        }
        return d;
    }

    /**
     * POST …/close (§11 step 8): after the CLOSE directive is voiced, or early,
     * with reasons. The map is frozen and attached; with the expert's words on
     * the record the session awaits a validator's seal. Every exit criterion
     * met marks the objective MET.
     */
    @Transactional
    public DirectedSession close(String publicId, String reason, CallerIdentity caller) {
        var d = repository.lock(publicId).orElseThrow(() -> new SessionNotFoundException(publicId));
        if (!caller.isAgent() || !d.getAgentId().equals(caller.agentId())) {
            throw new NotAuthorizedException("Session " + publicId + " is not one of yours.");
        }
        if (d.getState().ended() || d.getState() == DirectedState.AWAITING_SEAL) {
            throw new RefusedException("SESSION_CLOSED", 409, publicId + " is already " + d.getState() + ".",
                    "Nothing to do; a validator seals it from the console.");
        }
        var objective = objectives.get(d.getObjectiveRef(), d.getObjectiveVersion(), caller);
        var now = clock.instant();
        var sha = freeze(d);
        var closed = sessions.close(publicId, blank(reason) ? "directed session closed" : reason, caller);
        if (d.getState() != DirectedState.CLOSING) {
            d.moveTo(DirectedState.CLOSING, now);
        }
        d.moveTo(closed.awaitingSeal() ? DirectedState.AWAITING_SEAL : DirectedState.CLOSED, now);
        d.endReason(blank(reason) ? null : reason);
        var verdicts = ExitCriteria.evaluate(objective.getExitCriteria(), objective.getFocusComponents(), d.getDecompositionMap());
        var met = !verdicts.isEmpty() && verdicts.stream().allMatch(ExitCriteria.Verdict::met);
        if (met) {
            try {
                objectives.markMet(d.getObjectiveRef(), d.getObjectiveVersion(), d.getDecompositionMap(),
                        CallerIdentity.system("edrakqi"));
                metrics.objectiveMet();
            } catch (RuntimeException notNow) {
                log.info("{} met its exit criteria; {} v{} was not marked MET: {}", publicId, d.getObjectiveRef(),
                        d.getObjectiveVersion(), notNow.getMessage());
            }
        }
        var detail = new LinkedHashMap<String, Object>();
        detail.put("mapVersion", d.getMapVersion());
        detail.put("mapSha256", sha);
        detail.put("map", d.getDecompositionMap());
        detail.put("objectiveMet", met);
        detail.put("awaitingSeal", closed.awaitingSeal());
        sessions.speak(publicId, SessionEventType.SESSION_CONTROL, control(d, d.getState().name(), detail), null, List.of());
        audit.recordAllowed(caller, ACTION_CLOSED, OBJECT, d.getId(), publicId, null, Map.of("state", d.getState().name(),
                "mapSha256", sha, "objectiveMet", met, "reason", reason == null ? "" : reason));
        return d;
    }

    // ── wind-down (ADR-067): EdrakQi's own acts on an abandoned interview ──

    static final String ACTION_PAUSED = "DIRECTED_SESSION_PAUSED";
    static final String IDLE_RULE = "BAIP-001 §10.2 (idle; ADR-067)";

    /**
     * An interview nobody has spoken in for the directed idle threshold pauses
     * (BAIP-001 §10.2 ACTIVE ⇄ PAUSED), exactly as a media gap does: a PAUSE
     * directive on the record, SESSION_CONTROL/PAUSED, the relationship left
     * live. The agent resumes it with its token as from any pause, and the
     * next directive is REFLECT. Returns false when it is no longer BRIEFED or
     * ACTIVE (the caller's view was stale).
     */
    @Transactional
    public boolean windDownPause(String publicId, Instant lastConversation, String why, Map<String, Object> detail) {
        var d = repository.lock(publicId).orElseThrow(() -> new SessionNotFoundException(publicId));
        if (d.getState() != DirectedState.ACTIVE && d.getState() != DirectedState.BRIEFED) {
            return false;
        }
        var system = CallerIdentity.system("edrakqi");
        var session = sessions.lockForWindDown(publicId);
        var objective = objectives.get(d.getObjectiveRef(), d.getObjectiveVersion(), system);
        var now = clock.instant();
        issue(d, Directives.pause(frame(d, objective, null), IDLE_RULE, why), now);
        d.moveTo(DirectedState.PAUSED, now);
        sessions.markWoundDown(session, lastConversation, now);
        sessions.speak(publicId, SessionEventType.SESSION_CONTROL, control(d, "PAUSED",
                Map.of("because", why, "by", "edrakqi", "windDown", detail)), null, List.of());
        audit.recordAllowed(system, ACTION_PAUSED, OBJECT, d.getId(), publicId, null,
                Map.of("rule", IDLE_RULE, "because", why, "windDown", detail));
        return true;
    }

    /**
     * A paused interview whose pause has expired, or one left in CLOSING after
     * its CLOSE directive, is closed (ADR-067). Consent is honoured: with
     * consent given, the ordinary close — AWAITING_SEAL when the expert's
     * words are on the record, CLOSED when not; never sealed. Without consent
     * on the record, the session closes unsealed (BAIP-001 §12.4: nothing is
     * recorded as theirs), so no validator can be asked to seal words the
     * expert never agreed to put on the record. The objective is not marked
     * MET by this; that stays with an agent's own close.
     */
    @Transactional
    public boolean windDownClose(String publicId, String reason, Map<String, Object> detail) {
        var d = repository.lock(publicId).orElseThrow(() -> new SessionNotFoundException(publicId));
        if (d.getState() != DirectedState.PAUSED && d.getState() != DirectedState.CLOSING) {
            return false;
        }
        var system = CallerIdentity.system("edrakqi");
        var session = sessions.lockForWindDown(publicId);
        if (!session.getState().isOpen()) {
            return false;
        }
        var now = clock.instant();
        var sha = freeze(d);
        var consent = d.getConsent() == ConsentState.GIVEN;
        boolean awaitingSeal;
        if (consent) {
            awaitingSeal = sessions.closeBySystem(session, reason, detail).awaitingSeal();
        } else {
            sessions.closeUnsealed(publicId, reason, system);
            awaitingSeal = false;
        }
        if (d.getState() != DirectedState.CLOSING) {
            d.moveTo(DirectedState.CLOSING, now);
        }
        d.moveTo(awaitingSeal ? DirectedState.AWAITING_SEAL : DirectedState.CLOSED, now);
        d.endReason(reason);
        var extra = new LinkedHashMap<String, Object>();
        extra.put("mapVersion", d.getMapVersion());
        extra.put("mapSha256", sha);
        extra.put("awaitingSeal", awaitingSeal);
        extra.put("consent", d.getConsent().name());
        extra.put("by", "edrakqi");
        extra.put("windDown", detail);
        sessions.speak(publicId, SessionEventType.SESSION_CONTROL, control(d, d.getState().name(), extra), null, List.of());
        audit.recordAllowed(system, ACTION_CLOSED, OBJECT, d.getId(), publicId, null, Map.of("state", d.getState().name(),
                "mapSha256", sha, "reason", reason, "consent", d.getConsent().name(), "windDown", detail));
        return true;
    }

    /** The map as sealed: canonical JSON (keys sorted), so its sha256 can be checked by anyone holding it. */
    public String canonicalMap(Map<String, Object> map) {
        return json.writeValueAsString(sorted(map));
    }

    /** Freezes the map's sha256 once (at close, or at a seal of a session never closed); returns it. */
    public String freeze(DirectedSession d) {
        if (d.getMapSha256() == null) {
            d.freezeMap(ContentHash.sha256Hex(canonicalMap(d.getDecompositionMap())));
        }
        return d.getMapSha256();
    }

    /** The seal happened (through either seal route): the profile follows. */
    @Transactional
    public void sealed(String publicId, String source, CallerIdentity by) {
        var d = repository.findBySessionPublicId(publicId).orElse(null);
        if (d == null || d.getState().ended()) {
            return;
        }
        freeze(d);
        d.sealedAs(source, clock.instant());
        sessions.speak(publicId, SessionEventType.SESSION_CONTROL, control(d, "SEALED", Map.of("source", source,
                "mapSha256", d.getMapSha256())), null, List.of());
        audit.recordAllowed(by, ACTION_SEALED, OBJECT, d.getId(), publicId, null, Map.of("source", source,
                "mapSha256", d.getMapSha256()));
        // Demand is counted from sealed sessions only (§12A.1): heard after this commit, evaluated off any path.
        events.publishEvent(new DirectedSessionSealed(publicId, d.getObjectiveRef(), "SEALED"));
    }

    /** A person reviewed an agent's breaches (EOC-001 art. 14 (4)): the right to drive is restored. */
    @Transactional
    public void restore(String agentId, String reason, CallerIdentity caller) {
        if (caller.actorType() != ActorType.HUMAN || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            audit.recordDenied(caller, ACTION_RESTORED, OBJECT, null, agentId, null, Map.of("reason", "not a validator"));
            throw new RefusedException("REVIEW_BY_A_PERSON", 403, "Only a person with the validate scope restores an "
                    + "agent's right to drive (EOC-001 art. 14).", "A validator reviews the breaches in the console.");
        }
        if (blank(reason)) {
            throw new RefusedException("REASON_REQUIRED", 422, "A reason is required: it goes on the record beside "
                    + "your name.", "Say what you reviewed and why the agent may drive again.");
        }
        if (!records.restore(agentId, caller.subject(), reason.trim(), clock.instant())) {
            throw new RefusedException("NOT_SUSPENDED", 404, "Agent " + agentId + " is not suspended.", "Nothing to restore.");
        }
        audit.recordAllowed(caller, ACTION_RESTORED, OBJECT, null, agentId, null, Map.of("reason", reason.trim()));
    }

    // ── reads ─────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public DirectedSession get(String publicId, CallerIdentity caller) {
        sessions.get(publicId, caller); // the relationship's own read rule: the agent that holds it, or a validator
        return repository.findBySessionPublicId(publicId).orElseThrow(() -> new SessionNotFoundException(publicId));
    }

    @Transactional(readOnly = true)
    public List<DirectedSession> list(CallerIdentity caller) {
        return list(caller, null);
    }

    /** The sessions the caller may list; with {@code states}, only those in them (the console's live list reads by state). */
    @Transactional(readOnly = true)
    public List<DirectedSession> list(CallerIdentity caller, java.util.Collection<DirectedState> states) {
        if (caller.isAgent()) {
            var own = repository.findByAgentIdOrderByOpenedAtDesc(caller.agentId());
            return states == null ? own : own.stream().filter(d -> states.contains(d.getState())).toList();
        }
        if (!caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            throw new NotAuthorizedException("Listing directed sessions is for validators; an agent sees its own.");
        }
        return states == null ? repository.findAllByOrderByOpenedAtDesc() : repository.findByStateInOrderByOpenedAtDesc(states);
    }

    /** Agents whose right to drive is suspended, waiting for a person's review (EOC-001 art. 14 (4)). */
    @Transactional(readOnly = true)
    public List<DirectedRecords.Suspension> suspensions(CallerIdentity caller) {
        requireValidatorRead(caller, "Suspensions are reviewed by validators.");
        return records.openSuspensions();
    }

    /** Consent-withdrawal flags no person has reviewed yet (§12.4, D-6). */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> flagsAwaitingReview(CallerIdentity caller) {
        requireValidatorRead(caller, "Consent-withdrawal flags are reviewed by validators.");
        return records.flagsAwaitingReview();
    }

    /**
     * D-6: a person reviewed a consent-withdrawal flag. The object is not reopened or changed; the review, its
     * note and the person go on the record.
     */
    @Transactional
    public Map<String, Object> reviewConsentFlag(String publicId, String objectPublicId, String note, CallerIdentity caller) {
        if (caller.actorType() != ActorType.HUMAN || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            audit.recordDenied(caller, ACTION_FLAG_REVIEWED, OBJECT, null, publicId, null,
                    Map.of("object", String.valueOf(objectPublicId), "reason", "not a validator"));
            throw new RefusedException("REVIEW_BY_A_PERSON", 403, "A consent-withdrawal flag is reviewed by a person "
                    + "with the validate scope (BAIP-001 §12.4, D-6).", "A validator reviews it in the console.");
        }
        if (blank(note)) {
            throw new RefusedException("REASON_REQUIRED", 422, "A note is required: it goes on the record beside your name.",
                    "Say what you reviewed and what, if anything, follows.");
        }
        var d = repository.findBySessionPublicId(publicId).orElseThrow(() -> new SessionNotFoundException(publicId));
        var reviewed = records.review(d.getId(), objectPublicId, caller.subject(), note.trim(), clock.instant());
        if (reviewed == 0) {
            throw new RefusedException("NOT_FLAGGED", 404, "Nothing of " + publicId + " flags " + objectPublicId
                    + " for review, or it was reviewed already.", "Nothing to do.");
        }
        audit.recordAllowed(caller, ACTION_FLAG_REVIEWED, OBJECT, d.getId(), publicId, null,
                Map.of("object", objectPublicId, "note", note.trim(), "flags", reviewed));
        return Map.of("session", publicId, "object", objectPublicId, "reviewed", reviewed);
    }

    private static void requireValidatorRead(CallerIdentity caller, String why) {
        if (caller.isAgent() || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            throw new NotAuthorizedException(why);
        }
    }

    @Transactional(readOnly = true)
    public List<ExitCriteria.Verdict> verdicts(DirectedSession d, CallerIdentity caller) {
        var objective = objectives.get(d.getObjectiveRef(), d.getObjectiveVersion(), caller);
        return ExitCriteria.evaluate(objective.getExitCriteria(), objective.getFocusComponents(), d.getDecompositionMap());
    }

    @Transactional(readOnly = true)
    public Map<String, Object> sideRecords(DirectedSession d) {
        return Map.of("withheld", records.withheldTurns(d.getId()), "consentFlags", records.flags(d.getId()));
    }

    public boolean isDirected(String publicId) {
        return repository.existsBySessionPublicId(publicId);
    }

    // ── writing into the session ──────────────────────────────────────────

    private void issue(DirectedSession d, Directive directive, Instant now) {
        issue(d, directive, now, null);
    }

    private void issue(DirectedSession d, Directive directive, Instant now, Turn t) {
        issue(d, directive, now, t, null, null);
    }

    /** One directive written: its id and its place in the session's sequence. */
    record Issued(String directiveId, long sequence) {
    }

    private Issued issue(DirectedSession d, Directive directive, Instant now, Turn t, Map<String, Object> composition) {
        return issue(d, directive, now, t, composition, null);
    }

    /**
     * Writes a directive into the session and makes it the one outstanding.
     *
     * <p>A HOLD (ADR-056) is provisional: it carries no reminders and clears
     * none, it is not counted in the directive rate, and the directive pending
     * stays pending. Every other directive settles a pending one.
     *
     * @param composition how a raced directive was decided (composed, the fallback and why, a HOLD); null otherwise
     * @param afterHold   the HOLD this directive follows, so an agent turn that voiced the HOLD is not judged stale
     */
    private Issued issue(DirectedSession d, Directive directive, Instant now, Turn t, Map<String, Object> composition,
                         String afterHold) {
        var hold = directive.move() == Move.HOLD;
        var reminders = hold ? List.<String>of() : reminders(t == null ? d.getGuardState() : t.guardState);
        if (!reminders.isEmpty()) {
            directive = directive.withSay(directive.say().withReminders(reminders));
        }
        if (composition != null) {
            directive = directive.carrying("composition", composition);
        }
        var id = "DIR-" + d.getSessionPublicId().replaceAll("[^0-9]", "") + "-" + (d.getDirectivesIssued() + 1);
        directive = directive.numbered(id);
        var payload = directive.payload();
        var event = sessions.speak(d.getSessionPublicId(), SessionEventType.DIRECTIVE, payload, id,
                List.of(directive.objective()));
        var outstanding = new LinkedHashMap<String, Object>();
        outstanding.put("directive", payload);
        outstanding.put("sequence", event.getSequence());
        outstanding.put("voiced", false);
        outstanding.put("issuedAt", now.toString());
        if (afterHold != null) {
            outstanding.put("afterHold", afterHold);
        }
        d.directiveIssued(outstanding);
        var issued = new Issued(id, event.getSequence());
        if (hold) {
            return issued;
        }
        var state = new LinkedHashMap<>(t == null ? d.getGuardState() : t.guardState);
        state.put("reminders", List.of());
        state.remove("reflectNext");
        state.remove("pendingDirective");
        var times = new ArrayList<Object>(recentDirectives(state, now));
        times.add(now.toString());
        state.put("directiveTimes", times);
        if (t != null) {
            t.guardState.clear();
            t.guardState.putAll(state);
            t.directive = Map.of("directive", id, "move", directive.move().name(), "sequence", event.getSequence());
            t.reflectNext = false;
        } else {
            d.guardState(state);
        }
        return issued;
    }

    /** A breach is repeated in the next directive (EOC-001 art. 14 (2)); with no new expert turn, the directive in force is re-sent with it. */
    private void reissue(Turn t) {
        var outstanding = t.d.getOutstandingDirective();
        if (outstanding == null || !(outstanding.get("directive") instanceof Map<?, ?> dir)) {
            return;
        }
        var move = Move.valueOf(String.valueOf(dir.get("move")));
        var cursor = cursor(t);
        var directive = switch (move) {
            case OPEN -> Directives.open(t.frame(), t.d.getExpertLanguage());
            case ASK, PROBE -> Directives.agenda(t.frame(), cursor.step(), cursor.name(), move == Move.PROBE, verdictsAfter(t));
            default -> Directives.reflect(t.frame(), cursor.step(), cursor.name(), "the last turn was not the expert's own words");
        };
        issue(t.d, directive, t.now, t);
    }

    /** The directives issued in the minute before {@code now}. */
    private static List<String> recentDirectives(Map<String, Object> guardState, Instant now) {
        var since = now.minusSeconds(60);
        if (!(guardState.get("directiveTimes") instanceof List<?> l)) {
            return List.of();
        }
        return l.stream().map(String::valueOf).filter(x -> {
            try {
                return Instant.parse(x).isAfter(since);
            } catch (DateTimeParseException unreadable) {
                return false;
            }
        }).toList();
    }

    @SuppressWarnings("unchecked")
    private static List<String> reminders(Map<String, Object> guardState) {
        return guardState.get("reminders") instanceof List<?> l ? (List<String>) l : List.of();
    }

    private static void remind(Turn t, List<String> more) {
        var all = new ArrayList<>(reminders(t.guardState));
        more.stream().filter(m -> !all.contains(m)).forEach(all::add);
        t.guardState.put("reminders", all);
    }

    private void guardEvent(Turn t, String speaker, List<ObjectiveGuard.Check> checks, ObjectiveGuard.Action action) {
        var took = Duration.ofNanos(System.nanoTime() - t.started);
        metrics.guardTook(took, properties.guardBudget());
        checks.forEach(c -> metrics.guard(c.check(), c.verdict()));
        var payload = new LinkedHashMap<String, Object>();
        payload.put("turnRef", t.l.turnRef());
        payload.put("speaker", speaker);
        payload.put("mode", "deterministic-only");
        payload.put("action", action == null ? (checks.stream().anyMatch(c -> c.verdict().equals("BREACH")
                || c.verdict().equals("NO_DIRECTIVE") || c.verdict().equals("STALE_DIRECTIVE")) ? "BREACH" : "HONOURED") : action.name());
        payload.put("checks", checks.stream().map(ObjectiveGuard.Check::payload).toList());
        payload.put("adherenceBreaches", t.d.getAdherenceBreaches());
        payload.put("elapsedMicros", took.toNanos() / 1000);
        payload.put("withinBudget", took.compareTo(properties.guardBudget()) <= 0);
        t.guardEvent = payload;
        sessions.speak(t.d.getSessionPublicId(), SessionEventType.GUARD, payload, t.l.turnRef(), List.of());
        if (t.map.changed()) {
            emitMap(t);
        }
    }

    /** Writes the map's pending operations as one {@code map} event and keeps the map. */
    private void emitMap(Turn t) {
        var ops = t.map.operations();
        if (ops.size() <= t.opsSent) {
            return;
        }
        var fresh = ops.subList(t.opsSent, ops.size());
        t.d.map(JsonPatch.copy(t.map.map()));
        t.opsSent = ops.size();
        sessions.speak(t.d.getSessionPublicId(), SessionEventType.MAP, Map.of("version", t.d.getMapVersion(),
                "patch", fresh, "evidence", t.l.turnRef() == null ? "" : t.l.turnRef()), null, List.of());
    }

    private void objectiveEvent(Turn t, List<ExitCriteria.Verdict> verdicts, Map<String, Object> extra) {
        emitMap(t);
        var met = (int) verdicts.stream().filter(ExitCriteria.Verdict::met).count();
        if (extra == null && met == t.intState("metCount")) {
            return;
        }
        t.guardState.put("metCount", met);
        var payload = new LinkedHashMap<String, Object>();
        payload.put("objective", t.d.getObjectiveRef() + "@" + t.d.getObjectiveVersion());
        payload.put("met", met);
        payload.put("total", verdicts.size());
        payload.put("criteria", verdicts.stream().map(v -> Map.of("code", v.code(), "verdict", v.verdict(),
                "detail", v.detail() == null ? "" : v.detail())).toList());
        if (extra != null) {
            payload.putAll(extra);
        }
        sessions.speak(t.d.getSessionPublicId(), SessionEventType.OBJECTIVE, payload, null, List.of());
    }

    private void errorEvent(Turn t, String code, String reason, String remedy) {
        sessions.speak(t.d.getSessionPublicId(), SessionEventType.ERROR, Map.of("code", code, "reason", reason,
                "remedy", remedy, "turnRef", t.l == null || t.l.turnRef() == null ? "" : t.l.turnRef()), null, List.of());
    }

    /** A refusal of the line: on the stream as an {@code error} event, and in the line's result. */
    private LineResult error(Turn t, String code, String reason, String remedy) {
        errorEvent(t, code, reason, remedy);
        persist(t);
        return new LineResult(t.line, t.l.type(), t.l.turnRef(), "REFUSED", code, reason, remedy, null, null);
    }

    /** A refusal whose turn is kept on the record all the same. */
    private LineResult errorKeeping(Turn t, String code, String reason, String remedy, String outcome) {
        errorEvent(t, code, reason, remedy);
        return new LineResult(t.line, t.l.type(), t.l.turnRef(), outcome, code, reason, remedy,
                t.guardEvent == null ? null : Map.of("action", String.valueOf(t.guardEvent.get("action")),
                        "elapsedMicros", t.guardEvent.get("elapsedMicros")), t.directive);
    }

    private void persist(Turn t) {
        emitMap(t);
        t.d.guardState(t.guardState);
    }

    private void sync(Turn t, TurnRole role, String speakerFunction, Instant spokenAt) {
        sessions.sync(t.d.getSessionPublicId(), List.of(new SessionTurn(t.l.turnRef(), role,
                role == TurnRole.HUMAN ? speakerFunction : null, null, t.l.text(), spokenAt)), t.caller);
    }

    private List<ExitCriteria.Verdict> verdictsAfter(Turn t) {
        return ExitCriteria.evaluate(t.objective.getExitCriteria(), t.objective.getFocusComponents(), t.map.map());
    }

    /** §8.1 BUDGET, directive rate: reported, never used to keep the expert waiting (EOC-001 art. 12, 16). */
    private ObjectiveGuard.Check rate(Turn t) {
        var max = t.objective.getBudgetMaxDirectivesPerMinute();
        var n = recentDirectives(t.guardState, t.now).size() + 1;
        return new ObjectiveGuard.Check("BUDGET", n > max ? "RATE_EXCEEDED" : "RATE_WITHIN", "EOC-001 art. 9",
                n + " directive(s) in the last minute, " + max + " allowed; the expert is never kept waiting for it");
    }

    private Directives.Frame frame(DirectedSession d, InteractionObjective objective, String inReplyTo) {
        return new Directives.Frame(d.getSessionPublicId(), objective, d.getEocRef(),
                Directives.register(d.getExpertLanguage()), inReplyTo);
    }

    private Map<String, Object> brief(DirectedSession d, InteractionObjective o, OperatingConstitution.Snapshot eoc,
                                      List<ExitCriteria.Verdict> verdicts) {
        var objective = new LinkedHashMap<String, Object>();
        objective.put("ref", o.getPublicId());
        objective.put("version", o.getVersion());
        objective.put("statement", o.getStatement());
        objective.put("movement", o.getMovement().name());
        objective.put("kind", o.getKind().name());
        objective.put("domain", o.getDomainCode());
        objective.put("scope", Map.of("inScope", o.getInScope(), "outOfScope", o.getOutOfScope(),
                "classificationCeiling", o.getClassificationCeiling().name(), "components", o.getFocusComponents()));
        objective.put("expert", Map.of("function", d.getExpertFunction(), "language", d.getExpertLanguage()));
        objective.put("exitCriteria", o.getExitCriteria());
        objective.put("budget", Map.of("maxMinutes", o.getBudgetMaxMinutes(), "maxTurns", o.getBudgetMaxTurns(),
                "maxDirectivesPerMinute", o.getBudgetMaxDirectivesPerMinute()));
        var out = new LinkedHashMap<String, Object>();
        out.put("profile", DirectedSession.PROFILE);
        out.put("objective", objective);
        out.put("constitution", Map.of("eoc", eoc.ref(), "sha256", eoc.sha256()));
        // ADR-058: how the gate admitted the session; false when it opened with the gate off or is a certification run.
        out.put("certified", d.isCertified());
        out.put("admission", d.getAdmission());
        if (d.getCertificationRef() != null) {
            out.put("certification", d.getCertificationRef());
        }
        out.put("map", d.getDecompositionMap());
        out.put("mapVersion", d.getMapVersion());
        out.put("criteria", verdicts.stream().map(v -> Map.of("code", v.code(), "verdict", v.verdict(),
                "detail", v.detail() == null ? "" : v.detail())).toList());
        if (d.getGuardState().get(WHAT_BECAME_OF_IT) instanceof List<?> told && !told.isEmpty()) {
            out.put(WHAT_BECAME_OF_IT, told);
        }
        out.put("moves", List.of(Move.values()).stream().map(Move::name).toList());
        out.put("declineReasons", DECLINE_REASONS.stream().sorted().toList());
        out.put("stream", "GET /api/v1/directed-sessions/" + d.getSessionPublicId() + "/stream");
        out.put("utterances", "POST /api/v1/directed-sessions/" + d.getSessionPublicId() + "/utterances");
        return out;
    }

    private static Map<String, Object> control(DirectedSession d, String control, Map<String, Object> extra) {
        var out = new LinkedHashMap<String, Object>();
        out.put("control", control);
        out.put("profile", DirectedSession.PROFILE);
        out.put("state", d.getState().name());
        out.putAll(extra);
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Object sorted(Object node) {
        if (node instanceof Map<?, ?> m) {
            var out = new TreeMap<String, Object>();
            m.forEach((k, v) -> out.put(String.valueOf(k), sorted(v)));
            return out;
        }
        if (node instanceof List<?> l) {
            return l.stream().map(DirectedSessionService::sorted).toList();
        }
        return node;
    }

    private static Classification classification(String value) {
        if (blank(value)) {
            return null;
        }
        try {
            return Classification.valueOf(value.trim().toUpperCase());
        } catch (IllegalArgumentException unknown) {
            return null;
        }
    }

    private static Instant instant(String value, Instant fallback) {
        if (blank(value)) {
            return fallback;
        }
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException unreadable) {
            return fallback;
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
