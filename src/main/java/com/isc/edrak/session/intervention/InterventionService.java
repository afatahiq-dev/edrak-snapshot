package com.isc.edrak.session.intervention;

import com.isc.edrak.governance.AuditService;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.AgentSession;
import com.isc.edrak.session.AgentSessionRepository;
import com.isc.edrak.session.AgentSessionService;
import com.isc.edrak.session.SessionEventType;
import com.isc.edrak.session.SessionNotFoundException;
import com.isc.edrak.session.SessionState;
import com.isc.edrak.session.observability.RelationshipMetrics;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Proactive cognition, deterministic phase (ARP-001 v1.1 §6.0, §6.2) — the
 * activation step of Phase 1.
 *
 * <p>An intervention is EdrakQi speaking first. In this phase every one is
 * a rule over governed state: the rule is named in the envelope, the
 * objects carry their standing, and nothing is inferred from the
 * conversation's meaning. Materiality is structural — the object is one
 * this session recalled, cited, proposed or is party to — and
 * deduplication is mandatory: the same type about the same object is not
 * raised twice in a session unless the object's governance state changed.
 * Every intervention is a durable event on the session's log (WP2
 * delivers it), attributable to EdrakQi, and counted.
 */
@Service
public class InterventionService {

    static final String ACTION_INTERVENED = "SESSION_INTERVENED";
    static final String OBJECT_AGENT_SESSION = "AGENT_SESSION";

    public static final String INFO = "INFO";
    public static final String ACTION = "ACTION";
    public static final String BLOCKING = "BLOCKING";

    private final AgentSessionRepository sessions;
    private final AgentSessionService sessionService;
    private final JdbcTemplate jdbc;
    private final AuditService audit;
    private final RelationshipMetrics metrics;
    private final Clock clock;

    public InterventionService(AgentSessionRepository sessions, AgentSessionService sessionService, JdbcTemplate jdbc,
                               AuditService audit, RelationshipMetrics metrics, Clock clock) {
        this.sessions = sessions;
        this.sessionService = sessionService;
        this.jdbc = jdbc;
        this.audit = audit;
        this.metrics = metrics;
        this.clock = clock;
    }

    /**
     * What a trigger asks for; the service decides whether it is raised.
     *
     * @param detail structured facts the message states in words (PAIN_WEIGHED's judgements, say); null for none
     */
    public record Request(String type, String priority, String rule, String message,
                          List<String> knowledgeRefs, List<String> provenanceRefs, String standing,
                          String actionType, String authorityScope, List<String> sourceTurnIds, Instant triggeredAt,
                          Map<String, Object> detail) {

        public Request(String type, String priority, String rule, String message,
                       List<String> knowledgeRefs, List<String> provenanceRefs, String standing,
                       String actionType, String authorityScope, List<String> sourceTurnIds, Instant triggeredAt) {
            this(type, priority, rule, message, knowledgeRefs, provenanceRefs, standing, actionType, authorityScope,
                    sourceTurnIds, triggeredAt, null);
        }

        public Request withTurn(String turnId) {
            return new Request(type, priority, rule, message, knowledgeRefs, provenanceRefs, standing, actionType,
                    authorityScope, List.of(turnId), triggeredAt, detail);
        }
    }

    /**
     * Raise one intervention into one session, unless it would repeat one
     * already on the record for the same type and primary object at the same
     * governance state. Returns the intervention raised, or null if suppressed.
     *
     * <p>Its own transaction: an intervention raised from inside a refused act
     * must survive that act's rollback — the refusal is the point.
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public Intervention raise(String sessionPublicId, Request request) {
        return raise(sessionPublicId, request, Intervention.PHASE_DETERMINISTIC);
    }

    /**
     * The same, with the phase stated. {@code SEMANTIC} is reachable only from
     * {@link com.isc.edrak.session.semantic.SemanticInterventionService}, which
     * exists only behind a qualified, pinned evaluator (§6.2).
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public Intervention raise(String sessionPublicId, Request request, String phase) {
        return raise(sessionPublicId, request, phase, false);
    }

    /**
     * Raise one intervention into one session whatever its state: a session
     * that has ended still has its log, and {@code edrak.session_events} reads
     * it. For a notice that answers something the session itself started — an
     * outside agent's weighing of a pain the session brought (PAIN_WEIGHED)
     * arrives minutes later, often after the conversation closed — and is owed
     * to that conversation and to no other. Never BLOCKING: an ended session
     * cannot wait on anything. Deduplicated exactly as {@link #raise}.
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public Intervention raiseOnRecord(String sessionPublicId, Request request) {
        if (BLOCKING.equals(request.priority())) {
            throw new IllegalArgumentException("A notice written to the record of a session that may have ended "
                    + "cannot block it.");
        }
        return raise(sessionPublicId, request, Intervention.PHASE_DETERMINISTIC, true);
    }

    private Intervention raise(String sessionPublicId, Request request, String phase, boolean evenIfEnded) {
        var session = sessions.findByPublicId(sessionPublicId).orElseThrow(() -> new SessionNotFoundException(sessionPublicId));
        if (!evenIfEnded && !session.getState().isOpen()) {
            metrics.interventionSuppressed("no_open_session");
            return null;
        }
        if (session.isDiscarded()) {
            // A validator said this conversation was never testimony (V111): a
            // notice owed to what it brought is owed to nobody now.
            metrics.interventionSuppressed("discarded");
            return null;
        }
        var primary = request.knowledgeRefs() == null || request.knowledgeRefs().isEmpty() ? "" : request.knowledgeRefs().getFirst();
        if (isDuplicate(session, request.type(), primary, request.standing())) {
            metrics.interventionSuppressed("duplicate");
            return null;
        }
        var now = clock.instant();
        var intervention = new Intervention(UUID.randomUUID().toString(), session.getPublicId(), request.type(),
                phase, request.priority(),
                new Intervention.Trigger(request.sourceTurnIds() == null ? List.of() : request.sourceTurnIds(),
                        request.knowledgeRefs() == null ? List.of() : request.knowledgeRefs(), request.rule()),
                request.message(),
                new Intervention.InstitutionalContext(request.knowledgeRefs() == null ? List.of() : request.knowledgeRefs(),
                        request.provenanceRefs() == null ? List.of() : request.provenanceRefs(), request.standing()),
                new Intervention.RequiredAction(request.actionType() == null ? "NONE" : request.actionType(), request.authorityScope()),
                BLOCKING.equals(request.priority()), now.toString(), request.detail());
        if (session.getState().isOpen()) {
            sessionService.pushIntervention(session.getPublicId(), intervention);
        } else {
            sessionService.recordIntervention(session.getPublicId(), intervention);
        }
        if (intervention.blocksProgress() && session.getState() == SessionState.ACTIVE) {
            sessionService.enterInterventionPending(session.getPublicId());
        }
        audit.recordAllowed(CallerIdentity.system("edrakqi"), ACTION_INTERVENED, OBJECT_AGENT_SESSION, session.getId(),
                session.getPublicId(), null, Map.of("type", request.type(), "priority", request.priority(),
                        "phase", phase, "rule", request.rule(), "about", primary));
        metrics.intervention(request.type(), request.priority(), phase);
        if (request.triggeredAt() != null) {
            metrics.interventionLatency().record(Duration.between(request.triggeredAt(), now));
        }
        return intervention;
    }

    /** The same intervention into every live session of one credential subject (the agent that recalled, proposed, critiqued). */
    @Transactional
    public int raiseForSubject(String subject, Request request) {
        var raised = 0;
        for (var session : sessionService.openSessionsOf(subject)) {
            if (session.getState().isLive() && raise(session.getPublicId(), request) != null) {
                raised++;
            }
        }
        return raised;
    }

    /**
     * One conversation per agent, among those that touched an object — recalled
     * it, cited it, proposed it.
     *
     * <p>Materiality (§6.2) decides <em>who</em> is interested and is kept
     * exactly as it was: every agent that has handled the object is owed the
     * notice, because a superseded object invalidates work wherever that work
     * was done. What changed on 4 October 2026 is <em>how many times each of
     * them is told</em>. The predicate was applied per session against a
     * {@code touched_objects} list that {@code onRecall} had broadcast into
     * every live session of the recalling agent, so one agent holding 418
     * conversations received 418 copies of a notice about one object it had
     * handled once. Measured on staging: 243 sessions claimed 7,228 touches
     * without ever having held a turn, which is the broadcast, not a touch.
     *
     * <p>So the breadth is bounded per agent and the interest is not: across
     * agents everyone who handled it still hears, once each.
     */
    @Transactional
    public int raiseForTouched(String objectPublicId, Request request) {
        return raiseForEach(s -> touched(s, objectPublicId), request);
    }

    /** The same, for any of several objects — the two ends of a relationship, say. */
    @Transactional
    public int raiseForTouchedAny(List<String> objectPublicIds, Request request) {
        return raiseForEach(s -> objectPublicIds.stream().anyMatch(o -> touched(s, o)), request);
    }

    private int raiseForEach(java.util.function.Predicate<AgentSession> interested, Request request) {
        var candidates = sessionService.openSessions().stream().filter(interested).toList();
        var raised = 0;
        for (var session : com.isc.edrak.session.OneConversationEach.from(candidates)) {
            if (raise(session.getPublicId(), request) != null) {
                raised++;
            }
        }
        return raised;
    }

    static boolean touched(AgentSession session, String objectPublicId) {
        return session.hasTouched(objectPublicId);
    }

    /** §6.2: not twice for the same type and object at the same governance state. */
    private boolean isDuplicate(AgentSession session, String type, String primary, String standing) {
        var n = jdbc.queryForObject(
                "select count(*) from agent_session_event where session_id = ? and event_type = 'INTERVENTION' "
                        + "and payload ->> 'type' = ? and coalesce(payload -> 'institutionalContext' ->> 'standing', '') = ? "
                        + "and coalesce(payload -> 'institutionalContext' -> 'knowledgeRefs' ->> 0, '') = ?",
                Long.class, session.getId(), type, standing == null ? "" : standing, primary);
        return n != null && n > 0;
    }
}
