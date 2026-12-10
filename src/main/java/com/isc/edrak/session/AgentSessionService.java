package com.isc.edrak.session;

import com.isc.edrak.common.Classification;
import com.isc.edrak.common.PublicIdSequence;
import com.isc.edrak.domain.DomainRegistryService;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.provenance.CitationService;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.context.DomainContextService;
import com.isc.edrak.session.delivery.EdrakEvent;
import com.isc.edrak.session.delivery.SessionDeliveryDispatcher;
import com.isc.edrak.session.delivery.SessionEventCommitted;
import com.isc.edrak.source.ConversationService;
import com.isc.edrak.source.SealConversationCommand;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The relationship/session service of ARP-001 v1.1 — WP1.
 *
 * <p>Opens a durable relationship after verifying the identity envelope
 * against the credential the transport authenticated; keeps the §5.1 state
 * machine; records the material turns the agent makes available; suspends,
 * resumes with replay from the last acknowledged event, and closes. A close
 * with a transcript lands in CLOSING: sealing the transcript as a source is
 * a human validator's act (ADR-036 — an agent may not seal its own
 * evidence), and only that act makes the session CLOSED.
 *
 * <p>Nothing here is cognition. The self-definition says so
 * ({@code interventionPhase: DETERMINISTIC}), and the event log this
 * service writes carries only SESSION_CONTROL until WP2 and the
 * deterministic interventions land.
 */
@Service
public class AgentSessionService {

    static final String OBJECT_AGENT_SESSION = "AGENT_SESSION";
    static final String ACTION_OPENED = "SESSION_OPENED";
    static final String ACTION_REFUSED = "SESSION_REFUSED";
    static final String ACTION_SYNCED = "SESSION_SYNCED";
    static final String ACTION_SUSPENDED = "SESSION_SUSPENDED";
    static final String ACTION_RESUMED = "SESSION_RESUMED";
    static final String ACTION_CLOSING = "SESSION_CLOSING";
    static final String ACTION_CLOSED = "SESSION_CLOSED";
    static final String ACTION_SEAL = "SESSION_SEALED";
    static final String ACTION_DISCARDED = "SESSION_DISCARDED";
    static final String ACTION_TEST_RUN = "SESSION_TEST_RUN";
    static final String ACTION_CONTEXT_UPDATED = "SESSION_CONTEXT_UPDATED";
    static final String ACTION_CONTEXT_PUSHED = "SESSION_CONTEXT_PUSHED";
    static final String ACTION_GOVERNANCE_PUSHED = "SESSION_GOVERNANCE_PUSHED";
    static final String ORGANIZATION = "ISC";
    /**
     * The format of the sealed transcript, stored with every seal (the
     * artifact's {@code protocol_version}, the transcript's trailer line and
     * each statement's {@code extraction_version}).
     *
     * <p>1.3 adds who put each human turn on the record: a line says
     * {@code "testimony":"first-hand"} or {@code "testimony":"relayed"} with
     * {@code "relayedBy"} naming the agent. A 1.2 transcript carries neither,
     * and its absence means <em>not stated</em>, never first-hand — it was
     * sealed when an agent's {@code role=HUMAN} was taken at its word. Its
     * digest still verifies: the sha256 is over the stored bytes, which are
     * never rebuilt from the turns, so changing what new lines carry cannot
     * touch a seal already made.
     */
    static final String SEAL_PROTOCOL = "ARP-001/1.3";
    /** A sealed transcript of a v1.2 conversation: the agent's lines are the questions it put (ADR-094). */
    static final String SEAL_PROTOCOL_COMPACT = "ARP-001/1.4";
    /** The longest question an agent's turn may be under ARP-001 v1.2 (ADR-094). */
    static final int ASKED_MAX_CHARS = 300;
    static final int MAX_TURN_CHARS = 20_000;
    /**
     * How far past a conversation's last word its recorded close may still
     * carry the seal's window. See {@code planFor}: beyond this a close is a
     * record of housekeeping rather than of the conversation ending.
     */
    static final java.time.Duration CLOSE_REACH = java.time.Duration.ofHours(1);

    /**
     * How far ahead of EdrakQi's own clock a turn may claim to have been spoken.
     *
     * <p>{@code spokenAt} is the agent's word and nothing else — {@link #sync}
     * checked the ref, the role, the text, its length and the speaker's
     * function, and never this. A conversation can legitimately be delivered
     * late, so the past is wide open; but a turn cannot have been spoken at a
     * time this server has not yet reached, and before this bound nothing said
     * so. The ceiling is deliberately loose: the worst stamp in the whole store
     * is 13m02.6s ahead of its own write, so fifteen minutes clears every real
     * turn ever recorded — 0 of 3,642 — while live traffic runs some three
     * orders of magnitude tighter than that (every day of the last five has a
     * negative maximum; the closest approach is 1ms early). A tighter bound
     * buys nothing and starts refusing testimony: at five minutes it would
     * refuse 7 turns, 3 of them human evidence.
     */
    static final java.time.Duration SPOKEN_AHEAD = java.time.Duration.ofMinutes(15);

    private static final SecureRandom RANDOM = new SecureRandom();

    /**
     * {@code self} is null under ARP-001 v1.2 (ADR-094): {@code identity} names it by version, and
     * {@code edrak.identity} returns it whole when the agent does not hold that version.
     */
    public record Opened(AgentSession session, String resumeToken, EdrakSelfDefinition self,
                         Map<String, Object> bootstrap, IdentityRef identity) {
    }

    /** EdrakQi's self-definition by reference (ADR-094): its version, and the sha256 it is the prefix of. */
    public record IdentityRef(String version, String sha256) {
    }

    /**
     * What a resume answers (ADR-064). {@code self} and {@code bootstrap} are
     * null when the context the agent already holds is unchanged
     * ({@code contextChanged == false}); {@code missed} is capped, and
     * {@code cursor} says where the replay stands and what holds it.
     */
    public record Resumed(AgentSession session, EdrakSelfDefinition self, List<AgentSessionEvent> missed,
                          long resyncBoundary, Map<String, Object> bootstrap, String contextVersion,
                          boolean contextChanged, ReplayCursor cursor, IdentityRef identity) {
    }

    /**
     * Where a resume's replay stands.
     *
     * @param effectiveLastAck     the replay floor the replay starts after: the caller's claim, or further
     *                             when the loop breaker stepped past events already replayed
     *                             {@link #LOOP_LIMIT} times (ADR-066)
     * @param heldBySequence       always null since ADR-066 — nothing holds the cursor any more; kept so
     *                             a client written against ADR-064 still parses the answer
     * @param heldByType           always null since ADR-066 (see {@code heldBySequence})
     * @param missedTotal          every event after the floor
     * @param missedReturned       how many of them this answer carries
     * @param continueAfter        when not every event fitted: the last sequence returned; acknowledge
     *                             what you have read and resume again (or read the events after it)
     * @param acknowledgedByResume interventions asking for an acknowledgement that this resume's
     *                             {@code lastAckSequence} acknowledged (ELCP-001 §5.4)
     * @param outstandingTotal     interventions still asking for an acknowledgement that are behind the
     *                             floor and no longer replayed in full
     * @param outstanding          the latest {@link #MAX_OUTSTANDING_NAMED} of them, by reference
     * @param loopBrokenAt         when the loop breaker engaged on this resume, the floor it stepped to
     * @param supersededSkipped    EdrakQi turns ({@code EDRAKQI_TURN}) within this answer's reach that were not
     *                             replayed because a later EdrakQi turn replaces them; counted in
     *                             {@code missedTotal}, never in {@code missedReturned}
     */
    public record ReplayCursor(long effectiveLastAck, Long heldBySequence, String heldByType, int missedTotal,
                               int missedReturned, Long continueAfter, int acknowledgedByResume,
                               int outstandingTotal, List<Outstanding> outstanding, Long loopBrokenAt,
                               int supersededSkipped) {
    }

    /**
     * An intervention that asks for an acknowledgement, has none, and is no
     * longer replayed in full (ADR-066): read it with
     * {@code GET /api/v1/sessions/{id}/events?after=sequence-1} and
     * acknowledge it.
     */
    public record Outstanding(long sequence, String type, String interventionId, int replays, String createdAt) {
    }

    /** The most events one resume replays (ADR-064); the rest wait for the next. */
    static final int MAX_REPLAY_EVENTS = 50;
    /** The most payload bytes one resume replays; at least one event is always returned. */
    static final int MAX_REPLAY_BYTES = 64 * 1024;

    /**
     * What a sync did. {@code recordedTurns} are the given turns that were new,
     * in order — the ones anything reacting to a sync should look at; a turn
     * already on the record (a retry, a backlog re-sent) is counted in
     * {@code ignored} and is not among them (Nawaar, 22 October 2026: a retry
     * that recorded nothing searched every turn again and took 38 s).
     */
    public record Synced(AgentSession session, int recorded, int ignored, int totalTurns,
                         List<SessionTurn> recordedTurns) {

        public Synced(AgentSession session, int recorded, int ignored, int totalTurns) {
            this(session, recorded, ignored, totalTurns, List.of());
        }
    }

    public record Closed(AgentSession session, boolean awaitingSeal) {
    }

    private final AgentSessionRepository sessions;
    private final AgentSessionTurnRepository turns;
    private final AgentSessionEventRepository events;
    private final PublicIdSequence publicIds;
    private final DomainRegistryService domains;
    private final ConversationService conversations;
    private final CitationService citations;
    private final AuditService audit;
    private final ObjectMapper json;
    private final ApplicationEventPublisher publisher;

    private final SessionDeliveryDispatcher delivery;
    private final DomainContextService contexts;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.session.observability.RelationshipMetrics> relationshipMetrics;
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.session.semantic.InterventionPhase> phase;
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.profile.ProductionProfileService> profiles;
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.review.BuildRequestStore> buildRequests;
    private final Clock clock;
    private final Counter opened;
    private final Counter resumed;

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(AgentSessionService.class);

    /** Reads the principal the current credential acts for; empty until the realm issues one for people. */
    private final org.springframework.beans.factory.ObjectProvider<com.isc.edrak.security.CallerIdentityResolver> callers;

    /**
     * What EdrakQi says each connected agent is (Architecture, 2026-10-02).
     * Consulted on every open; the agent's own account of itself no longer
     * decides, and no longer has to be believed when its issuer is silent.
     */
    private final com.isc.edrak.access.AgentRoleRegistry agentRoles;

    /** What profiles seal with a transcript (BAIP-001 §5.2: the decomposition map; ADR-055). */
    private final org.springframework.beans.factory.ObjectProvider<TranscriptAttachments> attachments;

    public AgentSessionService(AgentSessionRepository sessions, AgentSessionTurnRepository turns,
                               AgentSessionEventRepository events, PublicIdSequence publicIds,
                               DomainRegistryService domains, ConversationService conversations,
                               CitationService citations,
                               AuditService audit, ObjectMapper json, ApplicationEventPublisher publisher,
                               SessionDeliveryDispatcher delivery, DomainContextService contexts,
                               org.springframework.jdbc.core.JdbcTemplate jdbc, MeterRegistry meters,
                               org.springframework.beans.factory.ObjectProvider<com.isc.edrak.session.observability.RelationshipMetrics> relationshipMetrics,
                               org.springframework.beans.factory.ObjectProvider<com.isc.edrak.session.semantic.InterventionPhase> phase,
                               org.springframework.beans.factory.ObjectProvider<com.isc.edrak.profile.ProductionProfileService> profiles,
                               org.springframework.beans.factory.ObjectProvider<com.isc.edrak.review.BuildRequestStore> buildRequests,
                               org.springframework.beans.factory.ObjectProvider<com.isc.edrak.security.CallerIdentityResolver> callers,
                               com.isc.edrak.access.AgentRoleRegistry agentRoles,
                               org.springframework.beans.factory.ObjectProvider<TranscriptAttachments> attachments,
                               Clock clock) {
        this.agentRoles = agentRoles;
        this.attachments = attachments;
        this.callers = callers;
        this.jdbc = jdbc;
        this.phase = phase;
        this.profiles = profiles;
        this.relationshipMetrics = relationshipMetrics;
        this.buildRequests = buildRequests;
        this.publisher = publisher;
        this.delivery = delivery;
        this.contexts = contexts;
        this.sessions = sessions;
        this.turns = turns;
        this.events = events;
        this.publicIds = publicIds;
        this.domains = domains;
        this.conversations = conversations;
        this.citations = citations;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
        this.opened = Counter.builder("edrak.sessions.opened").description("Agent sessions opened (ARP-001)").register(meters);
        this.resumed = Counter.builder("edrak.sessions.resumed").description("Agent sessions resumed (ARP-001)").register(meters);
        Gauge.builder("edrak.sessions.active", this, s -> s.sessions.countByStateIn(
                        List.of(SessionState.ACTIVE, SessionState.INTERVENTION_PENDING,
                                SessionState.GOVERNANCE_PENDING, SessionState.CAPABILITY_NEGOTIATION)))
                .description("Agent sessions live now (ARP-001)").register(meters);
    }

    /**
     * What each conversation is about now (ADR-079), for the package a session is told. Set after construction: the
     * topics speak through this service, so neither may wait for the other to be built.
     */
    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.session.topic.ConversationTopics> topics;

    /**
     * Whose testimony a business agent's session is (ADR-097): the expert it names at open, the switch that may
     * refuse one that names nobody, and the once-only record of one that is not attributed. Set after construction:
     * it reads sessions through this service.
     */
    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.session.attribution.SessionAttributions> attributions;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setAttributions(org.springframework.beans.factory.ObjectProvider<com.isc.edrak.session.attribution.SessionAttributions> attributions) {
        this.attributions = attributions;
    }

    /** What a new conversation continues (ADR-104). Set after construction, as the others. */
    private org.springframework.beans.factory.ObjectProvider<com.isc.edrak.session.continuity.Continuation> continuation;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setContinuation(org.springframework.beans.factory.ObjectProvider<com.isc.edrak.session.continuity.Continuation> continuation) {
        this.continuation = continuation;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setTopics(org.springframework.beans.factory.ObjectProvider<com.isc.edrak.session.topic.ConversationTopics> topics) {
        this.topics = topics;
    }

    // ── open ──────────────────────────────────────────────────────────────

    @Transactional
    public Opened open(AgentIdentityEnvelope envelope, Map<String, Object> context, String purpose,
                       CallerIdentity caller) {
        return open(envelope, context, purpose, caller, com.isc.edrak.security.IssuedAgentClaims.NONE);
    }

    /**
     * WP8 (ruling 6): when the credential carries relationship claims — issued
     * by the identity provider, or by EdrakQi's key issuer — the envelope must
     * agree with them. Claims are issued, never asserted.
     */
    @Transactional
    public Opened open(AgentIdentityEnvelope envelope, Map<String, Object> context, String purpose,
                       CallerIdentity caller, com.isc.edrak.security.IssuedAgentClaims issued) {
        return open(envelope, context, purpose, caller, issued, null);
    }

    /**
     * ADR-104: the new conversation may continue an earlier one of the same agent (in any state; it is read, never
     * reopened) or an experience. What may not be continued refuses the open, before anything is saved.
     */
    @Transactional
    public Opened open(AgentIdentityEnvelope envelope, Map<String, Object> context, String purpose,
                       CallerIdentity caller, com.isc.edrak.security.IssuedAgentClaims issued,
                       com.isc.edrak.session.continuity.Continuation.Continues continues) {
        verify(envelope, caller);
        verifyAgainstIssued(envelope, issued, caller);
        var attribution = attributions == null ? null : attributions.getIfAvailable();
        var declaredExpert = attribution == null ? null : attribution.declaredExpert(envelope, context, caller);
        context = com.isc.edrak.session.attribution.SessionAttributions.withoutExpertHandle(context);
        var now = clock.instant();
        var token = envelope.sessionResumeTokenSupported() ? newToken() : null;
        var session = new AgentSession(publicIds.nextSessionPublicId(), envelope, caller.subject(),
                caller.function(), caller.clearance(), List.copyOf(caller.scopes()), purpose,
                bootstrapContext(envelope, context), token == null ? null : hash(token), now);
        // Whose conversation this is, from the claims the identity provider
        // issued — never from the envelope alone. An agent that could name its
        // own principal could read another business's conversations by
        // claiming to be them, which is the same reason authority is issued
        // and never asserted (WP8, ruling 6; ADR-049 decision 1).
        var fromClaims = issued.actingForId() != null && !issued.actingForId().isBlank();
        var fromEnvelope = envelope.actingFor() == null ? null : envelope.actingFor().principalId();
        session.owningPrincipal(
                fromClaims ? issued.actingForId() : fromEnvelope,
                fromClaims ? "ISSUED_CLAIMS" : fromEnvelope == null ? null : "ENVELOPE",
                fromClaims ? "acting_for claim on the credential"
                        : fromEnvelope == null ? null : "agentIdentity.actingFor.principalId on the envelope",
                now);
        if (TestRuns.stated(session)) {
            refuseTestRunOnProduction(envelope, caller);
            session.testRun(null, "It said so when it opened: " + clip(
                    session.getPurpose() != null && !session.getPurpose().isBlank() ? session.getPurpose()
                            : TestRuns.objectiveOf(session), 200), now);
        }
        if (attribution != null) {
            attribution.requireAtOpen(session, declaredExpert, caller);
        }
        var continuing = continuation == null || continues == null || !continues.any() ? null
                : continuation.getIfAvailable();
        com.isc.edrak.session.continuity.Continuation.Plan plan = null;
        if (continues != null && continues.any()) {
            try {
                if (continuing == null) {
                    throw new SessionRefusedException("This EdrakQi cannot continue an earlier conversation or an "
                            + "experience; open without continuesSession and continuesExperience (ADR-104).");
                }
                plan = continuing.check(continues, session);
            } catch (SessionRefusedException refused) {
                audit.recordDenied(caller, ACTION_REFUSED, OBJECT_AGENT_SESSION, null, null, null,
                        Map.of("reason", refused.getMessage(), "agentId", envelope.agentId(),
                                "continuesSession", continues.session() == null ? "" : continues.session(),
                                "continuesExperience", continues.experience() == null ? "" : continues.experience()));
                throw refused;
            }
        }
        // Flushed when it continues something: the carried digest's row references the session's (ADR-104).
        session = plan == null ? sessions.save(session) : sessions.saveAndFlush(session);
        if (plan != null) {
            var told = continuing.carry(session, plan);
            var touched = new LinkedHashSet<String>();
            if (session.getContext().get("touched_objects") instanceof List<?> l) {
                l.forEach(o -> touched.add(String.valueOf(o)));
            }
            touched.addAll(com.isc.edrak.session.continuity.Continuation.experiencesOf(
                    Map.of(com.isc.edrak.session.continuity.Continuation.CONTEXT_KEY, told)));
            var patch = new java.util.LinkedHashMap<String, Object>();
            patch.put(com.isc.edrak.session.continuity.Continuation.CONTEXT_KEY, told);
            if (!touched.isEmpty()) {
                patch.put("touched_objects", List.copyOf(touched));
            }
            session.updateContext(patch);
        }
        emit(session, SessionEventType.SESSION_CONTROL, Map.of("control", "OPENED",
                "state", session.getState().name()), null, now);
        audit.recordAllowed(caller, ACTION_OPENED, OBJECT_AGENT_SESSION, session.getId(), session.getPublicId(), null,
                Map.of("agentId", envelope.agentId(), "agentClass", envelope.agentClass().name(),
                        "actingFor", session.getActingForType().name(),
                        "channel", session.getChannel().name(), "resume", session.isResumeSupported(),
                        "domainScope", session.getDomainScope()));
        opened.increment();
        if (attribution != null) {
            attribution.opened(session, declaredExpert, caller);
        }
        // After this transaction commits, not inside it: a listener that speaks
        // into the session needs the session to be readable, and
        // InterventionService.raise runs REQUIRES_NEW (see AgentSessionOpened).
        publisher.publishEvent(new AgentSessionOpened(session.getPublicId(), session.getAgentId(),
                session.getAgentClass(), session.getDomainScope()));
        var self = selfDefinition();
        var compact = EdrakSelfDefinition.compact(session.getProtocolVersion());
        return new Opened(session, token, compact ? null : self, bootstrapAndRecord(session, self),
                compact ? identityRef(self) : null);
    }

    /**
     * An integration test opens only where no production profile is declared (ADR-082; the owner, 25 October 2026):
     * on production its interviews filled the review queues and, once sealed, counted as expert demand.
     */
    private void refuseTestRunOnProduction(AgentIdentityEnvelope envelope, CallerIdentity caller) {
        var pr = profiles.getIfAvailable();
        if (pr == null || pr.testRunsAllowed()) {
            return;
        }
        var refused = new SessionRefusedException("This EdrakQi runs production profile " + pr.profile().name()
                + ", and the session says it is an integration test. Integration tests run against the development "
                + "server, never here: what they propose would wait for people as if someone had said it (ADR-082).");
        audit.recordDenied(caller, ACTION_REFUSED, OBJECT_AGENT_SESSION, null, null, null,
                Map.of("reason", refused.getMessage(), "testRun", true,
                        "agentId", envelope.agentId() == null ? "" : envelope.agentId()));
        throw refused;
    }

    /**
     * The handshake's verification (§5.2). Every refusal names its reason and
     * is audited as denied; a refused agent may still read through the
     * ordinary tools, which is the "read-only limited interaction" the
     * protocol allows.
     */
    private void verify(AgentIdentityEnvelope envelope, CallerIdentity caller) {
        try {
            if (envelope == null) {
                throw new SessionRefusedException("A persistent relationship starts with the agent identity envelope (ARP-001 §3.2); none was presented.");
            }
            if (!caller.isAgent()) {
                throw new SessionRefusedException("A persistent relationship is held by an agent credential. A person talks to EdrakQi "
                        + "through the console, which opens a human-mediated session under an agent key on their behalf.");
            }
            if (caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
                // Cannot happen with keys EdrakQi issues; asserted because the invariant is the protocol's.
                throw new SessionRefusedException("An agent credential carrying the validate scope violates NO_AGENT_CREDENTIAL_WITH_VALIDATE_SCOPE; refused.");
            }
            if (envelope.agentId() == null || !envelope.agentId().equals(caller.agentId())) {
                throw new SessionRefusedException("The envelope names agent '" + envelope.agentId() + "' but the credential was issued to '"
                        + caller.agentId() + "'. An agent is who its credential says it is.");
            }
            if (envelope.agentClass() == null) {
                throw new SessionRefusedException("agent_class is required: BUSINESS_AGENT, ENTERPRISE_AGENT or HUMAN_MEDIATED_AGENT.");
            }
            if (envelope.agentClass() == AgentClass.CAPABILITY_AGENT) {
                throw new SessionRefusedException("Capability-Agent relationships are Phase 3 of ARP-001 and begin once the Agent Hub M0 "
                        + "provides real capability agents. Refused for now; read-only interaction remains available.");
            }
            // EdrakQi assigns the class (Architecture, 2026-10-02). The class
            // decides whether an agent may execute a governance act at all, so
            // it cannot be the agent's to state. Until this register existed the
            // envelope's declaration stood wherever the credential was silent
            // about it — which on staging is how Labeeb came to run as
            // ENTERPRISE_AGENT without any act of EdrakQi's establishing that.
            //
            // Absence refuses rather than falls back. A fallback here would be
            // the self-declaration again, reached by a longer road.
            var assigned = agentRoles.assignedClassOf(envelope.agentId())
                    .orElseThrow(() -> new SessionRefusedException(
                            "EdrakQi has assigned no class to agent '" + envelope.agentId() + "'. "
                                    + "A validator assigns one (POST /api/v1/admin/agent-roles) before it can open a "
                                    + "relationship. An agent is what EdrakQi's register says it is, not what its "
                                    + "envelope or its token says."));
            if (assigned != envelope.agentClass()) {
                throw new SessionRefusedException("EdrakQi has assigned agent '" + envelope.agentId() + "' the class "
                        + assigned + "; the envelope declares " + envelope.agentClass()
                        + ". The register decides, and it has not been asked to change.");
            }
            if (!ORGANIZATION.equals(envelope.organization())) {
                throw new SessionRefusedException("organization must be " + ORGANIZATION + ".");
            }
            if (!EdrakSelfDefinition.PROTOCOL_VERSION.equals(envelope.supportedProtocolVersion())
                    && !EdrakSelfDefinition.compact(envelope.supportedProtocolVersion())) {
                throw new SessionRefusedException("This EdrakQi speaks ARP-001 v" + EdrakSelfDefinition.PROTOCOL_VERSION
                        + " and v" + EdrakSelfDefinition.PROTOCOL_COMPACT + "; the agent offered '"
                        + envelope.supportedProtocolVersion() + "'.");
            }
            if (envelope.callbackOrStreamChannel() == null) {
                throw new SessionRefusedException("callback_or_stream_channel is required: MCP_NOTIFICATIONS or SESSION_SSE (§12).");
            }
            var authority = envelope.authorityClaims() == null ? List.<String>of() : envelope.authorityClaims();
            for (var claim : authority) {
                if (!claim.equalsIgnoreCase(caller.function())) {
                    throw new SessionRefusedException("The envelope claims authority '" + claim + "' but the credential acts for "
                            + caller.function() + ". An envelope may not claim more than its credential carries.");
                }
            }
            var clearances = envelope.clearanceClaims() == null ? List.<String>of() : envelope.clearanceClaims();
            for (var claim : clearances) {
                Classification claimed;
                try {
                    claimed = Classification.valueOf(claim.trim().toUpperCase());
                } catch (IllegalArgumentException unknown) {
                    throw new SessionRefusedException("Unknown clearance claim '" + claim + "'.");
                }
                if (!caller.clearance().isAtLeastAsSensitiveAs(claimed)) {
                    throw new SessionRefusedException("The envelope claims clearance " + claimed + " but the credential is cleared to "
                            + caller.clearance() + ".");
                }
            }
            var actingFor = envelope.actingFor();
            if (envelope.agentClass() == AgentClass.HUMAN_MEDIATED_AGENT) {
                if (actingFor == null || actingFor.principalType() != PrincipalType.HUMAN
                        || actingFor.principalId() == null || actingFor.principalId().isBlank()) {
                    throw new SessionRefusedException("A human-mediated agent acts for a named human principal: acting_for.principal_type "
                            + "HUMAN with a principal_id is required (§3.1).");
                }
            } else if (actingFor != null && actingFor.principalType() == PrincipalType.HUMAN) {
                throw new SessionRefusedException("Only a HUMAN_MEDIATED_AGENT may act for a human principal; declare that class.");
            }
        } catch (SessionRefusedException refused) {
            audit.recordDenied(caller, ACTION_REFUSED, OBJECT_AGENT_SESSION, null, null, null,
                    Map.of("reason", refused.getMessage(),
                            "agentId", envelope == null || envelope.agentId() == null ? "" : envelope.agentId()));
            throw refused;
        }
    }

    private void verifyAgainstIssued(AgentIdentityEnvelope envelope, com.isc.edrak.security.IssuedAgentClaims issued,
                                     CallerIdentity caller) {
        if (issued == null || issued.isEmpty()) {
            return;
        }
        try {
            if (issued.agentClass() != null && !issued.agentClass().equalsIgnoreCase(envelope.agentClass().name())) {
                throw new SessionRefusedException("The credential was issued for a " + issued.agentClass() + "; the envelope declares "
                        + envelope.agentClass() + ". An agent is what its credential says it is.");
            }
            var actingFor = envelope.actingFor();
            if (issued.actingForId() != null && (actingFor == null || !issued.actingForId().equals(actingFor.principalId()))) {
                throw new SessionRefusedException("The credential was issued to act for " + issued.actingForId() + "; the envelope says "
                        + (actingFor == null ? "nobody" : actingFor.principalId()) + ".");
            }
            // Eligibility is a set and the session chooses one of it: a
            // consultant may serve two businesses, so "whom may you
            // represent" and "for whom are you acting here" are two
            // questions (ADR-049 ruling, decision 3). Where the provider
            // states the set, the envelope must name a member of it.
            if (!issued.mayActFor(actingFor == null ? null : actingFor.principalId())) {
                throw new SessionRefusedException("This credential may act for "
                        + String.join(", ", issued.authorizedPrincipals()) + "; the envelope says "
                        + (actingFor == null ? "nobody" : actingFor.principalId())
                        + ". A session acts for one principal, and only one the actor is authorised to represent.");
            }
            if (issued.actingForType() != null && (actingFor == null || !issued.actingForType().equalsIgnoreCase(actingFor.principalType().name()))) {
                throw new SessionRefusedException("The credential was issued to act for a " + issued.actingForType() + " principal; the envelope says "
                        + (actingFor == null ? "none" : actingFor.principalType()) + ".");
            }
            if (issued.tenant() != null && envelope.tenantContext() != null && !issued.tenant().equals(envelope.tenantContext())) {
                throw new SessionRefusedException("The credential carries tenant " + issued.tenant() + "; the envelope says " + envelope.tenantContext() + ".");
            }
        } catch (SessionRefusedException refused) {
            audit.recordDenied(caller, ACTION_REFUSED, OBJECT_AGENT_SESSION, null, null, null,
                    Map.of("reason", refused.getMessage(), "agentId", envelope.agentId() == null ? "" : envelope.agentId(),
                            "issuedClaims", true));
            throw refused;
        }
    }

    /** The §5.3 context as stored: what the agent gave, with the scope it declared. */
    private static Map<String, Object> bootstrapContext(AgentIdentityEnvelope envelope, Map<String, Object> given) {
        var context = new LinkedHashMap<String, Object>();
        if (given != null) {
            context.putAll(given);
        }
        if (!context.containsKey("business_domain") && envelope.domainScope() != null) {
            context.put("business_domain", List.copyOf(envelope.domainScope()));
        }
        if (envelope.tenantContext() != null && !context.containsKey("tenant_context")) {
            context.put("tenant_context", envelope.tenantContext());
        }
        return context;
    }

    /**
     * What the agent is told at open, and at resume only when it changed: its
     * stored context, the functions holding confirmation authority over its
     * domains (so nobody is handed an id and told to find its owner), and one
     * §8.1 package for the whole session (ADR-064) — the Constitution by
     * reference, the capabilities its scope touches, the experiences (if any)
     * its own statement brings up, and per domain identifiers and names.
     *
     * <p>Records the version delivered, so a later resume can answer
     * "unchanged" without the agent having to echo it.
     */
    private Map<String, Object> bootstrapAndRecord(AgentSession session, EdrakSelfDefinition self) {
        if (isDirected(session)) {
            // A directed session (BAIP-001) is briefed by its objective and map, not by
            // this package; it was built here and thrown away on every open and resume.
            var out = new LinkedHashMap<String, Object>();
            out.put("session_id", session.getPublicId());
            out.putAll(session.getContext());
            out.put("intervention_phase", EdrakSelfDefinition.PHASE_DETERMINISTIC);
            return out;
        }
        var topic = topicOf(session);
        var pkg = contexts.sessionPackage(scopeOf(session), statedIntent(session, topic), digestOf(self),
                sessionCaller(session), topic);
        session.contextDelivered(pkg.contextVersion());
        return bootstrap(session, pkg);
    }

    private Map<String, Object> bootstrap(AgentSession session, DomainContextService.SessionContextPackage pkg) {
        var out = new LinkedHashMap<String, Object>();
        out.put("session_id", session.getPublicId());
        out.put("context_version", pkg.contextVersion());
        out.putAll(session.getContext());
        var knownAuthorities = new LinkedHashSet<String>();
        pkg.domains().forEach(p -> knownAuthorities.addAll(p.confirmationAuthorities()));
        out.put("known_authorities", List.copyOf(knownAuthorities));
        out.put("relevant_constitution_principles", pkg.constitution());
        out.put("relevant_experience", pkg.relevantExperience());
        if (pkg.topic() != null) {
            // The conversation moved (ADR-079): what it is about now, and the purpose it opened on, named as such.
            out.put("conversation_topic", pkg.topic());
            out.put("opening_purpose", pkg.topic().openingPurpose());
        }
        var compact = EdrakSelfDefinition.compact(session.getProtocolVersion());
        out.put("domain_context", compact
                ? CompactContext.domains(pkg.domains(), statedIntent(session, topicOf(session)))
                : pkg.domains());
        out.put("capability_classes", pkg.capabilityClasses());
        out.put("capability_register", pkg.capabilityRegister());
        var contradictions = new ArrayList<String>();
        var gaps = new ArrayList<String>();
        var confirmations = 0;
        for (var p : pkg.domains()) {
            p.unresolvedContradictions().forEach(c -> contradictions.add(c.id()));
            p.knownGaps().forEach(g -> gaps.add(g.kind() + " " + g.about()));
            confirmations += p.proposalsAwaitingDecision();
        }
        out.put("unresolved_items", Map.of("contradictions", contradictions, "ambiguities", List.of(),
                "confirmations", List.of("proposals awaiting a decision in scope: " + confirmations), "gaps", gaps));
        if (compact) {
            // The definitions do not change with the conversation: they travel with the identity (ADR-094).
            out.put("definitions", "edrak.identity returns them with EdrakQi's self-definition");
        } else {
            out.put("definitions", pkg.definitions());
        }
        out.put("generated_at", pkg.generatedAt());
        out.put("intervention_phase", EdrakSelfDefinition.PHASE_DETERMINISTIC);
        return out;
    }

    private static boolean isDirected(AgentSession session) {
        return com.isc.edrak.directed.DirectedSession.PROFILE.equals(session.getContext().get("profile"));
    }

    /** Whether a session is a directed expert session (EOC-001), whose agent turns stay whole under any protocol (A7). */
    @Transactional(readOnly = true)
    public boolean isDirected(String publicId) {
        return sessions.findByPublicId(publicId).map(AgentSessionService::isDirected).orElse(false);
    }

    /**
     * The deliverable-once interventions of {@code type} on a session's log that nobody has had yet, oldest first, each
     * standing DELIVERED from here on: for EdrakQi's own console chat, which reads its notices off the log rather than
     * over a stream. 1 November 2026, SES-00001238: Helix's weighing of the person's pain reached the chat's log and
     * the chat never read it. One that asks for an acknowledgement is never taken here: its acknowledgement does
     * something, and that is an act, not a reading.
     */
    @Transactional
    public List<Map<String, Object>> takeUndelivered(String publicId, String type) {
        var session = sessions.findByPublicId(publicId).orElse(null);
        if (session == null) {
            return List.of();
        }
        var now = clock.instant();
        var out = new ArrayList<Map<String, Object>>();
        for (var event : events.findBySessionIdAndSequenceGreaterThanOrderBySequenceAsc(session.getId(), 0L)) {
            if (event.getEventType() == SessionEventType.INTERVENTION && !event.isRequiresAck()
                    && event.getAcknowledgedAt() == null && type.equals(event.getPayload().get("type"))) {
                event.acknowledged(now, AgentSessionEvent.BY_DELIVERED);
                out.add(event.getPayload());
            }
        }
        return List.copyOf(out);
    }

    private static List<String> scopeOf(AgentSession session) {
        return session.getContext().get("business_domain") instanceof List<?> l
                ? l.stream().map(String::valueOf).toList() : session.getDomainScope();
    }

    /**
     * The conversation's topic as the package follows it (ADR-079); null for a session whose topic is not followed
     * here, which is then told what it opened on, as before.
     */
    private DomainContextService.SessionTopic topicOf(AgentSession session) {
        var follower = topics == null ? null : topics.getIfAvailable();
        if (follower == null) {
            return null;
        }
        try {
            var topic = follower.current(session);
            return topic == null ? null
                    : new DomainContextService.SessionTopic(session.getPublicId(), topic, session.getPurpose());
        } catch (RuntimeException unread) {
            // The package is still told, on what the session opened on.
            return null;
        }
    }

    /**
     * What a session's package is ranked against now (ADR-079): on its opening topic, what the session states
     * ({@link #openingIntent}); once the conversation has moved, the current topic's subject and the person's own
     * words on it ({@code Topic.focusText}, which begins with the subject). In SES-00000995 the package a resume
     * carried was all about the game the session opened on, after the person had moved to surplus management.
     */
    static String statedIntent(AgentSession session, DomainContextService.SessionTopic topic) {
        if (topic == null || !topic.moved()) {
            return openingIntent(session);
        }
        var focus = topic.topic().focusText();
        return focus.isBlank() ? String.valueOf(topic.topic().subject()) : focus;
    }

    /** {@link #statedIntent(AgentSession, DomainContextService.SessionTopic)} on the session's current topic. */
    String statedIntent(AgentSession session) {
        return statedIntent(session, topicOf(session));
    }

    /**
     * What the session says it opened on — its purpose and the §5.3 objective,
     * pain hypothesis and outcome — which is what a package's experiences are
     * ranked against until the conversation moves. Nothing stated, nothing named.
     */
    static String openingIntent(AgentSession session) {
        var parts = new ArrayList<String>();
        if (session.getPurpose() != null && !session.getPurpose().isBlank()) {
            parts.add(session.getPurpose().strip());
        }
        for (var key : List.of("business_objective", "current_pain_hypothesis", "intended_outcome")) {
            if (session.getContext().get(key) instanceof String v && !v.isBlank()) {
                parts.add(v.strip());
            }
        }
        return String.join("\n", parts);
    }

    private static String digestOf(EdrakSelfDefinition self) {
        return com.isc.edrak.common.ContentHash.sha256Hex(String.valueOf(self));
    }

    /** The self-definition by reference (ADR-094): the same digest the context version is salted with. */
    public static IdentityRef identityRef(EdrakSelfDefinition self) {
        var sha = digestOf(self);
        return new IdentityRef("id-" + sha.substring(0, 16), sha);
    }

    private static CallerIdentity sessionCaller(AgentSession session) {
        return new CallerIdentity(session.getSubject(), com.isc.edrak.security.ActorType.AGENT, session.getAgentId(),
                session.getFunction(), session.getClearance(), Set.copyOf(session.getScopes()));
    }

    // ── context ───────────────────────────────────────────────────────────

    @Transactional
    public AgentSession updateContext(String publicId, Map<String, Object> patch, CallerIdentity caller) {
        var session = own(publicId, caller);
        requireLive(session);
        if (patch == null || patch.isEmpty()) {
            return session;
        }
        session.updateContext(patch);
        var now = clock.instant();
        session.touch(now);
        emit(session, SessionEventType.CONTEXT_UPDATE, Map.of("keys", List.copyOf(patch.keySet()), "context", patch), null, now);
        audit.recordAllowed(caller, ACTION_CONTEXT_UPDATED, OBJECT_AGENT_SESSION, session.getId(), session.getPublicId(), null,
                Map.of("keys", List.copyOf(patch.keySet())));
        return session;
    }

    // ── sync ──────────────────────────────────────────────────────────────

    /**
     * Records the turns an agent makes available.
     *
     * <p>Every HUMAN turn arriving here is <em>relayed</em>: the agent says a
     * person said it, and the record says which agent says so. {@code role} is
     * the agent's word, like {@code text} and {@code spokenAt}; the credential
     * that synced it is the only thing EdrakQi actually witnessed. Until this
     * distinction existed, an agent that synced {@code role=HUMAN} minted human
     * testimony into the sealed transcript (component audit 2026-10-10, §6).
     * Relayed testimony stays a statement — what somebody told an agent is
     * worth citing — but it is never first-hand, and the sealed line and the
     * statement both name the agent that relayed it.
     */
    @Transactional
    public Synced sync(String publicId, List<SessionTurn> given, CallerIdentity caller) {
        var session = own(publicId, caller);
        return record(session, given, caller, null);
    }

    /**
     * Records turns a person typed through a channel where EdrakQi had already
     * authenticated them — EdrakQi's own console, which carries the pen under
     * an agent credential while the person is the one signed in.
     *
     * <p>Reachable from no endpoint and no MCP tool, deliberately: an agent
     * cannot present a person's authentication, and this is the one door
     * through which a HUMAN turn becomes first-hand. Even here first-hand is
     * earned rather than asserted. The author must be a human, not an agent,
     * must be the principal this session acts for, and each human turn must
     * speak for the author's own function. A turn that fails any of that is
     * still recorded, as relayed by the agent carrying the pen: the words were
     * said, and the only thing in doubt is who can vouch for them.
     *
     * @param carrier the agent credential holding the session (the console's)
     * @param author  the authenticated person on whose request this runs
     */
    @Transactional
    public Synced recordInTheirOwnWords(String publicId, List<SessionTurn> given, CallerIdentity carrier,
                                        CallerIdentity author) {
        var session = own(publicId, carrier);
        var authorIsThePrincipal = author != null && !author.isAgent()
                && session.getActingForType() == PrincipalType.HUMAN
                && author.subject() != null && author.subject().equals(session.getActingForId());
        return record(session, given, carrier, authorIsThePrincipal ? author : null);
    }

    private Synced record(AgentSession session, List<SessionTurn> given, CallerIdentity caller,
                          CallerIdentity author) {
        requireLive(session);
        var now = clock.instant();
        // Who carried a relayed turn here: the credential, never the body.
        var relayer = caller.agentId() != null && !caller.agentId().isBlank() ? caller.agentId() : caller.subject();
        int firstHand = 0;
        int recorded = 0, ignored = 0;
        int next = turns.countBySessionId(session.getId()) + 1;
        var watched = new java.util.ArrayList<com.isc.edrak.session.delivery.TurnsRecorded.Turn>();
        var fresh = new java.util.ArrayList<SessionTurn>();
        for (var turn : given == null ? List.<SessionTurn>of() : given) {
            if (turn.turnRef() == null || turn.turnRef().isBlank()) {
                throw new IllegalArgumentException("Every turn carries the agent's own turn_ref, so a retried sync is idempotent.");
            }
            if (turn.role() == null) {
                throw new IllegalArgumentException("Every turn says who spoke: HUMAN or AGENT.");
            }
            if (turn.text() == null || turn.text().isBlank()) {
                throw new IllegalArgumentException("Turn " + turn.turnRef() + " has no text.");
            }
            if (turn.text().length() > MAX_TURN_CHARS) {
                throw new IllegalArgumentException("Turn " + turn.turnRef() + " exceeds " + MAX_TURN_CHARS + " characters.");
            }
            // A directed expert session keeps the agent's whole turn under any protocol (ruling A7, EOC-001): the
            // sealed transcript must show what the expert was asked.
            if (turn.role() == TurnRole.AGENT && EdrakSelfDefinition.compact(session.getProtocolVersion())
                    && !isDirected(session) && turn.text().length() > ASKED_MAX_CHARS) {
                throw new IllegalArgumentException("Under ARP-001 v1.2 an agent's turn is the question it put to the "
                        + "person (asked, at most " + ASKED_MAX_CHARS + " characters), not its whole reply: "
                        + turn.turnRef() + " has " + turn.text().length() + ". Send asked, and saidSha256 for the reply.");
            }
            if (turn.saidSha256() != null && !turn.saidSha256().matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("saidSha256 of " + turn.turnRef() + " is the sha256 of the reply, "
                        + "64 lower-case hex characters.");
            }
            if (turn.role() == TurnRole.HUMAN && (turn.speakerFunction() == null || turn.speakerFunction().isBlank())) {
                throw new IllegalArgumentException("A human turn names the function the speaker spoke for (never the person): "
                        + turn.turnRef() + " has none.");
            }
            if (turn.spokenAt() != null && turn.spokenAt().isAfter(now.plus(SPOKEN_AHEAD))) {
                throw new IllegalArgumentException("Turn " + turn.turnRef() + " says it was spoken at "
                        + turn.spokenAt() + ", which is ahead of this server's clock (" + now
                        + "). A conversation may be delivered late, never in advance.");
            }
            if (turns.findBySessionIdAndTurnRef(session.getId(), turn.turnRef()).isPresent()) {
                ignored++;
                continue;
            }
            var own = author != null && turn.role() == TurnRole.HUMAN
                    && turn.speakerFunction().equalsIgnoreCase(author.function());
            if (own) {
                firstHand++;
            }
            var saved = new AgentSessionTurn(session.getId(), next++, turn, now, own,
                    turn.role() == TurnRole.HUMAN && !own ? relayer : null);
            turns.save(saved);
            watched.add(new com.isc.edrak.session.delivery.TurnsRecorded.Turn(saved.getSequence(),
                    turn.role().name(), turn.speakerFunction(), turn.text(), saved.getSpokenAt()));
            fresh.add(turn);
            recorded++;
        }
        session.touch(now);
        var total = next - 1;
        audit.recordAllowed(caller, ACTION_SYNCED, OBJECT_AGENT_SESSION, session.getId(), session.getPublicId(), null,
                Map.of("recorded", recorded, "ignored", ignored, "turns", total, "firstHand", firstHand));
        // To whoever is watching this conversation, after this commits. Not an
        // event: the log is what EdrakQi says to the agent, and the agent's own
        // words do not belong in a stream it is expected to acknowledge.
        if (!watched.isEmpty()) {
            publisher.publishEvent(new com.isc.edrak.session.delivery.TurnsRecorded(session.getPublicId(),
                    List.copyOf(watched)));
        }
        return new Synced(session, recorded, ignored, total, List.copyOf(fresh));
    }

    // ── suspend / resume ──────────────────────────────────────────────────

    @Transactional
    public AgentSession suspend(String publicId, String reason, CallerIdentity caller) {
        var session = ownOrValidatorToAct(publicId, caller, "suspending the relationship");
        var now = clock.instant();
        session.moveTo(SessionState.SUSPENDED, now);
        session.suspendedBecause(reason);
        emit(session, SessionEventType.SESSION_CONTROL, Map.of("control", "SUSPENDED",
                "reason", reason == null ? "" : reason), null, now);
        audit.recordAllowed(caller, ACTION_SUSPENDED, OBJECT_AGENT_SESSION, session.getId(), session.getPublicId(), null,
                Map.of("reason", reason == null ? "" : reason));
        return session;
    }

    /**
     * Resume (§13): the same agent credential presents the resume token and
     * the last event it acknowledged — which acknowledges everything up to it
     * (ELCP-001 §5.4, ADR-066); identity and authority are checked again; what
     * it missed comes back in order, and an event already replayed
     * {@link #LOOP_LIMIT} times no longer holds what came after it. A live
     * session may be resumed too — that is a reconnect after a dropped
     * transport, and it is not activity.
     */
    @Transactional
    public Resumed resume(String publicId, String resumeToken, long lastAckSequence, CallerIdentity caller) {
        return resume(publicId, resumeToken, lastAckSequence, null, caller);
    }

    /**
     * Resume, saying which context the agent already holds (ADR-064).
     *
     * <p>A resume is a reconnect, not a re-open. Measured on SES-00000660:
     * 240 resumes each re-sent the whole 10-domain package and the
     * self-definition, ~183 KB a time, 91% of every byte the session moved.
     * The context is now re-sent only when its version differs from what the
     * agent holds — the {@code contextVersion} it presents, or, when it
     * presents none, the version this session last delivered.
     *
     * @param contextVersion the {@code context_version} the agent last received; null to let the
     *                       session's own record of what it delivered decide
     */
    @Transactional
    public Resumed resume(String publicId, String resumeToken, long lastAckSequence, String contextVersion,
                          CallerIdentity caller) {
        var session = sessions.findByPublicId(publicId).orElseThrow(() -> new SessionNotFoundException(publicId));
        try {
            if (!caller.isAgent() || !session.getAgentId().equals(caller.agentId())) {
                // Never name the agent that holds it: a refusal must not tell
                // one counterpart who the others are (B1, 27 September). The
                // sentence says what to do instead.
                throw new SessionRefusedException("Session " + publicId + " is not one of yours; a session is resumed "
                        + "only by the agent that opened it. Use the id edrak.relationship_open returned to you.");
            }
            if (!session.getFunction().equalsIgnoreCase(caller.function())
                    || !caller.clearance().isAtLeastAsSensitiveAs(session.getClearance())
                    || !caller.scopes().containsAll(session.getScopes())) {
                throw new SessionRefusedException("The credential presented carries less than the one the session was opened with; "
                        + "identity and authority are revalidated on resume (§13).");
            }
            if (!session.isResumeSupported() || session.getResumeTokenHash() == null) {
                throw new SessionRefusedException("Session " + publicId + " was opened without resume support.");
            }
            if (resumeToken == null || !MessageDigest.isEqual(
                    hash(resumeToken).getBytes(StandardCharsets.UTF_8),
                    session.getResumeTokenHash().getBytes(StandardCharsets.UTF_8))) {
                throw new SessionRefusedException("The resume token does not match session " + publicId + ".");
            }
            if (!session.getState().isOpen()) {
                throw new SessionRefusedException(publicId, session.getState(),
                        "Session " + publicId + " is " + session.getState() + " and cannot be resumed.");
            }
        } catch (SessionRefusedException refused) {
            audit.recordDenied(caller, ACTION_REFUSED, OBJECT_AGENT_SESSION, session.getId(), session.getPublicId(), null,
                    Map.of("reason", refused.getMessage(), "resume", true));
            throw refused;
        }
        var now = clock.instant();
        var reconnect = session.getState().isLive();
        // A reconnect is not activity (ADR-066). Measured on SES-00000660: 240
        // resumes of a conversation that had ended each refreshed
        // last_activity_at, so the dead session stayed its agent's "most
        // recently active" conversation and every new acquisition broadcast for
        // its domains went there. The connection's liveness is recorded on its
        // own; last_activity_at moves only when something happens in the
        // conversation.
        if (!reconnect) {
            session.moveTo(SessionState.ACTIVE, now, false);
        }
        session.reconnected(now);
        // ELCP-001 §5.4: an agent acknowledges "via lastAckSequence on resume".
        // From 4 October to ADR-066 the server refused exactly that for an
        // intervention that asked for an acknowledgement (the hold rule), so
        // spec and code disagreed — and on SES-00000660 one unacknowledged
        // notice held the cursor at 3 while Labeeb claimed 13, replaying events
        // 4..20 into 240 resumes. The 4 October defect the hold rule answered
        // was that a claim moved the watermark and recorded nothing; the claim
        // now records what it acknowledged, event by event, as RESUME — the
        // silence no longer erases itself, and the spec is honoured.
        var claimed = Math.min(lastAckSequence, session.getNextSequence() - 1);
        var byResume = acknowledgeUpTo(session, claimed, AgentSessionEvent.BY_RESUME, now);
        var loop = breakLoop(session, now);
        var allMissed = events.findBySessionIdAndSequenceGreaterThanOrderBySequenceAsc(session.getId(), session.getLastAckSequence());
        var superseded = superseded(allMissed);
        var replayable = allMissed.stream().filter(e -> !superseded.contains(e.getSequence())).toList();
        var missed = capped(replayable);
        missed.forEach(AgentSessionEvent::replayed);
        var reach = missed.size() < replayable.size() ? missed.getLast().getSequence() : Long.MAX_VALUE;
        // A superseded turn this answer accounts for counts as carried, as its newer turn was: the loop breaker
        // (ADR-066) must still be able to step past it.
        var skipped = 0;
        for (var event : allMissed) {
            if (superseded.contains(event.getSequence()) && event.getSequence() <= reach) {
                event.replayed();
                skipped++;
            }
        }
        var boundary = session.getNextSequence() - 1;
        // A reconnect that changed nothing is not news, and writing it as an
        // event made EdrakQi inflate its own replay.
        //
        // Measured on 5 October 2026 from the wire, in one conversation: 38
        // resumes, each answered with ~180 KB, growing by 164 bytes every
        // time. Of the 94 events being replayed, 93 — 98.9% — were
        // SESSION_CONTROL/RECONNECTED. A resume from a suspended session still
        // emits: the state genuinely changed and the session's own history
        // should say so. A bare reconnect leaves its trace in the answer
        // (resyncBoundary, cursor) and in the audit row below, which records
        // the claim and where the floor actually landed.
        if (!reconnect) {
            emit(session, SessionEventType.SESSION_CONTROL, Map.of("control", "RESUMED",
                    "replayedFrom", session.getLastAckSequence() + 1, "resyncBoundary", boundary), null, now);
        }
        // The context, only if it changed since the agent last received it (ADR-064).
        var self = selfDefinition();
        String version = null;
        Map<String, Object> bootstrap = null;
        var changed = false;
        if (!isDirected(session)) {
            var topic = topicOf(session);
            version = contexts.contextVersion(scopeOf(session), statedIntent(session, topic), digestOf(self),
                    sessionCaller(session), topic);
            var held = contextVersion != null && !contextVersion.isBlank() ? contextVersion.strip()
                    : session.getDeliveredContextVersion();
            if (!version.equals(held)) {
                changed = true;
                bootstrap = bootstrapAndRecord(session, self);
                version = String.valueOf(bootstrap.get("context_version"));
            }
        }
        var outstandingAll = events.findBySessionIdAndSequenceLessThanEqualAndRequiresAckTrueAndAcknowledgedAtIsNullOrderBySequenceAsc(
                session.getId(), session.getLastAckSequence());
        var outstanding = outstandingAll.stream()
                .skip(Math.max(0, outstandingAll.size() - MAX_OUTSTANDING_NAMED))
                .map(e -> new Outstanding(e.getSequence(), interventionTypeOf(e),
                        e.getPayload() == null || e.getPayload().get("interventionId") == null ? null
                                : String.valueOf(e.getPayload().get("interventionId")),
                        e.getReplayCount(), e.getCreatedAt().toString()))
                .toList();
        var cursor = new ReplayCursor(session.getLastAckSequence(), null, null,
                allMissed.size(), missed.size(),
                missed.size() < replayable.size() ? missed.getLast().getSequence() : null,
                byResume, outstandingAll.size(), outstanding, loop.engaged() ? loop.to() : null, skipped);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("reconnect", reconnect);
        detail.put("lastAck", lastAckSequence);
        detail.put("effectiveLastAck", session.getLastAckSequence());
        detail.put("acknowledgedByResume", byResume);
        detail.put("missed", allMissed.size());
        detail.put("missedReturned", missed.size());
        detail.put("contextChanged", changed);
        if (skipped > 0) {
            detail.put("supersededSkipped", skipped);
        }
        if (loop.engaged()) {
            detail.put("loopBroken", Map.of("from", loop.from(), "to", loop.to(), "delivered", loop.delivered(),
                    "outstanding", loop.outstanding()));
        }
        if (!outstandingAll.isEmpty()) {
            detail.put("outstanding", outstandingAll.size());
        }
        audit.recordAllowed(caller, ACTION_RESUMED, OBJECT_AGENT_SESSION, session.getId(), session.getPublicId(), null,
                detail);
        recordResume(session, caller, now, reconnect, lastAckSequence, cursor, boundary, contextVersion, version,
                changed);
        resumed.increment();
        relationshipMetrics.ifAvailable(m -> {
            m.resumed(allMissed.size());
            if (loop.engaged()) {
                m.resumeLoopBroken(loop.delivered(), loop.outstanding());
            }
        });
        // After commit, as on open: a conversation opened before its area was ever judged is judged on its next resume.
        publisher.publishEvent(new AgentSessionResumed(session.getPublicId(), session.getAgentId(),
                session.getAgentClass(), session.getDomainScope()));
        var compact = EdrakSelfDefinition.compact(session.getProtocolVersion());
        return new Resumed(session, changed && !compact ? self : null, missed, boundary, bootstrap, version, changed,
                cursor, compact ? identityRef(self) : null);
    }

    /**
     * The resume's cursor and context, recorded whole (V148; ADR-036 amendment 2).
     *
     * <p>The wire held them only inside the answer body, and on production
     * 10,672 of 12,543 resume answers were cut at the old 16,000-character cap
     * before the cursor, so which events an agent was handed and which context
     * it was told it held could not be audited for most resumes. The cap has
     * since grown, but any cap can cut, and an answer body is the wrong place to
     * audit a cursor from. One row per answered resume, in the resume's own
     * transaction: if the resume rolls back, so does its record.
     *
     * <p>Never the resume token. It is a secret, checked against its hash above,
     * and nothing that records a resume has a reason to hold it.
     */
    private void recordResume(AgentSession session, CallerIdentity caller, Instant now, boolean reconnect,
                              long presentedLastAck, ReplayCursor cursor, long resyncBoundary,
                              String presentedContextVersion, String contextVersion, boolean contextChanged) {
        jdbc.update("""
                        insert into session_resume (id, session_id, session_public_id, resumed_at, agent_id,
                            caller_subject, reconnect, presented_last_ack, effective_last_ack, missed_total,
                            missed_returned, continue_after, superseded_skipped, loop_broken_at,
                            acknowledged_by_resume, outstanding_total, resync_boundary, presented_context_version,
                            context_version, context_changed, correlation_id)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                UUID.randomUUID(), session.getId(), session.getPublicId(), java.sql.Timestamp.from(now),
                caller.agentId(), caller.subject(), reconnect, presentedLastAck, cursor.effectiveLastAck(),
                cursor.missedTotal(), cursor.missedReturned(), cursor.continueAfter(), cursor.supersededSkipped(),
                cursor.loopBrokenAt(), cursor.acknowledgedByResume(), cursor.outstandingTotal(), resyncBoundary,
                presentedContextVersion, contextVersion, contextChanged,
                com.isc.edrak.observability.CorrelationId.current());
    }

    /**
     * How many times a resume carries an event's body before the loop breaker
     * steps past it (ADR-066). Five: an agent that has been handed the same
     * event five times and still resumes from before it is not going to read
     * it from a sixth copy. SES-00000660 was handed events 4..20 two hundred
     * and forty times.
     */
    public static final int LOOP_LIMIT = 5;
    /** The most outstanding interventions a resume names; the cursor carries the total. */
    static final int MAX_OUTSTANDING_NAMED = 10;

    /** What the loop breaker did on one resume. */
    private record LoopBreak(boolean engaged, long from, long to, int delivered, int outstanding) {
        static final LoopBreak NONE = new LoopBreak(false, 0, 0, 0, 0);
    }

    /**
     * The loop breaker (ADR-066). The events right after the replay floor that
     * resumes have already carried {@link #LOOP_LIMIT} times are stepped past:
     * one that is deliverable once stands acknowledged as DELIVERED (it was
     * delivered, five times over); one that asks for an acknowledgement keeps
     * asking — the obligation is not erased — but it no longer holds newer
     * events behind it. It is named in {@code cursor.outstanding} on every
     * resume until it is acknowledged, counted by
     * {@code edrak_session_events_outstanding}, and surfaced as an attention
     * item.
     */
    private LoopBreak breakLoop(AgentSession session, Instant now) {
        var from = session.getLastAckSequence();
        var floor = from;
        var delivered = 0;
        var outstanding = 0;
        for (var event : events.findBySessionIdAndSequenceGreaterThanOrderBySequenceAsc(session.getId(), from)) {
            if (event.getReplayCount() < LOOP_LIMIT) {
                break;
            }
            if (event.getAcknowledgedAt() == null) {
                if (event.isRequiresAck()) {
                    outstanding++;
                } else {
                    event.acknowledged(now, AgentSessionEvent.BY_DELIVERED);
                    delivered++;
                }
            }
            floor = event.getSequence();
        }
        if (floor == from) {
            return LoopBreak.NONE;
        }
        session.advanceReplayFloor(floor);
        log.warn("Session {} resumed {} times from before event {} without acknowledging; the replay floor steps "
                        + "from {} to {} ({} delivered-once event(s) stand delivered, {} still ask for an "
                        + "acknowledgement and are named as outstanding) — ADR-066 loop breaker.",
                session.getPublicId(), LOOP_LIMIT, from + 1, from, floor, delivered, outstanding);
        return new LoopBreak(true, from, floor, delivered, outstanding);
    }

    /**
     * The replay, cut at {@link #MAX_REPLAY_EVENTS} events or
     * {@link #MAX_REPLAY_BYTES} of payload, whichever comes first, and never
     * empty when something was missed. Which events stand acknowledged is
     * not touched: the cut only bounds one answer.
     */
    private List<AgentSessionEvent> capped(List<AgentSessionEvent> missed) {
        var out = new ArrayList<AgentSessionEvent>();
        var bytes = 0;
        for (var event : missed) {
            if (out.size() >= MAX_REPLAY_EVENTS) {
                break;
            }
            int size;
            try {
                size = json.writeValueAsString(event.getPayload()).getBytes(StandardCharsets.UTF_8).length;
            } catch (RuntimeException unserialisable) {
                size = 0;
            }
            if (!out.isEmpty() && bytes + size > MAX_REPLAY_BYTES) {
                break;
            }
            bytes += size;
            out.add(event);
        }
        return List.copyOf(out);
    }

    /**
     * The EdrakQi turns among {@code events} that a later EdrakQi turn among them supersedes: by sequence. Each
     * {@code EDRAKQI_TURN} is the whole agenda at its moment, so only the latest one says anything an agent can act on.
     * SES-00000995: Labeeb resumed from 8 every time, and each resume replayed two EdrakQi turns of the day before,
     * long replaced. {@code events} must run to the end of the log (a resume's missed events, a page's events after
     * {@code after}), so the latest of them is the latest of the session. A turn that asks for an acknowledgement and
     * has none is never skipped (ADR-066: what asks keeps asking); none does today.
     */
    static java.util.Set<Long> superseded(List<AgentSessionEvent> events) {
        var latest = -1L;
        for (var e : events) {
            if (e.getEventType() == SessionEventType.EDRAKQI_TURN && e.getSequence() > latest) {
                latest = e.getSequence();
            }
        }
        var out = new java.util.HashSet<Long>();
        for (var e : events) {
            if (e.getEventType() == SessionEventType.EDRAKQI_TURN && e.getSequence() < latest
                    && !(e.isRequiresAck() && e.getAcknowledgedAt() == null)) {
                out.add(e.getSequence());
            }
        }
        return out;
    }

    private static String interventionTypeOf(AgentSessionEvent event) {
        var payload = event.getPayload();
        if (payload == null) {
            return null;
        }
        var type = payload.get("type");
        return type == null ? null : String.valueOf(type);
    }

    /**
     * Acknowledges everything up to a sequence: the agent says it has these.
     *
     * <p>Reachable over REST since the relationship layer shipped, and from
     * nowhere an agent speaking MCP could see until 4 October 2026, when
     * {@code edrak.intervention_acknowledge} became that door. Since ADR-066 a
     * resume's {@code lastAckSequence} does the same (ELCP-001 §5.4), recorded
     * as RESUME rather than ACK.
     *
     * <p>It carries its own transaction: whether an acknowledgement was written
     * must not depend on the ambient context the caller happens to provide.
     */
    @Transactional
    public AgentSession acknowledge(String publicId, long sequence, CallerIdentity caller) {
        var session = own(publicId, caller);
        acknowledgeUpTo(session, sequence, AgentSessionEvent.BY_ACK, clock.instant());
        return session;
    }

    /**
     * Marks every event up to {@code sequence} acknowledged — {@code by} says
     * how — moves the replay floor, and does what acknowledging an
     * intervention does: a build request or an offered opportunity hears in
     * this transaction, a session pending on a BLOCKING intervention moves
     * again, the delivery actor stops counting them. Returns how many
     * interventions that asked for an acknowledgement this acknowledged.
     */
    private int acknowledgeUpTo(AgentSession session, long sequence, String by, Instant now) {
        if (sequence <= 0) {
            return 0;
        }
        session.acknowledge(sequence);
        var acknowledgedInterventions = 0;
        for (var event : events.findBySessionIdAndSequenceLessThanEqualAndAcknowledgedAtIsNullOrderBySequenceAsc(
                session.getId(), sequence)) {
            if (event.getEventType() == SessionEventType.INTERVENTION && event.isRequiresAck()) {
                acknowledgedInterventions++;
                // A build request is acknowledged by acknowledging the intervention that carried it (ECD-001 §4).
                if ("BUILD_REQUEST".equals(event.getPayload().get("type"))
                        && event.getPayload().get("institutionalContext") instanceof Map<?, ?> ic
                        && ic.get("knowledgeRefs") instanceof List<?> refs && !refs.isEmpty()) {
                    var ref = String.valueOf(refs.get(0));
                    buildRequests.ifAvailable(store -> store.acknowledged(ref, session.getAgentId()));
                }
                // Any other register that raised it hears, in this transaction (an offered opportunity: ADR-057).
                if (event.getPayload().get("institutionalContext") instanceof Map<?, ?> ic
                        && ic.get("knowledgeRefs") instanceof List<?> refs) {
                    publisher.publishEvent(new com.isc.edrak.session.intervention.InterventionAcknowledged(
                            session.getPublicId(), session.getAgentId(), String.valueOf(event.getPayload().get("type")),
                            refs.stream().map(String::valueOf).toList()));
                }
            }
            event.acknowledged(now, by);
        }
        for (var i = 0; i < acknowledgedInterventions; i++) {
            relationshipMetrics.ifAvailable(com.isc.edrak.session.observability.RelationshipMetrics::interventionAcknowledged);
        }
        if (session.getState() == SessionState.INTERVENTION_PENDING) {
            var blockingOpen = events.findBySessionIdAndSequenceGreaterThanAndRequiresAckTrueAndAcknowledgedAtIsNullOrderBySequenceAsc(
                            session.getId(), 0L).stream()
                    .anyMatch(e -> e.getEventType() == SessionEventType.INTERVENTION
                            && Boolean.TRUE.equals(e.getPayload().get("blocksProgress")));
            if (!blockingOpen) {
                // The agent's own acknowledgement is an act; one carried by a resume is not activity (ADR-066).
                session.moveTo(SessionState.ACTIVE, now, !AgentSessionEvent.BY_RESUME.equals(by));
            }
        }
        delivery.acknowledged(session.getPublicId(), sequence);
        return acknowledgedInterventions;
    }

    // ── close / seal ──────────────────────────────────────────────────────

    /**
     * Close (§13). A session with human turns has evidence to seal, so it
     * lands in CLOSING until a validator seals it; one with nothing said is
     * simply CLOSED.
     */
    @Transactional
    public Closed close(String publicId, String reason, CallerIdentity caller) {
        return closeAs(ownOrValidatorToAct(publicId, caller, "closing the relationship"), reason, caller, Map.of());
    }

    private Closed closeAs(AgentSession session, String reason, CallerIdentity caller, Map<String, Object> because) {
        var now = clock.instant();
        // Awaiting a seal means there is testimony to seal. A conversation whose
        // only human turns are sentences EdrakQi composed has nothing a seal
        // could bind, so it closes outright rather than waiting for a validator
        // who would find an empty transcript.
        var hasStatements = turns.findBySessionIdOrderBySequenceAsc(session.getId()).stream()
                .anyMatch(AgentSessionTurn::isStatement);
        session.closeWith(reason);
        if (hasStatements) {
            session.moveTo(SessionState.CLOSING, now);
            emit(session, SessionEventType.SESSION_CONTROL, with(Map.of("control", "CLOSING", "awaitingSeal", true),
                    systemSaid(reason, because)), null, now);
            audit.recordAllowed(caller, ACTION_CLOSING, OBJECT_AGENT_SESSION, session.getId(), session.getPublicId(), null,
                    with(Map.of("reason", reason == null ? "" : reason, "awaitingSeal", true), because));
            return new Closed(session, true);
        }
        session.moveTo(SessionState.CLOSED, now);
        emit(session, SessionEventType.SESSION_CONTROL, with(Map.of("control", "CLOSED", "sealed", false),
                systemSaid(reason, because)), null, now);
        audit.recordAllowed(caller, ACTION_CLOSED, OBJECT_AGENT_SESSION, session.getId(), session.getPublicId(), null,
                with(Map.of("reason", reason == null ? "" : reason, "sealed", false), because));
        return new Closed(session, false);
    }

    /** What a wind-down close adds to the SESSION_CONTROL event: why, and that EdrakQi did it. */
    private static Map<String, Object> systemSaid(String reason, Map<String, Object> because) {
        if (because == null || because.isEmpty()) {
            return Map.of();
        }
        var out = new LinkedHashMap<String, Object>();
        out.put("reason", reason == null ? "" : reason);
        out.put("by", "edrakqi");
        out.putAll(because);
        return out;
    }

    private static Map<String, Object> with(Map<String, Object> base, Map<String, Object> more) {
        if (more == null || more.isEmpty()) {
            return base;
        }
        var merged = new LinkedHashMap<String, Object>(base);
        merged.putAll(more);
        return merged;
    }

    // ── wind-down (ADR-067): EdrakQi's own acts, no caller to authorise ──────

    /**
     * The session, its row locked for the rest of the caller's transaction, so
     * the wind-down re-reads what it decided on and a concurrent sync, resume
     * or close either lands first or waits. EdrakQi's own read; not a route.
     */
    @Transactional
    public AgentSession lockForWindDown(String publicId) {
        sessions.flush();
        jdbc.queryForObject("select id from agent_session where public_id = ? for update", UUID.class, publicId);
        // Called first in its own transaction, so the entity is read after the lock.
        return sessions.findByPublicId(publicId).orElseThrow(() -> new SessionNotFoundException(publicId));
    }

    /**
     * Suspends an idle ACTIVE session (ADR-067). The same SESSION_CONTROL
     * event an agent's own suspend writes, so a connected agent learns of it;
     * a resume reactivates it as before. Not activity: last_activity_at stays
     * where the conversation left it.
     *
     * @param detail the rule and thresholds, written on the event and the audit row
     */
    @Transactional
    public AgentSession suspendIdle(AgentSession session, String reason, Instant lastConversation,
                                    Map<String, Object> detail) {
        var now = clock.instant();
        session.moveTo(SessionState.SUSPENDED, now, false);
        session.suspendedBecause(reason);
        markWoundDown(session, lastConversation, now);
        var payload = new LinkedHashMap<String, Object>();
        payload.put("control", "SUSPENDED");
        payload.put("reason", reason);
        payload.put("by", "edrakqi");
        payload.put("resumable", true);
        payload.put("windDown", detail);
        emit(session, SessionEventType.SESSION_CONTROL, payload, null, now);
        audit.recordAllowed(CallerIdentity.system("edrakqi"), ACTION_SUSPENDED, OBJECT_AGENT_SESSION, session.getId(),
                session.getPublicId(), null, with(Map.of("reason", reason), Map.of("windDown", detail)));
        return session;
    }

    /**
     * Starts the wind-down's expiry clock at the first wind-down of this idle
     * stretch. A reconnect loop's resume carries no turn, so re-suspending it
     * does not restart the clock (SES-00000836); a real turn since the last
     * mark makes the mark stale and it is replaced.
     */
    @Transactional
    public void markWoundDown(AgentSession session, Instant lastConversation, Instant now) {
        if (session.getWoundDownAt() == null || !lastConversation.isBefore(session.getWoundDownAt())) {
            session.woundDown(now);
        }
    }

    /**
     * Closes a session through the ordinary close path (ADR-067): CLOSING
     * awaiting a validator's seal when it holds testimony, CLOSED when it does
     * not. Never seals — sealing is a person's act (ADR-036).
     */
    @Transactional
    public Closed closeBySystem(AgentSession session, String reason, Map<String, Object> detail) {
        if (!session.getState().isOpen()) {
            throw new IllegalSessionTransitionException(session.getPublicId(), session.getState(), SessionState.CLOSING);
        }
        return closeAs(session, reason, CallerIdentity.system("edrakqi"), Map.of("windDown", detail));
    }

    /**
     * Ends a CLOSING session nobody sealed (ADR-067 amendment, fix 5). Two
     * cases, both EdrakQi's own act and neither a seal:
     *
     * <ul>
     *   <li>nothing a seal could bind — every human turn is a sentence EdrakQi
     *       composed, or there is none. {@link #seal} refuses such a session
     *       ("nothing to seal") and {@link #close} cannot move a CLOSING one,
     *       so before this it waited for an act that could not be performed.
     *       CLOSED, and nothing is lost: there was no testimony.</li>
     *   <li>testimony a person has not sealed within the closing expiry. CLOSED
     *       with the reason {@link AgentSession#SEAL_LAPSED} before the reason
     *       it first closed for, so the record says the seal lapsed rather than
     *       that the conversation was sealed or dropped. The transcript is kept
     *       and stays sealable: {@link #seal} accepts a lapsed session, and the
     *       attention feed keeps counting it.</li>
     * </ul>
     *
     * <p>closed_at is not moved, so a later seal's window is what it would have
     * been. Idempotent: anything not CLOSING is left alone and false returned.
     */
    @Transactional
    public boolean settleClosing(AgentSession session, Map<String, Object> detail) {
        if (session.getState() != SessionState.CLOSING) {
            return false;
        }
        var now = clock.instant();
        var testimony = holdsTestimony(session);
        var first = session.getCloseReason() == null || session.getCloseReason().isBlank() ? "closed"
                : session.getCloseReason();
        var reason = testimony ? AgentSession.SEAL_LAPSED + ": " + first : NOTHING_TO_SEAL + ": " + first;
        session.closeWith(reason);
        session.moveTo(SessionState.CLOSED, now, false);
        var payload = new LinkedHashMap<String, Object>();
        payload.put("control", "CLOSED");
        payload.put("sealed", false);
        payload.put("awaitingSeal", testimony);
        payload.put("reason", reason);
        payload.put("by", "edrakqi");
        payload.put("windDown", detail);
        emit(session, SessionEventType.SESSION_CONTROL, payload, null, now);
        audit.recordAllowed(CallerIdentity.system("edrakqi"), ACTION_CLOSED, OBJECT_AGENT_SESSION, session.getId(),
                session.getPublicId(), null, Map.of("reason", reason, "sealed", false, "awaitingSeal", testimony,
                        "windDown", detail));
        return true;
    }

    /** The close reason of a CLOSING session settled with nothing a seal could bind. */
    public static final String NOTHING_TO_SEAL = "nothing to seal (ADR-067)";

    /** Whether the conversation holds testimony a seal would bind (the close path's own test). */
    @Transactional(readOnly = true)
    public boolean holdsTestimony(AgentSession session) {
        return turns.findBySessionIdOrderBySequenceAsc(session.getId()).stream().anyMatch(AgentSessionTurn::isStatement);
    }

    /**
     * What sealing this session would fix, and over what span.
     *
     * <p>Extracted so the preview and the seal cannot disagree. A preview built
     * from its own idea of the statements or its own idea of the window is not a
     * preview of anything — and this one decides whether evidence is judged, so
     * being approximately right is being wrong.
     */
    private record SealPlan(List<SealConversationCommand.Statement> statements,
                            LinkedHashSet<String> functions, List<Map<String, Object>> lines,
                            Instant from, Instant to) {
    }

    /**
     * When a turn was spoken, as far as EdrakQi can witness it.
     *
     * <p>The turn's own {@code spokenAt} unless that is later than the instant
     * this server wrote the row, in which case the write wins. Late delivery is
     * ordinary and stays untouched; a claim to the future is the one thing the
     * server can contradict from its own records, so it does.
     *
     * <p>Deliberately not a judgement on the turn: the stored turn and the
     * sealed transcript both keep the agent's claim verbatim. This is only for
     * arithmetic EdrakQi performs and signs in its own name.
     */
    private static Instant witnessed(AgentSessionTurn turn) {
        var spoken = turn.getSpokenAt();
        var recorded = turn.getRecordedAt();
        if (spoken == null) {
            return recorded;
        }
        if (recorded == null) {
            return spoken;
        }
        return spoken.isAfter(recorded) ? recorded : spoken;
    }

    private SealPlan planFor(AgentSession session) {
        var recorded = turns.findBySessionIdOrderBySequenceAsc(session.getId());
        var statements = new ArrayList<SealConversationCommand.Statement>();
        var functions = new LinkedHashSet<String>();
        var lines = new ArrayList<Map<String, Object>>();
        for (var turn : recorded) {
            var line = new LinkedHashMap<String, Object>();
            line.put("sequence", turn.getSequence());
            line.put("speaker", turn.getRole().name().toLowerCase());
            line.put("text", turn.getText());
            line.put("at", turn.getSpokenAt().toString());
            // Two clocks, both sealed, never conflated. `at` is the agent's
            // word for when this was spoken and stays exactly as given — the
            // seal binds and does not judge, and rewriting a participant's
            // claim inside the hash would make the transcript say something
            // nobody said. `recordedAt` is EdrakQi's own clock at the moment it
            // wrote the row, which no agent can set.
            //
            // Until this went in, the sha256 covered `at` and nothing to check
            // it against, so the digest did not protect that timestamp — it
            // certified it, and a stamp of 9999 would have been sealed as
            // unchallengeable fact. Hashing the witness beside the claim is
            // what lets a reader see a disagreement that the seal has made
            // permanent, instead of inheriting the agent's arithmetic.
            line.put("recordedAt", turn.getRecordedAt().toString());
            // Ruling A7: the fingerprint of the agent's whole reply, recorded live under protocol 1.2, inside the hash,
            // so the sealed transcript can be checked against what was synced.
            if (turn.getRole() == TurnRole.AGENT && turn.getSaidSha256() != null) {
                line.put("saidSha256", turn.getSaidSha256());
            }
            if (turn.getRole() == TurnRole.HUMAN) {
                line.put("function", turn.getSpeakerFunction());
                // Said, and kept, but not in the speaker's own words — so the
                // transcript records who wrote them. A reader of the sealed
                // conversation can then see the difference the statements do not.
                if (turn.getComposedBy() != null) {
                    line.put("composedBy", turn.getComposedBy());
                }
                // Who put these words on the record, inside the hash. `speaker`
                // is the agent's word and so is `role`; the one thing EdrakQi
                // witnessed is which credential synced the turn, or that the
                // person typed it while signed in. A sealed line that left this
                // out let an agent's account of somebody's words read as that
                // person's own testimony, permanently (format 1.3, see
                // SEAL_PROTOCOL).
                if (turn.isFirstHand()) {
                    line.put("testimony", "first-hand");
                } else {
                    line.put("testimony", "relayed");
                    line.put("relayedBy", turn.getRelayedBy());
                }
            }
            // Testimony only. A human turn whose sentence EdrakQi composed — the
            // person pressed a choice the conversation offered — is a real act
            // and stays in the transcript, but the words are not theirs, so it
            // is not a statement and no quote of it can resolve against this
            // conversation. Otherwise EdrakQi's own button text comes back as
            // the person's evidence, and the gate certifies it instead of
            // catching it.
            //
            // Relayed testimony is still a statement, and carries its label onto
            // the fragment, so a citation that binds to it binds to "what this
            // agent says that function said" and every reader of the provenance
            // can see so. Only a first-hand statement is the person's own.
            if (turn.isStatement()) {
                statements.add(new SealConversationCommand.Statement(turn.getSequence(), turn.getText(),
                        turn.getSpeakerFunction(), turn.getSpeakerPrincipalRef(), turn.getSpokenAt(),
                        turn.isFirstHand(), turn.getRelayedBy()));
                functions.add(turn.getSpeakerFunction());
            }
            lines.add(line);
        }
        // The conversation's own span, not the clock's. This was `now`, the
        // instant the validator pressed the button, so a session closed on
        // Monday and sealed on Friday judged every quote that identity made in
        // between — from conversations this transcript has never heard of.
        // The window's upper edge is EdrakQi's own assertion about how long the
        // conversation ran, so unlike the transcript's `at` it is arithmetic and
        // not testimony — and arithmetic may not rest on a number the agent
        // chose. `witnessed` holds each turn to the server's clock for this
        // purpose only; what the agent said is kept verbatim in the turn and in
        // the sealed transcript.
        //
        // This closes the one place the cap below could not reach. `reach` is
        // computed *from* `lastWord`, so it bounds how far a close may follow
        // the last word and can never bound the last word itself: before this,
        // a single turn stamped far in the future walked straight past the cap
        // and became the sealed artifact's `closed_at`, in an
        // `updatable=false` column, with no ceiling anywhere in the system.
        // Measured over the whole store, holding it to the witness narrows 80
        // of 349 sessions, by at most 13 minutes, and moves 10 of 641
        // (citation, session) pairs.
        var lastWord = recorded.stream().map(AgentSessionService::witnessed)
                .filter(java.util.Objects::nonNull).max(java.util.Comparator.naturalOrder())
                .orElse(session.getOpenedAt());
        var endedAt = session.getClosedAt() != null && session.getClosedAt().isAfter(lastWord)
                ? session.getClosedAt() : lastWord;
        // A close may reach past the last word, but not indefinitely.
        //
        // Taking closedAt whole assumes the close happened near the end of the
        // conversation. On 4 October 2026 that assumption broke: 74 of 149 of
        // one agent's sessions were closed inside two minutes — 45 at 20:23 and
        // 29 at 20:46 — so conversations held in September acquired windows
        // eleven days wide. SES-00000309 has three human turns from one
        // afternoon and a window reaching 2026-10-04, which puts 80 citations
        // inside it, none of them its own.
        //
        // A close is evidence of when the conversation ended only for as long as
        // it plausibly follows the last word; past that it is evidence of when
        // somebody tidied up. An hour is generous for the former and far short
        // of the latter. Capping here changes no citation that resolves today;
        // it only narrows which sessions a quote could be read against. Measured
        // over the whole store on 9 Oct 2026: 451 (citation, session) pairs fall
        // in a window, 324 of them condemnable. Those counts move with every
        // conversation held — the invariant is the shape, not the number.
        var reach = lastWord.plus(CLOSE_REACH);
        if (endedAt.isAfter(reach)) {
            endedAt = reach;
        }
        // And a window is never inverted. 43 sessions hold a turn stamped
        // before their own openedAt, which leaves 30 of the 309 sessions that
        // have turns with `to` before `from` — a window that selects nothing,
        // so such a session can resolve none of its own evidence while its
        // preview reports a confident zero. Raising `to` to meet `from` makes
        // the window well-formed; it does not widen it, and under a seal that
        // only binds it cannot cost anything.
        //
        // It does not *fix* those sessions either: their turns predate their
        // session, which is a fault in the timestamps rather than in this
        // arithmetic, and covering it properly would mean moving `from` down to
        // the first word — a widening, and one nothing has measured.
        if (endedAt.isBefore(session.getOpenedAt())) {
            endedAt = session.getOpenedAt();
        }
        return new SealPlan(statements, functions, lines, session.getOpenedAt(), endedAt);
    }

    /**
     * How many of this identity's pending quotes a seal of this conversation
     * would leave unbound.
     *
     * <p>It used to count what the seal would mark as said by nobody, which is
     * no longer a thing a seal does — see {@code CitationService.resolveQuotes}.
     * A count above zero now says something narrower and still worth acting on:
     * this transcript does not hold everything the identity cited inside the
     * window, so the window is reaching into conversations this one never held.
     *
     * <p>Writes nothing. It exists so that no caller has to choose between
     * sealing blind and not sealing at all.
     */
    @Transactional(readOnly = true)
    public long wouldNotResolveIfSealed(String publicId, CallerIdentity caller) {
        var session = ownOrValidator(publicId, caller, "reading what a seal of this conversation would bind");
        var plan = planFor(session);
        if (plan.statements().isEmpty()) {
            return 0;
        }
        return citations.wouldNotBind(session.getSubject(), plan.from(), plan.to(),
                plan.statements().stream()
                        .map(st -> new CitationService.Spoken(st.sequence(), st.text()))
                        .toList());
    }

    /** Every quote a seal of this conversation would touch, and what it would do to each. */
    @Transactional(readOnly = true)
    public List<CitationService.Foresight> foreseeSeal(String publicId, CallerIdentity caller) {
        var session = ownOrValidator(publicId, caller, "reading what a seal of this conversation would bind");
        var plan = planFor(session);
        if (plan.statements().isEmpty()) {
            return List.of();
        }
        return citations.foresee(session.getSubject(), plan.from(), plan.to(),
                plan.statements().stream()
                        .map(st -> new CitationService.Spoken(st.sequence(), st.text()))
                        .toList());
    }

    /**
     * Seal the transcript as a conversation source (ADR-036) and close. A
     * validator's act: the agent whose proposals cite the words may not be
     * the one who fixes what the words are. Every human turn becomes a
     * statement; agent turns stay in the transcript, marked.
     */
    @Transactional
    public ConversationService.Sealed seal(String publicId, Classification classification, CallerIdentity caller) {
        if (caller.isAgent() || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            // Recorded, not merely refused. An agent trying repeatedly to fix
            // what its own evidence says is exactly the thing this rule exists
            // to stop, and until now it left no trace at all.
            var attempted = sessions.findByPublicId(publicId).orElse(null);
            audit.recordDenied(caller, ACTION_SEAL, OBJECT_AGENT_SESSION,
                    attempted == null ? null : attempted.getId(), publicId, null,
                    Map.of("reason", caller.isAgent()
                            ? "an agent may not seal its own evidence"
                            : "not a validator"));
            throw new NotAuthorizedException("Sealing a session's transcript is a human validator's act (ADR-036).");
        }
        // Through the same door as every other act on a session — including
        // merely reading what was said in it. Sealing was the one mutation that
        // resolved the session directly, so a validator for one business could
        // fix another's evidence and the record would say only "closed".
        var session = ownOrValidatorToAct(publicId, caller, "sealing what this conversation's evidence is");
        if (session.isDiscarded()) {
            // A validator said this was never testimony; a seal would make it a source after all.
            throw new IllegalStateException("Session " + publicId + " was discarded by " + session.getDiscardedBy()
                    + " (" + session.getDiscardReason() + "); a discarded conversation is never sealed.");
        }
        if (session.isTestRun()) {
            // An integration test is never testimony (ADR-082): sealed, it counted as expert demand.
            throw new IllegalStateException("Session " + publicId + " is a test run (" + session.getTestRunReason()
                    + "); a test run is never sealed.");
        }
        // A lapsed seal (settleClosing) is still a seal owed: the session is
        // already CLOSED, so sealing it binds the transcript and moves nothing.
        var lapsed = session.isAwaitingSeal() && session.getState() == SessionState.CLOSED;
        if (session.getState() != SessionState.CLOSING && !lapsed) {
            if (session.getState().isOpen()) {
                // A validator may close and seal in one act.
                session.closeWith("sealed by " + caller.function());
                session.moveTo(SessionState.CLOSING, clock.instant());
            } else {
                throw new IllegalSessionTransitionException(publicId, session.getState(), SessionState.CLOSED);
            }
        }
        // The same plan the preview reads, so what a person was shown is what happens.
        var plan = planFor(session);
        var statements = plan.statements();
        var functions = plan.functions();
        var lines = plan.lines();
        if (statements.isEmpty()) {
            throw new IllegalStateException("Session " + publicId + " has no human statements; there is nothing to seal. Close it instead.");
        }
        var transcript = new StringBuilder();
        for (var line : lines) {
            transcript.append(json.writeValueAsString(line)).append('\n');
        }
        // A profile's attachments (the directed session's decomposition map),
        // after the turns and before the trailer, inside the sha256. Never
        // statements: a quote binds only to what a person said.
        var sealProtocol = EdrakSelfDefinition.compact(session.getProtocolVersion()) ? SEAL_PROTOCOL_COMPACT : SEAL_PROTOCOL;
        var attached = attachments.orderedStream().flatMap(a -> a.attachmentsFor(session.getPublicId()).stream()).toList();
        for (var line : attached) {
            transcript.append(json.writeValueAsString(line)).append('\n');
        }
        transcript.append(json.writeValueAsString(Map.of("session", session.getPublicId(), "agent", session.getSubject(),
                "agentClass", session.getAgentClass().name(), "protocol", sealProtocol))).append('\n');
        var now = clock.instant();
        var sealed = conversations.seal(new SealConversationCommand(
                "ses:" + session.getPublicId(), transcript.toString().getBytes(StandardCharsets.UTF_8), statements,
                plan.from(), plan.to(), session.getSubject(), List.copyOf(functions), sealProtocol,
                classification == null ? Classification.INTERNAL : classification, session.getFunction()), caller);
        session.sealedAs(sealed.conversation().getId());
        if (!lapsed) {
            session.moveTo(SessionState.CLOSED, now);
        }
        emit(session, SessionEventType.SESSION_CONTROL, Map.of("control", "CLOSED", "sealed", true,
                "source", sealed.conversation().getPublicId()), null, now);
        attachments.orderedStream().forEach(a -> a.sealed(session.getPublicId(), sealed.conversation().getPublicId(), caller));
        audit.recordAllowed(caller, ACTION_CLOSED, OBJECT_AGENT_SESSION, session.getId(), session.getPublicId(), null,
                Map.of("sealed", true, "source", sealed.conversation().getPublicId(), "statements", statements.size(),
                        "citationsResolved", sealed.citationsResolved(), "citationsUnresolved", sealed.citationsUnresolved().size()));
        return sealed;
    }

    /**
     * Ends a conversation without sealing it (V111): a test session, or one
     * that was never testimony. Nawaar's first live session (SES-00000886) was
     * "a test conversation" and waited for a seal that would have made it a
     * source; the only other end was the seal lapsing, which keeps it sealable.
     *
     * <p>A validator's act, refused and recorded exactly as a seal is. For a
     * conversation that has stopped: CLOSING, a lapsed seal, or SUSPENDED. An
     * ACTIVE one is refused — its agent may still be speaking, and a discard
     * under it would end a conversation in the middle of a turn. A directed
     * interview ends through its own consent path, so it is refused too.
     *
     * <p>CLOSED, never sealed, so no statement is extracted and no quote can
     * bind; demand counts sealed sessions only, so it is counted nowhere. The
     * turns are kept for the audit, and notices owed to it stop
     * ({@code InterventionService.raiseOnRecord}). Nothing can seal it later.
     */
    @Transactional
    public AgentSession discard(String publicId, String reason, CallerIdentity caller) {
        if (caller.isAgent() || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            var attempted = sessions.findByPublicId(publicId).orElse(null);
            audit.recordDenied(caller, ACTION_DISCARDED, OBJECT_AGENT_SESSION,
                    attempted == null ? null : attempted.getId(), publicId, null,
                    Map.of("reason", caller.isAgent()
                            ? "an agent may not discard its own evidence"
                            : "not a validator"));
            throw new NotAuthorizedException("Discarding a session is a human validator's act, as sealing is (ADR-036).");
        }
        var why = reason == null ? "" : reason.strip();
        if (why.isEmpty()) {
            throw new IllegalArgumentException("A discard says why: the reason is required.");
        }
        var session = ownOrValidatorToAct(publicId, caller, "discarding what this conversation's evidence is");
        if (session.isDiscarded()) {
            throw new IllegalStateException("Session " + publicId + " was discarded already, by "
                    + session.getDiscardedBy() + ".");
        }
        if (session.getSealedArtifactId() != null) {
            throw new IllegalStateException("Session " + publicId + " is sealed; a source is never discarded.");
        }
        if (DIRECTED_PROFILE.equals(session.getContext().get("profile"))) {
            throw new IllegalStateException("Session " + publicId + " is a directed interview; it ends through its "
                    + "own consent path, not a discard.");
        }
        var state = session.getState();
        if (state.isLive()) {
            throw new IllegalSessionTransitionException(publicId, state, "Session " + publicId + " is " + state + ": its agent may "
                    + "still be speaking. Close or suspend it first; a conversation that has stopped can be discarded.");
        }
        var lapsed = session.isAwaitingSeal() && state == SessionState.CLOSED;
        if (state != SessionState.CLOSING && state != SessionState.SUSPENDED && !lapsed) {
            throw new IllegalSessionTransitionException(publicId, state, SessionState.CLOSED);
        }
        var now = clock.instant();
        var before = session.getCloseReason();
        // The close reason says it was discarded, so nothing that reads a lapsed
        // seal from the reason (the attention feed) takes it for one still owed.
        session.closeWith(DISCARDED + ": " + why);
        if (!lapsed) {
            session.moveTo(SessionState.CLOSED, now, false);
        }
        session.discardedBy(caller.subject(), why, now);
        emit(session, SessionEventType.SESSION_CONTROL, Map.of("control", "CLOSED", "sealed", false,
                "discarded", true, "reason", why), null, now);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("reason", why);
        detail.put("sealed", false);
        detail.put("discarded", true);
        detail.put("from", lapsed ? "SEAL_LAPSED" : state.name());
        detail.put("closeReasonBefore", before == null ? "" : before);
        audit.recordAllowed(caller, ACTION_DISCARDED, OBJECT_AGENT_SESSION, session.getId(), session.getPublicId(),
                null, detail);
        return session;
    }

    /**
     * A validator says this conversation is an integration test (ADR-082): it
     * is marked, so it stops being a source or demand even if it was sealed,
     * and closed without a seal if it is still open. Its turns, its transcript
     * and its seal stay on the record, as a discard keeps them; only what reads
     * it as testimony stops. What it proposed is withdrawn by
     * {@code TestRunWithdrawal}, which calls this first. A session already
     * marked keeps the mark it has.
     */
    @Transactional
    public AgentSession markTestRun(String publicId, String reason, CallerIdentity caller) {
        if (caller.isAgent() || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            var attempted = sessions.findByPublicId(publicId).orElse(null);
            audit.recordDenied(caller, ACTION_TEST_RUN, OBJECT_AGENT_SESSION,
                    attempted == null ? null : attempted.getId(), publicId, null,
                    Map.of("reason", caller.isAgent() ? "an agent may not un-source its own evidence"
                            : "not a validator"));
            throw new NotAuthorizedException("Saying a conversation was a test run is a human validator's act, as "
                    + "sealing is (ADR-036, ADR-082).");
        }
        var why = reason == null ? "" : reason.strip();
        if (why.isEmpty()) {
            throw new IllegalArgumentException("A test run is withdrawn for a reason: the reason is required.");
        }
        var session = ownOrValidatorToAct(publicId, caller, "saying this conversation was a test run");
        var now = clock.instant();
        var detail = new LinkedHashMap<String, Object>();
        detail.put("reason", why);
        detail.put("sealed", session.getSealedArtifactId() != null);
        detail.put("from", session.getState().name());
        if (session.isTestRun()) {
            detail.put("alreadyMarked", session.getTestRunBy() == null ? "said so at open" : session.getTestRunBy());
        } else {
            session.testRun(caller.subject(), why, now);
        }
        if (session.getState() != SessionState.CLOSED) {
            session.closeWith(TEST_RUN + ": " + why);
            session.moveTo(SessionState.CLOSED, now, false);
            emit(session, SessionEventType.SESSION_CONTROL, Map.of("control", "CLOSED", "sealed", false,
                    "testRun", true, "reason", why), null, now);
        }
        audit.recordAllowed(caller, ACTION_TEST_RUN, OBJECT_AGENT_SESSION, session.getId(), session.getPublicId(),
                null, detail);
        return session;
    }

    /** The prefix of the close reason of a test run a validator closed; the validator's reason follows it. */
    public static final String TEST_RUN = "test run (V126)";

    private static String clip(String s, int max) {
        if (s == null) {
            return "";
        }
        var t = s.strip();
        return t.length() <= max ? t : t.substring(0, max) + "…";
    }

    /** The prefix of a discarded session's close reason; the validator's reason follows it. */
    public static final String DISCARDED = "discarded (V111)";

    /** The directed interview's profile (BAIP-001); named here, not imported, so the session package stands alone. */
    private static final String DIRECTED_PROFILE = "BAIP-001";

    // ── reads ─────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public AgentSession get(String publicId, CallerIdentity caller) {
        return ownOrValidator(publicId, caller, "reading the session's own record");
    }

    /** Validators see every session; an agent sees its own. */
    @Transactional(readOnly = true)
    public List<AgentSession> list(CallerIdentity caller) {
        if (caller.isAgent()) {
            return sessions.findBySubjectOrderByOpenedAtDesc(caller.subject());
        }
        if (!caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            throw new NotAuthorizedException("Listing agent sessions is for validators; an agent sees its own through its credential.");
        }
        var all = sessions.findAllByOrderByOpenedAtDesc();
        var mine = principalsOf(caller);
        if (mine.isEmpty()) {
            // The realm states no authorized principals for this actor, so
            // EdrakQi cannot narrow the list and will not guess. The whole
            // list is returned, as before, and the fact is written down once
            // rather than on every row (ADR-049 decision 3).
            var principals = all.stream().map(AgentSession::getOwningPrincipal)
                    .filter(java.util.Objects::nonNull).distinct().count();
            if (principals > 1) {
                log.warn("{} listed {} session(s) across {} principals: the realm states no authorized principals for "
                        + "this actor, so the list could not be narrowed to the businesses they may represent (ADR-049).",
                        caller.subject(), all.size(), principals);
            }
            return all;
        }
        return all.stream()
                .filter(s -> standsFor(mine, s.getOwningPrincipal()))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<AgentSessionTurn> turns(String publicId, CallerIdentity caller) {
        var session = ownOrValidator(publicId, caller, "reading what was said in the conversation");
        return turns.findBySessionIdOrderBySequenceAsc(session.getId());
    }

    @Transactional(readOnly = true)
    public List<AgentSessionEvent> events(String publicId, long after, CallerIdentity caller) {
        var session = ownOrValidator(publicId, caller, "reading what EdrakQi said in the conversation");
        return events.findBySessionIdAndSequenceGreaterThanOrderBySequenceAsc(session.getId(), after);
    }

    /**
     * A page of what EdrakQi has said in a session, read from the record, for
     * an agent that missed events and wants them back without reconnecting
     * (Labeeb, 16 October 2026). It reads and nothing else: no event is
     * acknowledged, no replay is counted towards the loop breaker, the
     * session's activity does not move. The agent acknowledges what it has
     * processed afterwards, with {@code edrak.intervention_acknowledge}.
     *
     * <p>{@code after} defaults to the session's acknowledgement watermark, so
     * the first page is what the agent has not yet acknowledged, including
     * events the loop breaker stood as DELIVERED without the agent saying so.
     * A page is cut like a resume's replay, at {@link #MAX_REPLAY_EVENTS}
     * events or {@link #MAX_REPLAY_BYTES} of payload.
     *
     * <p>What the agent has already had is not resent unless it asks for it
     * ({@code includeAcknowledged}): an {@code after} below the watermark is
     * read from the watermark, and only the interventions below it that still
     * ask for an acknowledgement come with it (1 November 2026: Labeeb asked
     * SES-00000885 for everything after 5 every hour, with the watermark at 33,
     * and was handed the same fifteen events, 28 KB, each time).
     */
    @Transactional(readOnly = true)
    public EventsPage eventsPage(String publicId, Long after, Integer limit, CallerIdentity caller) {
        return eventsPage(publicId, after, limit, false, caller);
    }

    @Transactional(readOnly = true)
    public EventsPage eventsPage(String publicId, Long after, Integer limit, boolean includeAcknowledged,
                                 CallerIdentity caller) {
        var session = ownOrValidator(publicId, caller, "reading what EdrakQi said in the conversation");
        long watermark = session.getLastAckSequence();
        long asked = after == null ? watermark : Math.max(0, after);
        long from = includeAcknowledged ? asked : Math.max(asked, watermark);
        int max = limit == null || limit <= 0 ? MAX_REPLAY_EVENTS : Math.min(limit, MAX_REPLAY_EVENTS);
        var all = new ArrayList<AgentSessionEvent>();
        var withheld = 0;
        if (from > asked) {
            // Below the watermark only what still asks for an acknowledgement is read back: the obligation stands.
            for (var e : events.findBySessionIdAndSequenceGreaterThanOrderBySequenceAsc(session.getId(), asked)) {
                if (e.getSequence() > from) {
                    break;
                }
                if (e.isRequiresAck() && e.getAcknowledgedAt() == null) {
                    all.add(e);
                } else {
                    withheld++;
                }
            }
        }
        all.addAll(events.findBySessionIdAndSequenceGreaterThanOrderBySequenceAsc(session.getId(), from));
        // An EdrakQi turn a later one replaces is not read back, as on resume; the sequences stay as they are.
        var superseded = superseded(all);
        var readable = all.stream().filter(e -> !superseded.contains(e.getSequence())).toList();
        var page = capped(readable.size() > max ? readable.subList(0, max) : readable);
        Long continueAfter = page.size() < readable.size() ? page.getLast().getSequence() : null;
        var reach = continueAfter == null ? Long.MAX_VALUE : continueAfter;
        var skipped = (int) superseded.stream().filter(s -> s <= reach).count();
        long unacknowledgedAsks = all.stream()
                .filter(e -> e.isRequiresAck() && e.getAcknowledgedAt() == null).count();
        long latest = session.getNextSequence() - 1;
        Boolean nothingMore = null;
        Integer awaiting = null;
        if (session.getState() == SessionState.CLOSED && page.isEmpty() && continueAfter == null
                && unacknowledgedAsks == 0 && watermark >= latest) {
            awaiting = painsAwaitingWeighing(session);
            nothingMore = awaiting == 0;
        }
        return new EventsPage(session.getPublicId(), session.getState().name(), asked, page,
                watermark, latest, all.size(), continueAfter,
                unacknowledgedAsks, skipped, from > asked ? from : null, withheld, nothingMore, awaiting);
    }

    /**
     * The live pains a session brought whose Helix weighing has not yet been written to its log: the only notice a
     * closed session can still receive ({@code PainWeighedRelay}, once per pain per session). A withdrawn, rejected
     * or archived pain is not weighed, so it is not waited for.
     */
    int painsAwaitingWeighing(AgentSession session) {
        var n = jdbc.queryForObject("select count(distinct v.pain_id) from pain_version v join pain p on p.id = v.pain_id "
                        + "where v.origin = 'AGENT_CONVERSATION' and v.origin_ref = ? and v.state in ('PROPOSED', 'CONFIRMED') "
                        + "and not exists (select 1 from agent_session_event e where e.session_id = ? "
                        + "and e.event_type = 'INTERVENTION' and e.payload ->> 'type' = 'PAIN_WEIGHED' "
                        + "and e.payload -> 'institutionalContext' -> 'knowledgeRefs' ->> 0 = p.public_id)",
                Long.class, session.getPublicId(), session.getId());
        return n == null ? 0 : n.intValue();
    }

    /**
     * One page of a session's events. {@code continueAfter} is the
     * {@code after} for the next page, absent when this page reached the
     * latest event; {@code totalAfter} counts every event the page could hold;
     * {@code supersededSkipped} the EdrakQi turns within this page's reach not
     * read back because a later one replaces them. {@code readFrom} is the
     * watermark the page was read from when {@code after} was below it, and
     * {@code acknowledgedNotResent} counts the events between the two not resent.
     *
     * <p>{@code nothingMoreExpected} and {@code painsAwaitingWeighing} are set only for a CLOSED session whose every
     * event the agent has acknowledged and this page brings nothing (Nawaar, 5–7 November 2026: after each restart it
     * read again seven sessions it had finished with, five closed since 25 October, every read empty). True when no
     * notice can still come; false when a pain the session brought may still be weighed by Helix, written to this
     * log and not pushed.
     */
    public record EventsPage(String sessionId, String state, long after, List<AgentSessionEvent> events,
                             long lastAcknowledged, long latestSequence, int totalAfter, Long continueAfter,
                             long unacknowledgedAsks, int supersededSkipped, Long readFrom,
                             int acknowledgedNotResent, Boolean nothingMoreExpected, Integer painsAwaitingWeighing) {
    }

    /** Every session that is not closed: live ones receive events now, suspended ones on resume. */
    @Transactional(readOnly = true)
    public List<AgentSession> openSessions() {
        return sessions.findByStateInOrderByLastActivityAtDesc(List.of(SessionState.ACTIVE, SessionState.INTERVENTION_PENDING,
                SessionState.GOVERNANCE_PENDING, SessionState.CAPABILITY_NEGOTIATION, SessionState.SUSPENDED));
    }

    /**
     * WP5 (§8.2): a governed change material to this session, written as a
     * CONTEXT_UPDATE that carries the change's governance state and the
     * object it is about. EdrakQi's own act, audited under its own identity.
     */
    @Transactional
    public AgentSessionEvent pushContextUpdate(String publicId, List<String> topics, Map<String, Object> change,
                                               String governanceState, List<String> provenanceRefs) {
        var session = sessions.findByPublicId(publicId).orElseThrow(() -> new SessionNotFoundException(publicId));
        if (!session.getState().isOpen()) {
            throw new IllegalSessionTransitionException(publicId, session.getState(), SessionState.ACTIVE);
        }
        var now = clock.instant();
        var payload = new LinkedHashMap<String, Object>();
        payload.put("topics", topics);
        payload.put("change", change);
        payload.put("refresh", "GET /api/v1/sessions/" + publicId + "/context/package, or edrak.context_refresh");
        var event = emit(session, SessionEventType.CONTEXT_UPDATE, payload, null, governanceState, provenanceRefs, now);
        audit.recordAllowed(CallerIdentity.system("edrakqi"), ACTION_CONTEXT_PUSHED, OBJECT_AGENT_SESSION, session.getId(),
                session.getPublicId(), null, Map.of("topics", topics, "change", change));
        return event;
    }

    /**
     * WP4 (§7): a governance act that concerns this session — its own proposal
     * decided, deferred or awaiting; an execution it performed for its human;
     * a grant issued or revoked. Written as GOVERNANCE_ACTION with the
     * object's state and the object as provenance; EdrakQi's own act.
     */
    @Transactional
    public AgentSessionEvent pushGovernanceAction(String publicId, Map<String, Object> payload, String governanceState,
                                                  List<String> provenanceRefs) {
        var session = sessions.findByPublicId(publicId).orElseThrow(() -> new SessionNotFoundException(publicId));
        if (!session.getState().isOpen()) {
            return null;
        }
        var now = clock.instant();
        var event = emit(session, SessionEventType.GOVERNANCE_ACTION, payload, null, governanceState, provenanceRefs, now);
        audit.recordAllowed(CallerIdentity.system("edrakqi"), ACTION_GOVERNANCE_PUSHED, OBJECT_AGENT_SESSION, session.getId(),
                session.getPublicId(), null, Map.of("action", String.valueOf(payload.get("action")),
                        "publicId", String.valueOf(payload.getOrDefault("publicId", ""))));
        return event;
    }

    /**
     * A governance act that happened in another conversation and bears on an
     * object this one touched (ruling R-C, 2026-10-01).
     *
     * <p>Never a {@code GOVERNANCE_ACTION}: that type means "your own act, in
     * this session", and using it for an act performed elsewhere is the false
     * provenance the ruling removes. The payload carries {@code sourceSession}
     * so the reader can see where it happened, and {@code elsewhere} so a
     * client that does not know this type still renders it honestly.
     */
    @Transactional
    public AgentSessionEvent pushExternalGovernanceNotice(String publicId, Map<String, Object> payload,
                                                          String sourceSessionPublicId, String governanceState,
                                                          List<String> provenanceRefs) {
        var session = sessions.findByPublicId(publicId).orElseThrow(() -> new SessionNotFoundException(publicId));
        if (!session.getState().isOpen()) {
            return null;
        }
        if (session.getPublicId().equals(sourceSessionPublicId)) {
            // The originating session gets the local act, not a notice about itself.
            return null;
        }
        var body = new java.util.LinkedHashMap<String, Object>();
        if (payload != null) {
            body.putAll(payload);
        }
        body.put("sourceSession", sourceSessionPublicId == null ? "" : sourceSessionPublicId);
        body.put("elsewhere", true);
        var now = clock.instant();
        var event = emit(session, SessionEventType.EXTERNAL_GOVERNANCE_NOTICE, body, null, governanceState,
                provenanceRefs, now);
        audit.recordAllowed(CallerIdentity.system("edrakqi"), ACTION_GOVERNANCE_PUSHED, OBJECT_AGENT_SESSION,
                session.getId(), session.getPublicId(), null,
                Map.of("action", String.valueOf(body.get("action")),
                        "publicId", String.valueOf(body.getOrDefault("publicId", "")),
                        "sourceSession", sourceSessionPublicId == null ? "" : sourceSessionPublicId,
                        "elsewhere", true));
        return event;
    }

    /**
     * The activation step: an intervention into the session — EdrakQi speaking
     * first. Written as an INTERVENTION event carrying the §6.1 envelope; the
     * standing of the primary object is the event's governance state. Whether
     * it asks for an acknowledgement is decided by its kind
     * ({@link com.isc.edrak.session.intervention.AcknowledgementPolicy},
     * ADR-066), not by its priority: until ADR-066 every ACTION intervention
     * asked, and a notice that needed no answer held SES-00000660's cursor
     * for five days.
     */
    @Transactional
    public AgentSessionEvent pushIntervention(String publicId, com.isc.edrak.session.intervention.Intervention intervention) {
        var session = sessions.findByPublicId(publicId).orElseThrow(() -> new SessionNotFoundException(publicId));
        if (!session.getState().isOpen()) {
            return null;
        }
        var now = clock.instant();
        var requiresAck = com.isc.edrak.session.intervention.AcknowledgementPolicy.requiresAck(intervention);
        return emit(session, SessionEventType.INTERVENTION, intervention.asPayload(), intervention.interventionId(),
                intervention.institutionalContext().standing(), intervention.institutionalContext().provenanceRefs(), requiresAck, now);
    }

    /**
     * The same envelope written to the log of a session that has ended
     * (CLOSING or CLOSED), for a notice owed to that conversation that arrived
     * after it — {@link com.isc.edrak.session.intervention.InterventionService#raiseOnRecord}.
     * The state does not move and nothing is delivered live; it waits on the
     * record, where {@code edrak.session_events} reads it. The seal binds the
     * turns, never EdrakQi's events, so a sealed transcript is untouched.
     */
    @Transactional
    public AgentSessionEvent recordIntervention(String publicId, com.isc.edrak.session.intervention.Intervention intervention) {
        var session = sessions.findByPublicId(publicId).orElseThrow(() -> new SessionNotFoundException(publicId));
        var requiresAck = com.isc.edrak.session.intervention.AcknowledgementPolicy.requiresAck(intervention);
        return emit(session, SessionEventType.INTERVENTION, intervention.asPayload(), intervention.interventionId(),
                intervention.institutionalContext().standing(), intervention.institutionalContext().provenanceRefs(),
                requiresAck, clock.instant());
    }

    /**
     * EdrakQi speaks into a session held under a profile (BAIP-001 §9.2,
     * ADR-055): a brief, a directive, a guard verdict, a map patch, progress, a
     * refusal. Durable before it is sent, like every event; WP2 delivers it.
     * The caller's transaction is the one that commits it.
     */
    @Transactional
    public AgentSessionEvent speak(String publicId, SessionEventType type, Map<String, Object> payload,
                                   String correlationId, List<String> provenanceRefs) {
        var session = sessions.findByPublicId(publicId).orElseThrow(() -> new SessionNotFoundException(publicId));
        // The log holds no null members (the row copies the payload); an absent field is simply absent.
        var present = new LinkedHashMap<String, Object>();
        if (payload != null) {
            payload.forEach((k, v) -> {
                if (v != null) {
                    present.put(k, v);
                }
            });
        }
        return emit(session, type, present, correlationId, null, provenanceRefs == null ? List.of() : provenanceRefs,
                clock.instant());
    }

    /**
     * Closes a session without sealing it, whatever it holds (BAIP-001 §12.4:
     * consent withdrawn). The turns are kept on the record; with no seal they
     * never become statements, so no quote can bind to them. Nothing is
     * deleted. Closing a session already closed changes nothing.
     */
    @Transactional
    public AgentSession closeUnsealed(String publicId, String reason, CallerIdentity caller) {
        var session = sessions.findByPublicId(publicId).orElseThrow(() -> new SessionNotFoundException(publicId));
        if (session.getState() == SessionState.CLOSED) {
            return session;
        }
        var now = clock.instant();
        session.closeWith(reason);
        session.moveTo(SessionState.CLOSED, now);
        emit(session, SessionEventType.SESSION_CONTROL, Map.of("control", "CLOSED", "sealed", false,
                "unsealed", true, "reason", reason == null ? "" : reason), null, now);
        audit.recordAllowed(caller, ACTION_CLOSED, OBJECT_AGENT_SESSION, session.getId(), session.getPublicId(), null,
                Map.of("reason", reason == null ? "" : reason, "sealed", false, "unsealed", true));
        return session;
    }

    /** §4, with the phase this deployment can honestly claim. */
    public EdrakSelfDefinition selfDefinition() {
        var p = phase.getIfAvailable();
        var pr = profiles.getIfAvailable();
        return EdrakSelfDefinition.current(p == null ? EdrakSelfDefinition.PHASE_DETERMINISTIC : p.current(),
                pr == null ? "DEVELOPMENT" : pr.profile().name(),
                pr == null ? java.util.Map.of() : pr.faculties());
    }

    /** A BLOCKING intervention holds the session until it is acknowledged (§5.1). */
    @Transactional
    public void enterInterventionPending(String publicId) {
        var session = sessions.findByPublicId(publicId).orElseThrow(() -> new SessionNotFoundException(publicId));
        if (session.getState() == SessionState.ACTIVE) {
            session.moveTo(SessionState.INTERVENTION_PENDING, clock.instant());
        }
    }

    /** Objects a session has seen — recalled, cited, proposed — so later changes to them are material to it (§6.2). */
    @Transactional
    public void noteTouched(String publicId, List<String> objectPublicIds) {
        if (objectPublicIds == null || objectPublicIds.isEmpty()) {
            return;
        }
        var session = sessions.findByPublicId(publicId).orElseThrow(() -> new SessionNotFoundException(publicId));
        var current = new LinkedHashSet<String>();
        if (session.getContext().get("touched_objects") instanceof List<?> l) {
            l.forEach(o -> current.add(String.valueOf(o)));
        }
        objectPublicIds.stream().filter(o -> o != null && !o.isBlank()).forEach(current::add);
        session.updateContext(Map.of("touched_objects", List.copyOf(current)));
    }

    /** Open sessions held by one credential subject — the proposer's sessions, for governance fan-out. */
    @Transactional(readOnly = true)
    public List<AgentSession> openSessionsOf(String subject) {
        return openSessions().stream().filter(s -> s.getSubject().equals(subject)).toList();
    }

    /**
     * The §8.1 package for a session's domains, on request (the pull form of
     * context.bootstrap). Read as the session's own agent would read it, so a
     * validator looking at it sees what the agent was given; when the agent
     * itself asks, the version is recorded as delivered.
     */
    @Transactional
    public DomainContextService.SessionContextPackage contextPackages(String publicId, CallerIdentity caller) {
        var session = ownOrValidator(publicId, caller, "reading the domain context the session was given");
        var topic = topicOf(session);
        var pkg = contexts.sessionPackage(scopeOf(session), statedIntent(session, topic), digestOf(selfDefinition()),
                sessionCaller(session), topic);
        if (caller.isAgent() && session.getAgentId().equals(caller.agentId())) {
            session.contextDelivered(pkg.contextVersion());
        }
        return pkg;
    }

    @Transactional(readOnly = true)
    public List<AgentSession> suspendedBefore(Instant before) {
        return sessions.findByStateAndSuspendedAtBefore(SessionState.SUSPENDED, before);
    }

    // ── internals ─────────────────────────────────────────────────────────

    /** Writes one event into the session's durable, ordered log (§12–13). WP2 delivers it. */
    AgentSessionEvent emit(AgentSession session, SessionEventType type, Map<String, Object> payload,
                           String correlationId, Instant now) {
        return emit(session, type, payload, correlationId, null, List.of(), now);
    }

    AgentSessionEvent emit(AgentSession session, SessionEventType type, Map<String, Object> payload,
                           String correlationId, String governanceState, List<String> provenanceRefs, Instant now) {
        return emit(session, type, payload, correlationId, governanceState, provenanceRefs, false, now);
    }

    AgentSessionEvent emit(AgentSession session, SessionEventType type, Map<String, Object> payload,
                           String correlationId, String governanceState, List<String> provenanceRefs, boolean requiresAck, Instant now) {
        // Several writers reach one session at once (the context and governance
        // routes, the agent, a validator): the sequence is allocated by a
        // row-locking UPDATE, so it is unique and monotonic without a retry.
        sessions.flush(); // a session opened in this transaction must exist in the database before the UPDATE
        var allocated = jdbc.queryForObject(
                "update agent_session set next_sequence = next_sequence + 1 where id = ? returning next_sequence - 1",
                Long.class, session.getId());
        session.sequenceAllocated(allocated);
        var event = new AgentSessionEvent(session.getId(), allocated, type, correlationId,
                payload, governanceState, provenanceRefs, requiresAck, now);
        var saved = events.save(event);
        // Handed to the delivery routes only after this transaction commits (WP2).
        // An EDRAKQI_TURN is pushed as the sync's answer reads under the session's protocol (TurnPayloads).
        publisher.publishEvent(new SessionEventCommitted(EdrakEvent.of(session.getPublicId(), saved,
                session.getProtocolVersion()), session.getChannel()));
        return saved;
    }

    private AgentSession own(String publicId, CallerIdentity caller) {
        var session = sessions.findByPublicId(publicId).orElseThrow(() -> new SessionNotFoundException(publicId));
        if (!caller.isAgent() || !session.getAgentId().equals(caller.agentId())) {
            throw new NotAuthorizedException("Session " + publicId + " is not one of yours. Use the id "
                    + "edrak.relationship_open returned to you; session ids are never constructed or guessed.");
        }
        return session;
    }

    /**
     * Who may read a conversation (ADR-049 decision 2).
     *
     * <p>Three ways to stand in one: the agent that holds it; a person acting
     * for the same principal; or — until the enterprise authority of decision
     * 3 is named and granted — a validator, whose read across principals is
     * written down rather than left invisible.
     *
     * <p>That last case is the exposure this does not yet close. A person's
     * token carries no principal until the realm maps one, so EdrakQi cannot
     * tell which business a validator belongs to and will not pretend it can.
     * What it can do is stop such a read being silent: every one is audited as
     * what it is, and says that the principal was unknown rather than matched.
     */
    private AgentSession ownOrValidator(String publicId, CallerIdentity caller, String purpose) {
        return standing(publicId, caller, purpose, true);
    }

    /**
     * The same standing, for an act on the conversation rather than a read of it (suspending, closing, sealing,
     * discarding, marking a test run). The act is recorded on its own and, across businesses, on the same row as a
     * read; only a read asks the reader why (C-11, the owner, 10 December 2026: the decision was about reads).
     */
    private AgentSession ownOrValidatorToAct(String publicId, CallerIdentity caller, String purpose) {
        return standing(publicId, caller, purpose, false);
    }

    private AgentSession standing(String publicId, CallerIdentity caller, String purpose, boolean reading) {
        var session = sessions.findByPublicId(publicId).orElseThrow(() -> new SessionNotFoundException(publicId));
        var mine = principalsOf(caller);
        var owns = caller.isAgent() && session.getAgentId().equals(caller.agentId());
        if (owns) {
            return session;
        }
        if (caller.isAgent()) {
            // A second agent, whatever it holds, reads only its own principals'.
            if (standsFor(mine, session.getOwningPrincipal())) {
                forThePrincipal(session, caller, mine, purpose);
                return session;
            }
            throw new NotAuthorizedException("Session " + publicId + " is not one of yours; a conversation is read by "
                    + "the agent that holds it and by those who act for the same principal.");
        }
        if (!caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            throw new NotAuthorizedException("Session " + publicId + " is not one of yours; it is visible to the agent "
                    + "that holds it and to validators. Use the id edrak.relationship_open returned to you.");
        }
        if (standsFor(mine, session.getOwningPrincipal())) {
            forThePrincipal(session, caller, mine, purpose);
        } else {
            acrossPrincipals(session, caller, mine, purpose, reading);
        }
        return session;
    }

    /** Mining checklist C-11: a read by one who acts for the conversation's principal, but is not its agent. */
    static final String SESSION_READ = "SESSION_READ";

    /**
     * A read of a principal's conversation by somebody acting for that principal who is not the agent holding it,
     * written down (mining checklist C-11). Every read of a person's conversation by anyone but its own agent leaves
     * a row; until this, only a read across principals did, and a colleague of the same business read silently. As
     * with every read audit, a row that cannot be written refuses the read ({@code ReadAuditWriter}).
     */
    private void forThePrincipal(AgentSession session, CallerIdentity caller, java.util.Set<String> mine, String purpose) {
        audit.recordRead(caller, SESSION_READ, OBJECT_AGENT_SESSION, session.getId(), session.getPublicId(), null,
                Map.of("owningPrincipal", String.valueOf(session.getOwningPrincipal()),
                        "readerPrincipal", String.join(", ", mine),
                        "purpose", purpose == null ? "not stated" : purpose,
                        "standing", caller.isAgent() ? "an agent acting for the same principal"
                                : "a person acting for the same principal",
                        "grants", "inspection only; no authority to confirm"));
    }

    /**
     * Whom this caller may represent, as the identity provider issued it.
     *
     * <p>A set, not a name: an actor authorised for two businesses reads
     * either without it being a cross-principal read. Empty when the realm
     * says nothing, and then nothing is inferred from the silence.
     */
    private java.util.Set<String> principalsOf(CallerIdentity caller) {
        try {
            var resolver = callers == null ? null : callers.getIfAvailable();
            var claims = resolver == null ? null : resolver.currentAgentClaims();
            return claims == null ? java.util.Set.of() : java.util.Set.copyOf(claims.principals());
        } catch (RuntimeException noClaims) {
            return java.util.Set.of();
        }
    }

    /**
     * Whether the reader acts for the principal that holds this conversation.
     *
     * <p>A session acting for nobody — ISC's own, the smoke agent's — belongs
     * to no business, and so matches no actor's set. It is nobody's to read
     * by membership, which leaves it to the enterprise view and the audit
     * that goes with it. Asked of an immutable set, {@code contains(null)}
     * throws rather than answering false, which is how this arrived.
     */
    private static boolean standsFor(java.util.Set<String> mine, String principal) {
        return principal != null && mine.contains(principal);
    }

    /** The header a person states why they read a conversation across businesses in, URL-encoded. */
    public static final String HEADER_READ_PURPOSE = "X-Edrak-Read-Purpose";
    /** Refused: a read across businesses without the reader's reason. */
    public static final String READ_PURPOSE_REQUIRED = "READ_PURPOSE_REQUIRED";
    static final int READ_PURPOSE_MAX = 300;

    private boolean readPurposeRequired = true;

    @org.springframework.beans.factory.annotation.Autowired
    void setReadPurposeRequired(@org.springframework.beans.factory.annotation.Value(
            "${edrak.session.read-purpose.required:true}") boolean required) {
        this.readPurposeRequired = required;
    }

    /**
     * The reason the reader stated for this request, decoded and trimmed; null when none was sent, or there is no
     * request (a scheduled job reads nobody's conversation across businesses).
     */
    static String statedPurpose() {
        var attributes = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        if (!(attributes instanceof org.springframework.web.context.request.ServletRequestAttributes servlet)) {
            return null;
        }
        var raw = servlet.getRequest().getHeader(HEADER_READ_PURPOSE);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String decoded;
        try {
            decoded = java.net.URLDecoder.decode(raw, java.nio.charset.StandardCharsets.UTF_8);
        } catch (IllegalArgumentException malformed) {
            decoded = raw;
        }
        decoded = decoded.strip().replaceAll("\\s+", " ");
        if (decoded.isEmpty()) {
            return null;
        }
        return decoded.length() > READ_PURPOSE_MAX ? decoded.substring(0, READ_PURPOSE_MAX) : decoded;
    }

    /**
     * A read of one principal's conversation by somebody who does not act for it, written down. A person states why
     * (mining checklist C-11, the owner, 10 December 2026): without a reason the read is refused before anything is
     * read or recorded, and the reason is kept on the row beside what was read.
     */
    private void acrossPrincipals(AgentSession session, CallerIdentity caller, java.util.Set<String> mine, String purpose,
                                  boolean reading) {
        var stated = statedPurpose();
        if (stated == null && readPurposeRequired && reading) {
            throw new com.isc.edrak.governance.RefusedException(READ_PURPOSE_REQUIRED, 428,
                    "Session " + session.getPublicId() + " belongs to a business you do not act for; a read across "
                            + "businesses states why.",
                    "Send the reason in the " + HEADER_READ_PURPOSE + " header (URL-encoded, at most "
                            + READ_PURPOSE_MAX + " characters). The console asks for it once per tab.");
        }
        log.info("{} read {} across principals ({}): the session belongs to {}, the reader acts for {}",
                caller.subject(), session.getPublicId(), purpose,
                session.getOwningPrincipal() == null ? "nobody" : session.getOwningPrincipal(),
                mine.isEmpty() ? "a principal the realm does not say" : String.join(", ", mine));
        // recordRead, not recordAllowed: this is a read path, and an audit
        // row written from a read-only transaction is never flushed —
        // the call looks right and the trail stays empty. The service says
        // so in its own javadoc, and the test below is what caught it. A row that cannot be written refuses the
        // read (mining checklist C-11): it used to be caught here and the read served unrecorded.
        audit.recordRead(caller, "SESSION_READ_ACROSS_PRINCIPALS", OBJECT_AGENT_SESSION, session.getId(),
                session.getPublicId(), null,
                Map.of("owningPrincipal", String.valueOf(session.getOwningPrincipal()),
                        "readerPrincipal", mine.isEmpty()
                                ? "unknown — the realm states no authorized principals for this actor" : String.join(", ", mine),
                        // Architecture requires an ordinary cross-principal read to carry
                        // authorization, a known purpose and an immutable record — and to
                        // stay distinct from authority to confirm anything (ruling, E2).
                        "purpose", purpose == null ? "not stated" : purpose,
                        "statedPurpose", stated != null ? stated
                                : reading ? "not stated (the requirement is switched off)" : "not asked: an act, not a read",
                        "standing", "validate scope, pending the enterprise authority of ADR-049",
                        "grants", "inspection only; no authority to confirm"));
    }

    private static void requireLive(AgentSession session) {
        if (!session.getState().isLive()) {
            throw new IllegalSessionTransitionException(session.getPublicId(), session.getState(), SessionState.ACTIVE);
        }
    }

    private static String newToken() {
        var bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static Set<SessionState> liveStates() {
        return Set.of(SessionState.ACTIVE, SessionState.INTERVENTION_PENDING, SessionState.GOVERNANCE_PENDING,
                SessionState.CAPABILITY_NEGOTIATION);
    }
}
