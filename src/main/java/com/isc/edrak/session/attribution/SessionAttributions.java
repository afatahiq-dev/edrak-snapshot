package com.isc.edrak.session.attribution;

import com.isc.edrak.channel.PersonChannelLinks;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.outbox.OutboxEventRecorded;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.AgentClass;
import com.isc.edrak.session.AgentIdentityEnvelope;
import com.isc.edrak.session.AgentSession;
import com.isc.edrak.session.AgentSessionRepository;
import com.isc.edrak.session.AgentSessionService;
import com.isc.edrak.session.PrincipalType;
import com.isc.edrak.session.SessionNotFoundException;
import com.isc.edrak.withdrawal.TestRunWithdrawal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Whose testimony a business agent's session is (ADR-097; Architecture's implementation audit of 2 November 2026,
 * workstream A, backlog item 12).
 *
 * <p>Every Nawaar session acts for the SYSTEM principal {@code isc-domain-discovery}; a business agent may not act for
 * a human (ARP-001 §3.2), and not one of its turns names a speaker. Fourteen sessions after 25 October brought more
 * than three hundred pains, and nothing on the record said whether an expert or the owner testing it had spoken.
 *
 * <p><b>The status</b>, read from the record every time (never stored as a conclusion):
 * <ol>
 *   <li>{@code TEST}: the ADR-082 mark ({@code test_run_at}), however it was set;</li>
 *   <li>{@code EXPERT}: a person, the first of: the one a person attributed it to; the one the agent named at open
 *       through a channel handle that person linked ({@code sessionContext.expert_speaker}); the human it acts for
 *       ({@code acting_for} HUMAN, or its owning principal) when that is a known person; the linked speaker of most
 *       of its HUMAN turns ({@code speaker_principal_ref}, never a {@code whatsapp:} pseudonym) when a known person.
 *       Whether that person is a live named expert of the session's areas ({@code area_expert}) is said beside it,
 *       and changes nothing: a naming gives no authority (ADR-093);</li>
 *   <li>{@code UNATTRIBUTED}: neither.</li>
 * </ol>
 *
 * <p><b>Record, don't refuse.</b> An unattributed business-agent session is recorded once, at open or at its first
 * proposal ({@code SESSION_UNATTRIBUTED}), and what it proposed reads "testimony not attributed" wherever the record
 * shows its origin. With {@code edrak.session.business-agent.require-attribution} on, opening a business-agent
 * session that is neither a test run nor names an expert is refused ({@code SESSION_ATTRIBUTION_REQUIRED}). Off by
 * default. Never anything to do with an enterprise agent, a human-mediated one or the console's chat.
 *
 * <p><b>A person settles it.</b> A person holding {@code edrak.validate} attributes a session TEST (the ADR-082 mark;
 * withdrawing what it proposed is offered, never run) or EXPERT (a known person), audited
 * {@code SESSION_ATTRIBUTED}. An agent never attributes a session, its own included.
 *
 * <p><b>Article 11</b> is untouched: {@code AdvisorDisclosure} counts every business-agent session's pains as an
 * expert's, attributed or not. That is the safer reading for disclosure, and the one this keeps.
 */
@Service
public class SessionAttributions {

    public static final String OBJECT = "AGENT_SESSION";
    public static final String ACTION_UNATTRIBUTED = "SESSION_UNATTRIBUTED";
    public static final String ACTION_ATTRIBUTED = "SESSION_ATTRIBUTED";
    public static final String ACTION_REFUSED = "SESSION_REFUSED";
    public static final String CODE_REQUIRED = "SESSION_ATTRIBUTION_REQUIRED";

    /** The sessionContext key under which a business agent names its expert at open: {channel, userId}. */
    public static final String EXPERT_SPEAKER = "expert_speaker";

    private static final Logger log = LoggerFactory.getLogger(SessionAttributions.class);
    private static final String PSEUDONYM = "whatsapp:";

    private final JdbcTemplate jdbc;
    private final AgentSessionRepository sessions;
    private final ObjectProvider<AgentSessionService> sessionService;
    private final ObjectProvider<TestRunWithdrawal> testRuns;
    private final ObjectProvider<PersonChannelLinks> links;
    private final AuditService audit;
    private final Clock clock;
    private volatile boolean requireAttribution;

    public SessionAttributions(JdbcTemplate jdbc, AgentSessionRepository sessions,
                               ObjectProvider<AgentSessionService> sessionService,
                               ObjectProvider<TestRunWithdrawal> testRuns, ObjectProvider<PersonChannelLinks> links,
                               AuditService audit, Clock clock,
                               @Value("${edrak.session.business-agent.require-attribution:false}")
                               boolean requireAttribution) {
        this.jdbc = jdbc;
        this.sessions = sessions;
        this.sessionService = sessionService;
        this.testRuns = testRuns;
        this.links = links;
        this.audit = audit;
        this.clock = clock;
        this.requireAttribution = requireAttribution;
    }

    public boolean requireAttribution() {
        return requireAttribution;
    }

    /** For tests: the switch, as {@code EDRAK_SESSION_BUSINESS_AGENT_REQUIRE_ATTRIBUTION} sets it. */
    public void requireAttribution(boolean on) {
        this.requireAttribution = on;
    }

    // ── reading ───────────────────────────────────────────────────────────

    /** A session's row, as the computation reads it. */
    record Row(UUID id, String publicId, String agentId, String agentClass, String state, List<String> areas,
               String actingForType, String actingForId, String owningPrincipal, Instant testRunAt, String testRunBy,
               String testRunReason, String kind, String personSub, String personName, String attributedBy,
               Instant attributedAt, String attributionReason, String declaredExpert, Instant recordedAt,
               Instant openedAt, String principalSource) {
    }

    /**
     * Whether a session's owning principal was vouched for by the credential, and so may say whose testimony the
     * session is (C-02). A principal the agent named on its own envelope ({@code ENVELOPE}) is kept as what the agent
     * said, but it is the agent's word about who it speaks for: counting it would let any business agent whose
     * credential carries no {@code acting_for} claim make its words any known person's testimony, and so their
     * response to a contest of their pain. Issued claims are the identity provider's word; {@code BACKFILL} is V049's
     * reading of what the session carried before sources were recorded.
     */
    static boolean vouched(String principalSource) {
        return "ISSUED_CLAIMS".equals(principalSource) || "BACKFILL".equals(principalSource);
    }

    private static final String COLUMNS = """
            id, public_id, agent_id, agent_class, state, domain_scope, acting_for_type, acting_for_id,
            owning_principal, test_run_at, test_run_by, test_run_reason, attribution_kind, attributed_person_sub,
            attributed_person_name, attributed_by, attributed_at, attribution_reason, declared_expert_sub,
            unattributed_recorded_at, opened_at, principal_source""";

    private static Row row(ResultSet rs, int n) throws SQLException {
        var scope = rs.getArray("domain_scope");
        return new Row(rs.getObject("id", UUID.class), rs.getString("public_id"), rs.getString("agent_id"),
                rs.getString("agent_class"), rs.getString("state"),
                scope == null ? List.of() : Arrays.stream((Object[]) scope.getArray()).map(String::valueOf).toList(),
                rs.getString("acting_for_type"), rs.getString("acting_for_id"), rs.getString("owning_principal"),
                instant(rs, "test_run_at"), rs.getString("test_run_by"), rs.getString("test_run_reason"),
                rs.getString("attribution_kind"), rs.getString("attributed_person_sub"),
                rs.getString("attributed_person_name"), rs.getString("attributed_by"), instant(rs, "attributed_at"),
                rs.getString("attribution_reason"), rs.getString("declared_expert_sub"),
                instant(rs, "unattributed_recorded_at"), instant(rs, "opened_at"), rs.getString("principal_source"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        var t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }

    /** The session's attribution; null when it is not a business agent's. */
    @Transactional(readOnly = true)
    public SessionAttribution of(String publicId) {
        var found = of(List.of(publicId));
        return found.get(publicId);
    }

    /** The attribution of each business agent's session among these; the others are absent. */
    @Transactional(readOnly = true)
    public Map<String, SessionAttribution> of(Collection<String> publicIds) {
        if (publicIds == null || publicIds.isEmpty()) {
            return Map.of();
        }
        var rows = jdbc.query("SELECT " + COLUMNS + " FROM agent_session WHERE agent_class = 'BUSINESS_AGENT' "
                + "AND public_id = ANY(?)", SessionAttributions::row, (Object) publicIds.toArray(String[]::new));
        return compute(rows);
    }

    /** What {@code GET /api/v1/sessions/attribution} answers: counts by status, and the sessions asked for. */
    public record AttributionListing(Map<String, Integer> counts, int total, String agent, String status,
                          List<SessionAttribution> sessions) {
    }

    /**
     * Every business agent's session, newest first, optionally of one agent and one status; the counts are of every
     * status, for the agent asked about. For a person holding {@code edrak.validate}.
     */
    @Transactional(readOnly = true)
    public AttributionListing list(String agent, String status, CallerIdentity caller) {
        requirePerson(caller, "Reading whose testimony the business agents' sessions are");
        var wanted = status == null || status.isBlank() ? null : status.strip().toUpperCase(Locale.ROOT);
        if (wanted != null && !SessionAttribution.STATUSES.contains(wanted)) {
            throw new RefusedException("ATTRIBUTION_STATE_UNKNOWN", 400, "state is TEST, EXPERT or UNATTRIBUTED, "
                    + "not " + status + ".", "Send one of TEST, EXPERT, UNATTRIBUTED, or none.", "state");
        }
        var who = agent == null || agent.isBlank() ? null : agent.strip();
        var rows = who == null
                ? jdbc.query("SELECT " + COLUMNS + " FROM agent_session WHERE agent_class = 'BUSINESS_AGENT' "
                + "ORDER BY opened_at DESC", SessionAttributions::row)
                : jdbc.query("SELECT " + COLUMNS + " FROM agent_session WHERE agent_class = 'BUSINESS_AGENT' "
                + "AND agent_id = ? ORDER BY opened_at DESC", SessionAttributions::row, who);
        var computed = compute(rows);
        var counts = new LinkedHashMap<String, Integer>();
        SessionAttribution.STATUSES.forEach(s -> counts.put(s, 0));
        var out = new ArrayList<SessionAttribution>();
        for (var r : rows) {
            var a = computed.get(r.publicId());
            counts.merge(a.status(), 1, Integer::sum);
            if (wanted == null || wanted.equals(a.status())) {
                out.add(a);
            }
        }
        return new AttributionListing(counts, rows.size(), who, wanted, out);
    }

    /** The attributions of these rows, keyed by session, in their order. */
    private Map<String, SessionAttribution> compute(List<Row> rows) {
        if (rows.isEmpty()) {
            return Map.of();
        }
        var open = rows.stream().filter(r -> r.testRunAt() == null).map(Row::publicId).toList();
        var speakers = speakers(open);
        var candidates = new LinkedHashSet<String>();
        for (var r : rows) {
            if (r.testRunAt() != null) {
                continue;
            }
            add(candidates, r.personSub());
            add(candidates, r.declaredExpert());
            if (PrincipalType.HUMAN.name().equals(r.actingForType())) {
                add(candidates, r.actingForId());
            }
            if (vouched(r.principalSource())) {
                add(candidates, r.owningPrincipal());
            }
            speakers.getOrDefault(r.publicId(), List.of()).forEach(s -> add(candidates, s));
        }
        var known = known(candidates);
        var expertAreas = expertAreas(known.keySet());
        var out = new LinkedHashMap<String, SessionAttribution>();
        for (var r : rows) {
            out.put(r.publicId(), attribution(r, speakers.getOrDefault(r.publicId(), List.of()), known, expertAreas));
        }
        return out;
    }

    private static void add(Collection<String> to, String s) {
        if (s != null && !s.isBlank()) {
            to.add(s.strip());
        }
    }

    private static SessionAttribution attribution(Row r, List<String> speakers, Map<String, String> known,
                                                  Map<String, List<String>> expertAreas) {
        if (r.testRunAt() != null) {
            var by = r.testRunBy() != null ? r.testRunBy() : "TEST".equals(r.kind()) ? r.attributedBy() : null;
            return new SessionAttribution(r.publicId(), r.agentId(), r.state(), SessionAttribution.TEST,
                    SessionAttribution.SOURCE_TEST_FLAG, null, null, false, List.of(), r.areas(), by, r.testRunAt(),
                    r.testRunReason(), r.recordedAt());
        }
        String sub = null;
        String source = null;
        String by = null;
        Instant at = null;
        String reason = null;
        if ("EXPERT".equals(r.kind()) && r.personSub() != null) {
            sub = r.personSub();
            source = SessionAttribution.SOURCE_PERSON;
            by = r.attributedBy();
            at = r.attributedAt();
            reason = r.attributionReason();
        } else if (r.declaredExpert() != null && known.containsKey(r.declaredExpert())) {
            sub = r.declaredExpert();
            source = SessionAttribution.SOURCE_DECLARED;
            at = r.openedAt();
        } else if (PrincipalType.HUMAN.name().equals(r.actingForType()) && r.actingForId() != null
                && known.containsKey(r.actingForId().strip())) {
            sub = r.actingForId().strip();
            source = SessionAttribution.SOURCE_ACTING_FOR;
            at = r.openedAt();
        } else if (vouched(r.principalSource()) && r.owningPrincipal() != null
                && known.containsKey(r.owningPrincipal().strip())) {
            sub = r.owningPrincipal().strip();
            source = SessionAttribution.SOURCE_ACTING_FOR;
            at = r.openedAt();
        } else {
            for (var s : speakers) {
                if (known.containsKey(s)) {
                    sub = s;
                    source = SessionAttribution.SOURCE_SPEAKER;
                    break;
                }
            }
        }
        if (sub == null) {
            return new SessionAttribution(r.publicId(), r.agentId(), r.state(), SessionAttribution.UNATTRIBUTED, null,
                    null, null, false, List.of(), r.areas(), null, null, null, r.recordedAt());
        }
        var name = SessionAttribution.SOURCE_PERSON.equals(source) && r.personName() != null
                ? r.personName() : known.get(sub);
        var areasOf = expertAreas.getOrDefault(sub, List.of());
        var inSession = r.areas().stream().filter(areasOf::contains).toList();
        return new SessionAttribution(r.publicId(), r.agentId(), r.state(), SessionAttribution.EXPERT, source, sub,
                name, !inSession.isEmpty(), inSession, r.areas(), by, at, reason, r.recordedAt());
    }

    /** Each session's linked speakers of HUMAN turns, most turns first; pseudonyms are nobody. */
    private Map<String, List<String>> speakers(List<String> publicIds) {
        var out = new HashMap<String, List<String>>();
        if (publicIds.isEmpty()) {
            return out;
        }
        jdbc.query("""
                SELECT s.public_id, t.speaker_principal_ref, count(*) AS n
                FROM agent_session_turn t JOIN agent_session s ON s.id = t.session_id
                WHERE s.public_id = ANY(?) AND t.role = 'HUMAN' AND t.speaker_principal_ref IS NOT NULL
                  AND t.speaker_principal_ref NOT LIKE 'whatsapp:%'
                GROUP BY s.public_id, t.speaker_principal_ref
                ORDER BY s.public_id, n DESC, t.speaker_principal_ref""", rs -> {
            out.computeIfAbsent(rs.getString(1), k -> new ArrayList<>()).add(rs.getString(2));
        }, (Object) publicIds.toArray(String[]::new));
        return out;
    }

    /**
     * Of these subjects, the people EdrakQi knows, each with a name where it knows one. A person is known as
     * {@code KnownContestPeers} knows one (a console account, or someone who acted on the record as a HUMAN), or as
     * a live named area expert, or by a channel handle they linked to their account.
     */
    Map<String, String> known(Collection<String> subjects) {
        var out = new LinkedHashMap<String, String>();
        var wanted = subjects.stream().filter(Objects::nonNull).map(String::strip).filter(s -> !s.isEmpty())
                .filter(s -> !s.startsWith(PSEUDONYM)).distinct().toArray(String[]::new);
        if (wanted.length == 0) {
            return out;
        }
        jdbc.query("""
                SELECT x.sub,
                       coalesce((SELECT a.person_name FROM area_expert a
                                 WHERE a.person_sub = x.sub AND a.person_name IS NOT NULL
                                 ORDER BY a.named_at DESC LIMIT 1),
                                (SELECT l.person_name FROM person_channel_link l
                                 WHERE l.person_sub = x.sub AND l.person_name IS NOT NULL
                                 ORDER BY l.linked_at DESC LIMIT 1),
                                (SELECT c.display_name FROM console_account c WHERE c.username = x.sub)) AS name
                FROM unnest(cast(? AS varchar[])) AS x(sub)
                WHERE EXISTS (SELECT 1 FROM console_account c WHERE c.username = x.sub)
                   OR EXISTS (SELECT 1 FROM area_expert a WHERE a.person_sub = x.sub AND a.removed_at IS NULL)
                   OR EXISTS (SELECT 1 FROM person_channel_link l WHERE l.person_sub = x.sub AND l.revoked_at IS NULL)
                   OR EXISTS (SELECT 1 FROM audit_event e WHERE e.actor = x.sub AND e.actor_type = 'HUMAN')""",
                rs -> {
                    out.put(rs.getString(1), rs.getString(2));
                }, (Object) wanted);
        return out;
    }

    /** The areas each person is a live named expert of. */
    private Map<String, List<String>> expertAreas(Collection<String> persons) {
        var out = new HashMap<String, List<String>>();
        if (persons.isEmpty()) {
            return out;
        }
        jdbc.query("SELECT person_sub, domain_code FROM area_expert WHERE removed_at IS NULL AND person_sub = ANY(?) "
                        + "ORDER BY named_at", rs -> {
                    out.computeIfAbsent(rs.getString(1), k -> new ArrayList<>()).add(rs.getString(2));
                }, (Object) persons.toArray(String[]::new));
        return out;
    }

    // ── at open ───────────────────────────────────────────────────────────

    /**
     * The expert a business agent names at open: {@code sessionContext.expert_speaker = {channel, userId}}, the
     * handle a person linked to their account (ADR-049 amendment 2). Their subject when it is linked; null
     * otherwise (not a business agent, nothing sent, channels off, an unlinked handle). The handle is never kept.
     */
    public String declaredExpert(AgentIdentityEnvelope envelope, Map<String, Object> context, CallerIdentity caller) {
        if (envelope == null || envelope.agentClass() != AgentClass.BUSINESS_AGENT || context == null
                || !(context.get(EXPERT_SPEAKER) instanceof Map<?, ?> handle)) {
            return null;
        }
        var registry = links.getIfAvailable();
        if (registry == null) {
            return null;
        }
        var channel = handle.get("channel") == null ? null : String.valueOf(handle.get("channel"));
        var userId = handle.get("userId") == null ? null : String.valueOf(handle.get("userId"));
        return registry.speaker(caller, channel, userId).filter(PersonChannelLinks.Speaker::linked)
                .map(PersonChannelLinks.Speaker::principalRef).orElse(null);
    }

    /** The session context without the expert's handle: the identifier goes no further than the open. */
    public static Map<String, Object> withoutExpertHandle(Map<String, Object> context) {
        if (context == null || !context.containsKey(EXPERT_SPEAKER)) {
            return context;
        }
        var out = new LinkedHashMap<>(context);
        out.remove(EXPERT_SPEAKER);
        return out;
    }

    /**
     * With the switch on, refuses a business agent's session that is neither a test run nor names a known expert;
     * nothing else is ever refused here. Audited {@code SESSION_REFUSED} with the code.
     */
    public void requireAtOpen(AgentSession session, String declared, CallerIdentity caller) {
        if (!requireAttribution || session.getAgentClass() != AgentClass.BUSINESS_AGENT || session.isTestRun()
                || declared != null) {
            return;
        }
        var principals = new ArrayList<String>();
        if (session.getActingForType() == PrincipalType.HUMAN) {
            add(principals, session.getActingForId());
        }
        if (vouched(session.getPrincipalSource())) {
            add(principals, session.getOwningPrincipal());
        }
        if (!known(principals).isEmpty()) {
            return;
        }
        var reason = "This EdrakQi records whose testimony a business agent's session is, and requires it "
                + "(edrak.session.business-agent.require-attribution): the session is neither an integration test nor "
                + "names its expert (ADR-097).";
        var remedy = "Name the expert at open: sessionContext.expert_speaker = {\"channel\": \"WHATSAPP\", "
                + "\"userId\": <your identifier of the person>} for a person who linked that handle "
                + "(edrak.link_channel); or open an integration test on EdrakDev with a purpose beginning "
                + "\"[integration test]\".";
        audit.recordDenied(caller, ACTION_REFUSED, OBJECT, null, null, null, Map.of("code", CODE_REQUIRED,
                "reason", reason, "agentId", String.valueOf(session.getAgentId())));
        throw new RefusedException(CODE_REQUIRED, 403, reason, remedy, "sessionContext.expert_speaker");
    }

    /**
     * After the session is saved: keeps the declared expert, and records the session once if it is nobody's
     * attributed testimony. Runs in the open's own transaction.
     */
    public void opened(AgentSession session, String declared, CallerIdentity caller) {
        if (session.getAgentClass() != AgentClass.BUSINESS_AGENT) {
            return;
        }
        sessions.flush();
        if (declared != null) {
            jdbc.update("UPDATE agent_session SET declared_expert_sub = ? WHERE id = ?", declared, session.getId());
        }
        record(session.getPublicId(), "OPEN", caller);
    }

    // ── at the first proposal ─────────────────────────────────────────────

    /**
     * A proposal made in a business agent's session that was not recorded yet (one opened before this, or attributed
     * since and then not): recorded once if it is nobody's attributed testimony. Never fails the proposal.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onRecorded(OutboxEventRecorded event) {
        if (event.originSession() == null || !event.eventType().name().endsWith("_PROPOSED")) {
            return;
        }
        try {
            var pending = jdbc.queryForList("SELECT 1 FROM agent_session WHERE public_id = ? AND agent_class = "
                    + "'BUSINESS_AGENT' AND test_run_at IS NULL AND unattributed_recorded_at IS NULL "
                    + "AND attribution_kind IS NULL", Integer.class, event.originSession());
            if (!pending.isEmpty()) {
                record(event.originSession(), "FIRST_PROPOSAL:" + event.eventType().name(),
                        CallerIdentity.system("edrakqi"));
            }
        } catch (RuntimeException failed) {
            log.warn("Could not record whether {} is attributed: {}", event.originSession(), failed.getMessage());
        }
    }

    /** Records the session as unattributed, once; true when this call recorded it. */
    @Transactional
    public boolean record(String publicId, String at, CallerIdentity caller) {
        var a = of(publicId);
        if (a == null || !a.unattributed() || a.recordedUnattributedAt() != null) {
            return false;
        }
        var now = clock.instant();
        var updated = jdbc.update("UPDATE agent_session SET unattributed_recorded_at = ? WHERE public_id = ? "
                + "AND unattributed_recorded_at IS NULL", Timestamp.from(now), publicId);
        if (updated != 1) {
            return false;
        }
        var id = jdbc.queryForObject("SELECT id FROM agent_session WHERE public_id = ?", UUID.class, publicId);
        audit.recordAllowed(caller, ACTION_UNATTRIBUTED, OBJECT, id, publicId, null, Map.of("at", at,
                "agentId", String.valueOf(a.agentId()), "areas", a.areas(),
                "said", "Testimony not attributed: neither an integration test nor a named expert (ADR-097)."));
        return true;
    }

    // ── a person attributes ───────────────────────────────────────────────

    /**
     * What attributing answers: the session's attribution now, and for TEST what withdrawing its proposals under
     * ADR-082 would do ({@code POST /api/v1/sessions/{id}/test-run}), offered and not run.
     */
    public record SessionAttributed(SessionAttribution attribution, TestRunWithdrawal.Outcome withdrawalOffer,
                             String withdrawalPath) {
    }

    /**
     * A person says whose testimony the session is. TEST: the ADR-082 mark (closed unsealed if it is open; nothing it
     * proposed is withdrawn). EXPERT: a person EdrakQi knows, named by their subject as an area expert is.
     */
    @Transactional
    public SessionAttributed attribute(String sessionId, String kind, String personSub, String personName, String reason,
                                CallerIdentity caller) {
        var id = sessionId == null ? "" : sessionId.strip().toUpperCase(Locale.ROOT);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("kind", String.valueOf(kind));
        if (caller == null || caller.isAgent() || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            var s = sessions.findByPublicId(id).orElse(null);
            audit.recordDenied(caller, ACTION_ATTRIBUTED, OBJECT, s == null ? null : s.getId(), id, null, detail);
            throw new NotAuthorizedException("Saying whose testimony a conversation is is a person's act, by a person "
                    + "holding edrak.validate; an agent never attributes a session, its own included (ADR-097).");
        }
        var session = sessions.findByPublicId(id).orElseThrow(() -> new SessionNotFoundException(id));
        if (session.getAgentClass() != AgentClass.BUSINESS_AGENT) {
            throw new RefusedException("NOT_A_BUSINESS_AGENT_SESSION", 422, id + " is a " + session.getAgentClass()
                    + " session; only a business agent's session is attributed.", "Attribute a business agent's "
                    + "session (Nawaar's).", "sessionId");
        }
        var k = kind == null ? "" : kind.strip().toUpperCase(Locale.ROOT);
        if (!SessionAttribution.TEST.equals(k) && !SessionAttribution.EXPERT.equals(k)) {
            throw new RefusedException("ATTRIBUTION_KIND_REQUIRED", 422, "kind is TEST or EXPERT.",
                    "Send kind TEST for an integration test, EXPERT with personSub for a person.", "kind");
        }
        var why = reason == null ? "" : reason.strip();
        if (why.isEmpty()) {
            throw new RefusedException("ATTRIBUTION_REASON_REQUIRED", 422, "Say why; the reason is kept on the "
                    + "session and in the audit.", "Send reason.", "reason");
        }
        var now = clock.instant();
        var before = of(id);
        detail.put("reason", why);
        detail.put("before", before == null ? "NONE" : before.status());
        if (SessionAttribution.TEST.equals(k)) {
            sessionService.getObject().markTestRun(id, why, caller);
            sessions.flush();
            jdbc.update("UPDATE agent_session SET attribution_kind = 'TEST', attributed_person_sub = NULL, "
                    + "attributed_person_name = NULL, attributed_by = ?, attributed_at = ?, attribution_reason = ? "
                    + "WHERE id = ?", caller.subject(), Timestamp.from(now), why, session.getId());
            audit.recordAllowed(caller, ACTION_ATTRIBUTED, OBJECT, session.getId(), id, null, detail);
            var withdrawal = testRuns.getIfAvailable();
            return new SessionAttributed(of(id), withdrawal == null ? null : withdrawal.preview(id, caller),
                    "/api/v1/sessions/" + id + "/test-run");
        }
        if (session.isTestRun()) {
            throw new RefusedException("SESSION_IS_TEST_RUN", 409, id + " is marked an integration test (ADR-082), "
                    + "and that mark is not undone.", "Leave it a test run.", "kind");
        }
        var sub = personSub == null ? "" : personSub.strip();
        if (sub.isEmpty()) {
            throw new RefusedException("EXPERT_PERSON_REQUIRED", 422, "Name the person: their sign-in subject.",
                    "Send personSub.", "personSub");
        }
        var known = known(List.of(sub));
        if (!known.containsKey(sub)) {
            throw new RefusedException("PERSON_UNKNOWN", 422, sub + " is not a person EdrakQi knows: no console "
                    + "account, area-expert naming, linked channel or act of theirs on the record.",
                    "Name a person who has signed in to EdrakQi, or name them an area expert first.", "personSub");
        }
        var name = personName == null || personName.isBlank() ? known.get(sub) : personName.strip();
        jdbc.update("UPDATE agent_session SET attribution_kind = 'EXPERT', attributed_person_sub = ?, "
                + "attributed_person_name = ?, attributed_by = ?, attributed_at = ?, attribution_reason = ? "
                + "WHERE id = ?", sub, name, caller.subject(), Timestamp.from(now), why, session.getId());
        detail.put("person", sub);
        if (before != null && before.personSub() != null && !before.personSub().equals(sub)) {
            detail.put("previousPerson", before.personSub());
        }
        audit.recordAllowed(caller, ACTION_ATTRIBUTED, OBJECT, session.getId(), id, null, detail);
        return new SessionAttributed(of(id), null, null);
    }

    private static void requirePerson(CallerIdentity caller, String what) {
        if (caller == null || caller.isAgent() || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            throw new NotAuthorizedException(what + " is for a person holding edrak.validate (ADR-097).");
        }
    }
}
