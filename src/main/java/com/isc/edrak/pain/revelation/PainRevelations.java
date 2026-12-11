package com.isc.edrak.pain.revelation;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.isc.edrak.common.Classification;
import com.isc.edrak.episode.Episode;
import com.isc.edrak.episode.EpisodeStatus;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.outbox.EventType;
import com.isc.edrak.outbox.OutboxRecorder;
import com.isc.edrak.persona.PersonaService;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.AgentSessionRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * ADR-106 stage 2: the agents reveal pains; EdrakQi keeps, recalls and relates them. The owner, 25 November 2026:
 * <i>"EdrakQi should delegate labeeb and nawaar to reveal pains in a broken experiences, not to get the conversation
 * and reveal it itself"</i>, and <i>"Labeeb reports the experience failed the customer"</i>.
 *
 * <p>When an agent records a run that FAILED or was ABANDONED ({@code edrak.record_episode}), EdrakQi opens a pain
 * revelation request ({@code PRR-}) addressed to that agent: the experience and version, the step it stopped at, what
 * went wrong in the agent's words, whom it failed (a persona code only, owner Q2), and the pains already related to
 * that experience so a known pain is reaffirmed rather than revealed twice. The agent answers with
 * {@code edrak.propose_pain}, naming the request and carrying the person's words as evidence; the request is then
 * ANSWERED. Unanswered, it lapses after {@code edrak.pain.revelation.lapses-after} (14 days); nothing is retried into
 * the customer's conversation. The pain is never routed to Nawaar (owner, Q1).
 */
@Service
public class PainRevelations {

    public static final String OBJECT = "PAIN_REVELATION_REQUEST";
    public static final String ACTION_REQUESTED = "PAIN_REVELATION_REQUESTED";
    public static final String ACTION_ANSWERED = "PAIN_REVELATION_ANSWERED";
    public static final String ACTION_LAPSED = "PAIN_REVELATION_LAPSED";
    public static final String ACTION_READ = "PAIN_REVELATIONS_READ";
    public static final String AGGREGATE = "PAIN_REVELATION";
    public static final String INTERVENTION_TYPE = "PAIN_REVELATION_REQUEST";
    public static final int MAX_WHAT_WENT_WRONG = 2000;
    public static final int MAX_LIMIT = 200;
    public static final String OCCASION_NO_PAIN = "NO_PAIN";
    public static final String ACTION_SETTLED = "PAIN_REVELATION_SETTLED";
    static final int KNOWN_PAINS = 20;

    /** A pain already related to the experience: reaffirm it, never reveal it twice. */
    public record KnownPain(String pain, long version, String state, String statement, String relation) {
    }

    /** One quote of the person, as the agent holds it. */
    public record Quote(String quote, String turnRef, String saidAt, String turnSha256) {
    }

    /** A request, as it is read. */
    public record Request(String ref, String state, String experience, long experienceVersion,
                          @JsonProperty(required = false) String terminalStep,
                          @JsonProperty(required = false) String failedFor,
                          @JsonProperty(required = false) String whatWentWrong, String episode, String agentId,
                          @JsonProperty(required = false) String agentClass,
                          @JsonProperty(required = false) String sessionId, String classification,
                          String requestedAt, String lapsesAt,
                          @JsonProperty(required = false) String answeredAt,
                          @JsonProperty(required = false) String answeredPain,
                          @JsonProperty(required = false) Long answeredVersion,
                          @JsonProperty(required = false) String lapsedAt,
                          @JsonProperty(required = false) List<KnownPain> knownPains,
                          @JsonProperty(required = false) List<Quote> evidence,
                          // FAILED_RUN (ADR-106), or NO_PAIN: an experience held until its pain is found (11 Dec 2026).
                          @JsonProperty(required = false) String occasion) {

        Request withKnownPains(List<KnownPain> known) {
            return new Request(ref, state, experience, experienceVersion, terminalStep, failedFor, whatWentWrong,
                    episode, agentId, agentClass, sessionId, classification, requestedAt, lapsesAt, answeredAt,
                    answeredPain, answeredVersion, lapsedAt, known, evidence, occasion);
        }

        Request withEvidence(List<Quote> quotes) {
            return new Request(ref, state, experience, experienceVersion, terminalStep, failedFor, whatWentWrong,
                    episode, agentId, agentClass, sessionId, classification, requestedAt, lapsesAt, answeredAt,
                    answeredPain, answeredVersion, lapsedAt, knownPains, quotes, occasion);
        }

        /** An ask about an experience recorded with no pain, rather than about a failed run. */
        public boolean noPain() {
            return OCCASION_NO_PAIN.equals(occasion);
        }
    }

    /** What the agent is told when it reports a failed run: the request, and what to do with it. */
    public record Opened(String ref, String state, List<KnownPain> knownPains, String next) {
    }

    /** A request the answering intake holds, locked. */
    public record Answerable(UUID id, String ref, UUID experienceId, String experienceRef, long experienceVersion,
                             String failedFor, String agentClass, String sessionId, Classification classification) {
    }

    /** Published after the request is committed: the session it names is told (ADR-106 §3). */
    public record Requested(String ref, String sessionId) {
    }

    private final JdbcTemplate jdbc;
    private final PersonaService personas;
    private final AgentSessionRepository sessions;
    private final AuditService audit;
    private final OutboxRecorder outbox;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final Duration lapsesAfter;

    /** The episode is saved by JPA in the same transaction; it is written before the request that refers to it. */
    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entities;

    public PainRevelations(JdbcTemplate jdbc, PersonaService personas, AgentSessionRepository sessions,
                           AuditService audit, OutboxRecorder outbox, ApplicationEventPublisher events, Clock clock,
                           @Value("${edrak.pain.revelation.lapses-after:P14D}") Duration lapsesAfter) {
        this.jdbc = jdbc;
        this.personas = personas;
        this.sessions = sessions;
        this.audit = audit;
        this.outbox = outbox;
        this.events = events;
        this.clock = clock;
        this.lapsesAfter = lapsesAfter;
    }

    /** Whether a run that ended so opens a request. */
    public static boolean failedTheCustomer(EpisodeStatus status) {
        return status == EpisodeStatus.FAILED || status == EpisodeStatus.ABANDONED;
    }

    /**
     * Opens the request for a failed run an agent reported, in the episode's transaction; or returns the one already
     * open for it (a retried report). A person or system recording a run opens none.
     *
     * @return null when the run did not fail, or no agent reported it
     */
    @Transactional
    public Opened open(Episode episode, String experienceRef, String failedFor, String whatWentWrong,
                       String sessionId, CallerIdentity caller) {
        if (episode == null || !failedTheCustomer(episode.getStatus()) || caller == null || !caller.isAgent()
                || caller.agentId() == null || caller.agentId().isBlank()) {
            if (failedFor != null && !failedFor.isBlank() || whatWentWrong != null && !whatWentWrong.isBlank()) {
                if (episode != null && !failedTheCustomer(episode.getStatus())) {
                    throw new IllegalArgumentException("failedFor and whatWentWrong describe a run that FAILED or "
                            + "was ABANDONED; this one " + episode.getStatus() + ".");
                }
            }
            return null;
        }
        if (entities != null) {
            entities.flush();
        }
        var existing = jdbc.query("select public_id from pain_revelation_request where episode_id = ?",
                (rs, n) -> rs.getString(1), episode.getId());
        if (!existing.isEmpty()) {
            var request = find(existing.getFirst()).orElseThrow();
            var known = knownPains(episode.getExperienceId(), caller);
            return new Opened(request.ref(), request.state(), known, next(request.ref(), request.state(), known));
        }
        var persona = failedFor == null || failedFor.isBlank() ? null : failedFor.strip();
        if (persona != null) {
            var unknown = personas.unknownCodes(List.of(persona));
            if (!unknown.isEmpty()) {
                throw new RefusedException("FAILED_FOR_NOT_A_PERSONA", 422, ("failedFor names whom the experience "
                        + "failed as a governed persona code, and %s names none. Never send anything that identifies "
                        + "the customer (ADR-106, owner Q2).").formatted(unknown), "Send a code GET /api/v1/personas "
                        + "lists, or leave failedFor out.", "failedFor");
            }
        }
        var wrong = whatWentWrong == null || whatWentWrong.isBlank() ? null : whatWentWrong.strip();
        if (wrong != null && wrong.length() > MAX_WHAT_WENT_WRONG) {
            throw new IllegalArgumentException("whatWentWrong is one or two sentences, at most " + MAX_WHAT_WENT_WRONG
                    + " characters; " + wrong.length() + " were sent.");
        }
        String session = null;
        String agentClass = null;
        if (sessionId != null && !sessionId.isBlank()) {
            var held = sessions.findByPublicId(sessionId.strip()).orElse(null);
            if (held == null || held.getAgentId() == null || !held.getAgentId().equalsIgnoreCase(caller.agentId())) {
                throw new RefusedException("SESSION_NOT_YOURS", 422, sessionId.strip() + " is not one of your "
                        + "sessions.", "Name a session edrak.relationship_open gave you, or leave sessionId out.",
                        "sessionId");
            }
            session = held.getPublicId();
            agentClass = held.getAgentClass().name();
        } else {
            agentClass = jdbc.query("select agent_class from agent_session where agent_id = ? order by opened_at "
                            + "desc limit 1", (rs, n) -> rs.getString(1), caller.agentId()).stream().findFirst()
                    .orElse(null);
        }
        var experience = experienceRef;
        if (experience == null) {
            experience = jdbc.queryForObject("select public_id from experience where id = ?", String.class,
                    episode.getExperienceId());
        }
        var now = clock.instant();
        var id = UUID.randomUUID();
        var n = jdbc.queryForObject("select nextval('pain_revelation_request_seq')", Long.class);
        var ref = "PRR-%08d".formatted(n);
        jdbc.update("""
                        insert into pain_revelation_request (id, public_id, episode_id, experience_id, experience_ref,
                            experience_version, terminal_step, failed_for, what_went_wrong, agent_id, agent_class,
                            session_public_id, classification, state, requested_at, lapses_at)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'OPEN', ?, ?)""",
                id, ref, episode.getId(), episode.getExperienceId(), experience, episode.getExperienceVersion(),
                episode.getTerminalStep(), persona, wrong, caller.agentId(), agentClass, session,
                episode.getClassification().name(), Timestamp.from(now), Timestamp.from(now.plus(lapsesAfter)));
        var detail = new LinkedHashMap<String, Object>();
        detail.put("episode", episode.getPublicId());
        detail.put("experience", experience);
        detail.put("experienceVersion", episode.getExperienceVersion());
        detail.put("status", episode.getStatus().name());
        if (persona != null) {
            detail.put("failedFor", persona);
        }
        if (session != null) {
            detail.put("session", session);
        }
        audit.recordAllowed(caller, ACTION_REQUESTED, OBJECT, id, ref, null, detail);
        events.publishEvent(new Requested(ref, session));
        var known = knownPains(episode.getExperienceId(), caller);
        return new Opened(ref, "OPEN", known, next(ref, "OPEN", known));
    }

    private String next(String ref, String state, List<KnownPain> known) {
        if (!"OPEN".equals(state)) {
            return ref + " is " + state + ": nothing more is asked for this run.";
        }
        var text = new StringBuilder(("EdrakQi asks you to reveal the pain behind this failure (%s): ask the person, "
                + "in your own conversation, what went wrong for them, and bring it with edrak.propose_pain, "
                + "answersRequest=%s, their words as the statement and in evidence (each quote with your turnRef and "
                + "the sha256 of the whole turn as you hold it). EdrakQi does not need your transcript. Unanswered, "
                + "the request lapses in %d days.").formatted(ref, ref, lapsesAfter.toDays()));
        if (!known.isEmpty()) {
            text.append(" Pains already met in this experience are listed in knownPains: when the person's pain is "
                    + "one of them, reaffirm it (edrak.reaffirm_pain) rather than reveal it again.");
        }
        return text.toString();
    }

    /** The pains already related to the experience, readable by the caller, CONFIRMED first. */
    public List<KnownPain> knownPains(UUID experienceId, CallerIdentity caller) {
        var readable = readable(caller);
        if (experienceId == null || readable.length == 0) {
            return List.of();
        }
        return jdbc.query("""
                        select p.public_id, v.version, v.state, v.statement, r.relation_type
                        from pain_relationship r
                        join pain p on p.id = r.pain_id
                        join lateral (select x.version, x.state, x.statement, x.classification from pain_version x
                                      where x.pain_id = p.id and x.state in ('CONFIRMED', 'PROPOSED')
                                      order by (x.state = 'CONFIRMED') desc, x.version desc limit 1) v on true
                        where r.experience_id = ? and r.state in ('PROPOSED', 'CONFIRMED')
                          and p.archived_at is null and p.merged_into is null and v.classification = any(?)
                        order by (v.state = 'CONFIRMED') desc, p.public_id
                        limit ?""",
                (rs, n) -> new KnownPain(rs.getString(1), rs.getLong(2), rs.getString(3), rs.getString(4),
                        rs.getString(5)), experienceId, readable, KNOWN_PAINS);
    }

    /**
     * The request an answer names, locked for the answering transaction: open, addressed to this agent, not lapsed.
     * Refused with its code otherwise.
     */
    @Transactional
    public Answerable requireAnswerable(String ref, CallerIdentity caller) {
        if (ref == null || ref.isBlank()) {
            throw new RefusedException("REQUEST_REQUIRED", 422, "answersRequest names the PRR- request you answer.",
                    "Send answersRequest.", "answersRequest");
        }
        var key = ref.strip().toUpperCase(Locale.ROOT);
        var rows = jdbc.query("""
                        select id, public_id, experience_id, experience_ref, experience_version, failed_for,
                               agent_class, session_public_id, classification, state, agent_id, lapses_at
                        from pain_revelation_request where public_id = ? for update""",
                (rs, n) -> new Object[]{new Answerable(rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getObject(3, UUID.class), rs.getString(4), rs.getLong(5), rs.getString(6),
                        rs.getString(7), rs.getString(8), Classification.valueOf(rs.getString(9))),
                        rs.getString(10), rs.getString(11), rs.getTimestamp(12).toInstant()}, key);
        if (rows.isEmpty() || caller.agentId() == null
                || !String.valueOf(rows.getFirst()[2]).equalsIgnoreCase(caller.agentId())) {
            throw new RefusedException("REQUEST_NOT_YOURS", 422, key + " is not a request addressed to you.",
                    "Answer a PRR- request EdrakQi gave you (from edrak.record_episode, or raised in your session).",
                    "answersRequest");
        }
        var row = rows.getFirst();
        var state = (String) row[1];
        if ("OPEN".equals(state) && !((Instant) row[3]).isAfter(clock.instant())) {
            state = "LAPSED";
        }
        if (!"OPEN".equals(state)) {
            throw new RefusedException("REQUEST_NOT_OPEN", 409, key + " is " + state + ": it was answered already, "
                    + "or lapsed unanswered.", "Bring the pain without answersRequest from a session, or report the "
                    + "run again if it failed again.", "answersRequest");
        }
        return (Answerable) row[0];
    }

    /**
     * The request is answered by this pain version, with the evidence it carried; the graph is told. In the
     * intake's transaction: an intake that rolls back leaves the request open.
     */
    @Transactional
    public void answered(Answerable request, String painRef, long version, List<Quote> evidence,
                         CallerIdentity caller) {
        var now = clock.instant();
        jdbc.update("""
                        update pain_revelation_request set state = 'ANSWERED', answered_at = ?, answered_pain_ref = ?,
                            answered_version = ? where id = ? and state = 'OPEN'""",
                Timestamp.from(now), painRef, version, request.id());
        var ordinal = 0;
        for (var q : evidence) {
            jdbc.update("""
                            insert into pain_revelation_evidence (id, request_id, pain_ref, pain_version, ordinal, quote,
                                turn_ref, said_at, turn_sha256, recorded_at)
                            values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                    UUID.randomUUID(), request.id(), painRef, version, ordinal++, q.quote().strip(),
                    q.turnRef().strip(), q.saidAt() == null || q.saidAt().isBlank() ? null
                            : Timestamp.from(Instant.parse(q.saidAt().strip())),
                    q.turnSha256().strip(), Timestamp.from(now));
        }
        audit.recordAllowed(caller, ACTION_ANSWERED, OBJECT, request.id(), request.ref(), null,
                Map.of("pain", painRef, "version", version, "quotes", evidence.size()));
        outbox.record(EventType.PAIN_REVEALED, AGGREGATE, request.id(), request.ref(), null,
                Map.of("pain", painRef, "version", version, "experience", request.experienceRef()));
    }

    /**
     * Checks the evidence an answer carries: at least one quote, each with its turn reference and the sha256 of the
     * whole turn; the statement is found in one of them.
     */
    public static List<Quote> requireEvidence(String statement, List<Quote> evidence) {
        if (evidence == null || evidence.isEmpty()) {
            throw new RefusedException("EVIDENCE_REQUIRED", 422, "A pain revealed for a request carries the person's "
                    + "words as evidence: EdrakQi holds no transcript to find them in.", "Send evidence: [{quote, "
                    + "turnRef, saidAt, turnSha256}].", "evidence");
        }
        var out = requireQuotes(evidence);
        var said = norm(statement);
        if (out.stream().noneMatch(q -> norm(q.quote()).contains(said))) {
            throw new RefusedException("STATEMENT_NOT_IN_EVIDENCE", 422, "The statement is the person's own words, "
                    + "and is found in none of the quotes sent as evidence.", "Send the statement as one of the "
                    + "person's quotes, or quote the turn it was said in.", "statement");
        }
        return out;
    }

    /**
     * The quotes an answer carries, each with the person's words, the agent's turn reference and the sha256 of the
     * whole turn; at least one. Also the evidence of a kernel request's answer (ADR-107 B).
     */
    public static List<Quote> requireQuotes(List<Quote> evidence) {
        if (evidence == null || evidence.isEmpty()) {
            throw new RefusedException("EVIDENCE_REQUIRED", 422, "An answer to a request carries the person's "
                    + "words as evidence: EdrakQi holds no transcript to find them in.", "Send evidence: [{quote, "
                    + "turnRef, saidAt, turnSha256}].", "evidence");
        }
        var out = new ArrayList<Quote>();
        for (var q : evidence) {
            if (q == null || q.quote() == null || q.quote().isBlank() || q.turnRef() == null || q.turnRef().isBlank()) {
                throw new RefusedException("EVIDENCE_INCOMPLETE", 422, "Every quote carries the person's words and "
                        + "your own turnRef of the turn they were said in.", "Send quote and turnRef on each.",
                        "evidence");
            }
            if (q.turnSha256() == null || !q.turnSha256().strip().matches("[0-9a-f]{64}")) {
                throw new RefusedException("EVIDENCE_FINGERPRINT", 422, "turnSha256 of " + q.turnRef().strip()
                        + " is the sha256 of the whole turn as you hold it, 64 lower-case hex characters: an audit "
                        + "asks you for the turn and checks it.", "Send turnSha256.", "evidence");
            }
            if (q.saidAt() != null && !q.saidAt().isBlank()) {
                try {
                    Instant.parse(q.saidAt().strip());
                } catch (RuntimeException unparsed) {
                    throw new IllegalArgumentException("saidAt of " + q.turnRef().strip() + " is an ISO-8601 instant.");
                }
            }
            out.add(q);
        }
        return List.copyOf(out);
    }

    private static String norm(String s) {
        return s == null ? "" : s.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    /**
     * Asks an agent, in one of its sessions, to find the pain of an experience recorded with none (the owner's rule
     * and its follow-up, 11 December 2026). Answered as any request is, with edrak.propose_pain and answersRequest;
     * the answer places the pain in the experience, which lifts its hold. One open ask per experience per agent.
     *
     * @return the request's reference, or null when one is already open for this experience and agent
     */
    @Transactional
    public String openForHeld(UUID experienceId, String experienceRef, long experienceVersion, String classification,
                              String agentId, String agentClass, String sessionId) {
        var open = jdbc.queryForObject("select count(*) from pain_revelation_request where experience_id = ?"
                + " and agent_id = ? and occasion = 'NO_PAIN' and state = 'OPEN'", Long.class, experienceId, agentId);
        if (open != null && open > 0) {
            return null;
        }
        var now = clock.instant();
        var id = UUID.randomUUID();
        var n = jdbc.queryForObject("select nextval('pain_revelation_request_seq')", Long.class);
        var ref = "PRR-%08d".formatted(n);
        jdbc.update("""
                        insert into pain_revelation_request (id, public_id, episode_id, experience_id, experience_ref,
                            experience_version, agent_id, agent_class, session_public_id, classification, state,
                            requested_at, lapses_at, occasion)
                        values (?, ?, null, ?, ?, ?, ?, ?, ?, ?, 'OPEN', ?, ?, 'NO_PAIN')""",
                id, ref, experienceId, experienceRef, experienceVersion, agentId, agentClass, sessionId, classification,
                Timestamp.from(now), Timestamp.from(now.plus(lapsesAfter)));
        var detail = new LinkedHashMap<String, Object>();
        detail.put("occasion", OCCASION_NO_PAIN);
        detail.put("experience", experienceRef);
        detail.put("experienceVersion", experienceVersion);
        detail.put("agent", agentId);
        if (sessionId != null) {
            detail.put("session", sessionId);
        }
        audit.recordAllowed(CallerIdentity.system("edrakqi"), ACTION_REQUESTED, OBJECT, id, ref, null, detail);
        events.publishEvent(new Requested(ref, sessionId));
        return ref;
    }

    /**
     * Open asks about an experience whose pain is now on the record are SETTLED: another agent answered, or a person
     * placed one. @return how many
     */
    @Transactional
    public int settleFound() {
        var now = clock.instant();
        var settled = jdbc.query("""
                        update pain_revelation_request r set state = 'SETTLED', settled_at = ?
                        where r.occasion = 'NO_PAIN' and r.state = 'OPEN'
                          and exists (select 1 from pain_relationship x where x.experience_id = r.experience_id
                                      and x.state in ('PROPOSED', 'CONFIRMED'))
                        returning id, public_id""",
                (rs, i) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2)}, Timestamp.from(now));
        var system = CallerIdentity.system("edrakqi");
        for (var row : settled) {
            audit.recordAllowed(system, ACTION_SETTLED, OBJECT, (UUID) row[0], (String) row[1], null,
                    Map.of("why", "the experience's pain is on the record"));
        }
        return settled.size();
    }

    /** Requests past their time are LAPSED. @return how many */
    @Transactional
    public int lapse() {
        var now = clock.instant();
        var lapsed = jdbc.query("""
                        update pain_revelation_request set state = 'LAPSED', lapsed_at = ?
                        where state = 'OPEN' and lapses_at <= ? returning id, public_id""",
                (rs, n) -> new Object[]{rs.getObject(1, UUID.class), rs.getString(2)}, Timestamp.from(now),
                Timestamp.from(now));
        var system = CallerIdentity.system("edrakqi");
        for (var row : lapsed) {
            audit.recordAllowed(system, ACTION_LAPSED, OBJECT, (UUID) row[0], (String) row[1], null,
                    Map.of("after", lapsesAfter.toString()));
        }
        return lapsed.size();
    }

    // ── reading ──────────────────────────────────────────────────────────

    /** One request with its evidence, or empty. Not audited: the listing that names it is. */
    public Optional<Request> find(String ref) {
        if (ref == null || ref.isBlank()) {
            return Optional.empty();
        }
        var rows = jdbc.query(SELECT + " where r.public_id = ?", PainRevelations::request,
                ref.strip().toUpperCase(Locale.ROOT));
        return rows.stream().findFirst();
    }

    /** One request as a reader may read it, with its known pains and its evidence. */
    public Optional<Request> read(String ref, CallerIdentity caller) {
        var found = find(ref).filter(r -> caller.mayRead(Classification.valueOf(r.classification())));
        found.ifPresent(r -> audit.recordRead(caller, ACTION_READ, OBJECT, null, r.ref(), null, Map.of("of", "one")));
        return found.map(r -> {
            var experienceId = jdbc.queryForObject("select experience_id from pain_revelation_request where public_id = ?",
                    UUID.class, r.ref());
            var evidence = jdbc.query("""
                            select e.quote, e.turn_ref, e.said_at, e.turn_sha256 from pain_revelation_evidence e
                            join pain_revelation_request r on r.id = e.request_id
                            where r.public_id = ? order by e.ordinal""",
                    (rs, n) -> new Quote(rs.getString(1), rs.getString(2),
                            rs.getTimestamp(3) == null ? null : rs.getTimestamp(3).toInstant().toString(),
                            rs.getString(4)), r.ref());
            return r.withKnownPains(knownPains(experienceId, caller)).withEvidence(evidence);
        });
    }

    /** A page of requests, newest first. */
    public List<Request> list(String state, String agentId, int limit, long offset, CallerIdentity caller) {
        var where = where(state, agentId, caller);
        var args = new ArrayList<>(where.args());
        args.add(Math.max(1, Math.min(limit, MAX_LIMIT)));
        args.add(Math.max(0, offset));
        var out = jdbc.query(SELECT + where.sql() + " order by r.requested_at desc, r.public_id desc limit ? offset ?",
                PainRevelations::request, args.toArray());
        audit.recordRead(caller, ACTION_READ, OBJECT, null, null, null,
                Map.of("state", state == null ? "any" : state, "offset", offset, "returned", out.size()));
        return out;
    }

    /** How many requests the listing holds. */
    public long count(String state, String agentId, CallerIdentity caller) {
        var where = where(state, agentId, caller);
        var n = jdbc.queryForObject("select count(*) from pain_revelation_request r" + where.sql(), Long.class,
                where.args().toArray());
        return n == null ? 0 : n;
    }

    private record Where(String sql, List<Object> args) {
    }

    private static Where where(String state, String agentId, CallerIdentity caller) {
        var sql = new StringBuilder(" where r.classification = any(?)");
        var args = new ArrayList<Object>();
        args.add(readable(caller));
        if (state != null && !state.isBlank()) {
            var s = state.strip().toUpperCase(Locale.ROOT);
            if (!List.of("OPEN", "ANSWERED", "LAPSED").contains(s)) {
                throw new IllegalArgumentException("state is OPEN, ANSWERED or LAPSED, not " + state + ".");
            }
            sql.append(" and r.state = ?");
            args.add(s);
        }
        if (agentId != null && !agentId.isBlank()) {
            sql.append(" and lower(r.agent_id) = ?");
            args.add(agentId.strip().toLowerCase(Locale.ROOT));
        }
        return new Where(sql.toString(), args);
    }

    private static String[] readable(CallerIdentity caller) {
        return Arrays.stream(Classification.values()).filter(caller::mayRead).map(Enum::name).toArray(String[]::new);
    }

    private static final String SELECT = """
            select r.public_id, r.state, r.experience_ref, r.experience_version, r.terminal_step, r.failed_for,
                   r.what_went_wrong, e.public_id as episode, r.agent_id, r.agent_class, r.session_public_id,
                   r.classification, r.requested_at, r.lapses_at, r.answered_at, r.answered_pain_ref,
                   r.answered_version, r.lapsed_at, r.occasion
            from pain_revelation_request r left join episode e on e.id = r.episode_id""";

    private static Request request(ResultSet rs, int n) throws SQLException {
        return new Request(rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getString(5),
                rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9), rs.getString(10),
                rs.getString(11), rs.getString(12), instant(rs, 13), instant(rs, 14), instant(rs, 15),
                rs.getString(16), (Long) rs.getObject(17), instant(rs, 18), null, null, rs.getString(19));
    }

    private static String instant(ResultSet rs, int column) throws SQLException {
        var t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant().toString();
    }
}
