package com.isc.edrak.review;

import com.isc.edrak.common.PublicIds;
import com.isc.edrak.experience.ExperienceNotFoundException;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.provenance.CitationService;
import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.AgentSessionRepository;
import com.isc.edrak.session.AgentSessionTurn;
import com.isc.edrak.session.AgentSessionTurnRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Did the live build relieve the pain? (ADR-089, V131.) Per pain the experience was built to remove, an outcome:
 * RELIEVED, PARTLY or NOT_RELIEVED, with the people's own words and who said them (their part, never a person key).
 *
 * <p>An agent proposes it, from its own sessions, quoting the people verbatim from a person's turn (as a take-up
 * quotes the customer); a person with authority over the experience's areas confirms or rejects it. Only a LIVE build
 * has an outcome, and only for a confirmed pain the experience is related to (a confirmed edge, or the pain it was
 * composed from). A confirmed outcome is the pain's record of what relieved it ({@link #forPain}) and is queued for
 * Helix as EXPERIENCE_OUTCOME ({@link Confirmed}).
 */
@Service
public class BuildOutcomeService {

    public static final String PREFIX = "BOC";
    public static final String OBJECT = "BUILD_OUTCOME";
    public static final String ACTION_PROPOSED = "BUILD_OUTCOME_PROPOSED";
    public static final String ACTION_CONFIRMED = "BUILD_OUTCOME_CONFIRMED";
    public static final String ACTION_REJECTED = "BUILD_OUTCOME_REJECTED";
    public static final Set<String> RELIEF = Set.of("RELIEVED", "PARTLY", "NOT_RELIEVED");

    /** One of the people's words: the session it was said in, and the words as said. */
    public record Quote(String session, String turnRef, String text) {
    }

    /**
     * @param quotes      the people's words with the sessions they were said in; empty, and {@code wordsWithheld}
     *                    true, for a reader who may not hear them (see {@link #forBuild(String, CallerIdentity)})
     */
    public record Row(String ref, String build, String experience, long experienceVersion, String pain, String relief,
                      List<Map<String, Object>> quotes, String saidBy, String state, String proposedBy,
                      String proposedAt, String decidedBy, String decidedAt, String decisionReason,
                      boolean wordsWithheld) {

        public Row(String ref, String build, String experience, long experienceVersion, String pain, String relief,
                   List<Map<String, Object>> quotes, String saidBy, String state, String proposedBy,
                   String proposedAt, String decidedBy, String decidedAt, String decisionReason) {
            this(ref, build, experience, experienceVersion, pain, relief, quotes, saidBy, state, proposedBy,
                    proposedAt, decidedBy, decidedAt, decisionReason, false);
        }

        /** The same outcome without the people's words or the sessions they were said in. */
        Row withoutWords() {
            return new Row(ref, build, experience, experienceVersion, pain, relief, List.of(), saidBy, state,
                    proposedBy, proposedAt, decidedBy, decidedAt, decisionReason, true);
        }
    }

    /** A person confirmed an outcome; heard after the commit by the Helix feedback queue. */
    public record Confirmed(String ref) {
    }

    private static final TypeReference<List<Map<String, Object>>> QUOTES = new TypeReference<>() {
    };

    private final BuildRequestStore builds;
    private final BuildDeliveryService delivery;
    private final AuthorityService authority;
    private final AuditService audit;
    private final AgentSessionRepository sessions;
    private final AgentSessionTurnRepository turns;
    private final ApplicationEventPublisher events;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Clock clock;

    public BuildOutcomeService(BuildRequestStore builds, BuildDeliveryService delivery, AuthorityService authority,
                               AuditService audit, AgentSessionRepository sessions, AgentSessionTurnRepository turns,
                               ApplicationEventPublisher events, JdbcTemplate jdbc, ObjectMapper json, Clock clock) {
        this.builds = builds;
        this.delivery = delivery;
        this.authority = authority;
        this.audit = audit;
        this.sessions = sessions;
        this.turns = turns;
        this.events = events;
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
    }

    /** An agent proposes, from its own sessions, whether the live build relieved one pain. */
    @Transactional
    public Row propose(String buildRef, String painRef, String relief, List<Quote> quotes, String saidBy,
                       CallerIdentity caller) {
        if (!caller.isAgent() || caller.agentId() == null || !caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            audit.recordDenied(caller, ACTION_PROPOSED, OBJECT, null, buildRef, null, Map.of("reason", "not an agent with propose"));
            throw new RefusedException("PROPOSED_BY_AN_AGENT", 403, "An outcome is proposed by the agent that heard the "
                    + "people, from its own sessions; a person confirms it.", "Propose it with edrak.propose_build_outcome.");
        }
        var build = builds.find(BuildDeliveryService.normalised(buildRef))
                .orElseThrow(() -> new ExperienceNotFoundException(buildRef));
        if (!BuildRequestStore.LIVE.equals(build.state())) {
            throw new RefusedException("BUILD_NOT_LIVE", 409, build.publicId() + " is " + build.state() + "; whether it "
                    + "relieved the pain is asked of a build a person accepted into service (LIVE).",
                    "A person at ISC marks the delivered build LIVE first.");
        }
        var level = relief == null ? "" : relief.strip().toUpperCase(Locale.ROOT);
        if (!RELIEF.contains(level)) {
            throw new RefusedException("RELIEF_INVALID", 422, "Relief is RELIEVED, PARTLY or NOT_RELIEVED.",
                    "Say what the people said: relieved, partly, or not.");
        }
        if (saidBy == null || saidBy.isBlank() || saidBy.strip().length() > 160) {
            throw new RefusedException("SAID_BY_REQUIRED", 422, "Say who said it by their part (e.g. \"the merchant\", "
                    + "\"a branch officer\"), at most 160 characters; never their name or number.", "Send saidBy.");
        }
        var pain = (painRef == null ? "" : painRef.strip().toUpperCase(Locale.ROOT));
        var painIds = jdbc.queryForList("""
                SELECT p.id FROM pain p WHERE p.public_id = ?
                  AND EXISTS (SELECT 1 FROM pain_version pv WHERE pv.pain_id = p.id AND pv.state = 'CONFIRMED')
                  AND (EXISTS (SELECT 1 FROM pain_relationship r JOIN experience e ON e.id = r.experience_id
                               WHERE r.pain_id = p.id AND e.public_id = ? AND r.state = 'CONFIRMED')
                       OR EXISTS (SELECT 1 FROM experience_version v JOIN experience e ON e.id = v.experience_id
                                  WHERE e.public_id = ? AND v.version = ?
                                    AND (p.public_id = ANY(v.record_refs) OR p.public_id = ANY(v.knowledge_refs))))
                """, UUID.class, pain, build.experiencePublicId(), build.experiencePublicId(), build.experienceVersion());
        if (painIds.isEmpty()) {
            throw new RefusedException("PAIN_NOT_OF_THIS_EXPERIENCE", 422, (pain.isEmpty() ? "No pain" : pain)
                    + " is not a confirmed pain " + build.experiencePublicId() + " v" + build.experienceVersion()
                    + " is related to or was composed from.", "Name a confirmed PAIN- the experience was built to remove.");
        }
        var checked = peoplesWords(quotes, caller);
        var waiting = jdbc.queryForList("SELECT public_id FROM build_outcome WHERE build_request = ? AND pain_public_id = ? "
                + "AND state = 'PROPOSED'", String.class, build.publicId(), pain);
        if (!waiting.isEmpty()) {
            throw new RefusedException("OUTCOME_WAITING", 409, waiting.getFirst() + " on " + pain + " waits for a person.",
                    "A person decides it before another is proposed.");
        }
        var n = jdbc.queryForObject("SELECT nextval('build_outcome_public_id_seq')", Long.class);
        var ref = PublicIds.format(PREFIX, n);
        var now = clock.instant();
        // ux_build_outcome_waiting holds one PROPOSED outcome per build and pain. A proposal racing this one is
        // answered as the check above answers it, and the surrounding transaction is not poisoned.
        var inserted = jdbc.update("""
                INSERT INTO build_outcome (id, public_id, build_request, experience_public_id, experience_version, pain_id,
                    pain_public_id, relief, quotes, said_by, state, proposed_by, proposed_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, 'PROPOSED', ?, ?)
                ON CONFLICT (build_request, pain_public_id) WHERE state = 'PROPOSED' DO NOTHING""",
                UUID.randomUUID(), ref, build.publicId(), build.experiencePublicId(), build.experienceVersion(),
                painIds.getFirst(), pain, level, json.writeValueAsString(checked), saidBy.strip(), caller.agentId(),
                Timestamp.from(now));
        if (inserted == 0) {
            var raced = jdbc.queryForList("SELECT public_id FROM build_outcome WHERE build_request = ? "
                    + "AND pain_public_id = ? AND state = 'PROPOSED'", String.class, build.publicId(), pain);
            throw new RefusedException("OUTCOME_WAITING", 409, (raced.isEmpty() ? "Another outcome" : raced.getFirst())
                    + " on " + pain + " waits for a person.", "A person decides it before another is proposed.");
        }
        audit.recordAllowed(caller, ACTION_PROPOSED, OBJECT, null, ref, null, Map.of("build", build.publicId(),
                "pain", pain, "relief", level, "quotes", checked.size()));
        return require(ref);
    }

    /** A person with authority over the experience's areas confirms the outcome. */
    @Transactional
    public Row confirm(String ref, String reason, CallerIdentity caller) {
        var row = decidable(ref, caller, ACTION_CONFIRMED);
        decide(row, "CONFIRMED", reason, caller, ACTION_CONFIRMED);
        events.publishEvent(new Confirmed(row.ref()));
        return require(row.ref());
    }

    /** A person with authority over the experience's areas rejects the outcome, with the reason. */
    @Transactional
    public Row reject(String ref, String reason, CallerIdentity caller) {
        var row = decidable(ref, caller, ACTION_REJECTED);
        if (reason == null || reason.isBlank()) {
            throw new RefusedException("REASON_REQUIRED", 422, "A rejected outcome keeps its reason.", "Say why.");
        }
        decide(row, "REJECTED", reason, caller, ACTION_REJECTED);
        return require(row.ref());
    }

    @Transactional(readOnly = true)
    public List<Row> forBuild(String buildRef) {
        return rows("SELECT * FROM build_outcome WHERE build_request = ? ORDER BY proposed_at",
                BuildDeliveryService.normalised(buildRef));
    }

    /**
     * The build's outcomes as {@code caller} may read them (the caller already reads the build). The people's words
     * and the sessions they were said in go only to a person who may decide the outcome, the builder the build was
     * addressed to, and the agent that proposed it; anyone else reads the outcome without them.
     */
    @Transactional(readOnly = true)
    public List<Row> forBuild(String buildRef, CallerIdentity caller) {
        var build = builds.find(BuildDeliveryService.normalised(buildRef)).orElse(null);
        if (build == null || !delivery.mayRead(build, caller)) {
            return List.of();
        }
        var hears = delivery.mayDecide(build, caller) || BuildDeliveryService.isTheBuilder(build, caller);
        return forBuild(buildRef).stream().map(r -> hears || proposedBy(r, caller) ? r : r.withoutWords()).toList();
    }

    /** The pain's record of what relieved it: the confirmed outcomes, newest first. */
    @Transactional(readOnly = true)
    public List<Row> forPain(String painRef) {
        return rows("SELECT * FROM build_outcome WHERE pain_public_id = ? AND state = 'CONFIRMED' ORDER BY decided_at DESC",
                painRef == null ? "" : painRef.strip().toUpperCase(Locale.ROOT));
    }

    /**
     * The pain's record as {@code caller} may read it: only outcomes of builds whose classification the caller's
     * clearance covers, and the people's words only as {@link #forBuild(String, CallerIdentity)} gives them.
     */
    @Transactional(readOnly = true)
    public List<Row> forPain(String painRef, CallerIdentity caller) {
        var out = new ArrayList<Row>();
        var seen = new java.util.HashMap<String, BuildRequestStore.Row>();
        for (var r : forPain(painRef)) {
            var build = seen.computeIfAbsent(r.build(), b -> builds.find(b).orElse(null));
            if (build == null || !delivery.mayRead(build, caller)) {
                continue;
            }
            var hears = delivery.mayDecide(build, caller) || BuildDeliveryService.isTheBuilder(build, caller)
                    || proposedBy(r, caller);
            out.add(hears ? r : r.withoutWords());
        }
        return out;
    }

    private static boolean proposedBy(Row r, CallerIdentity caller) {
        return caller.isAgent() && caller.agentId() != null && caller.agentId().equalsIgnoreCase(r.proposedBy());
    }

    /** What waits for a person: proposed outcomes, oldest first. */
    @Transactional(readOnly = true)
    public List<Row> waiting() {
        return rows("SELECT * FROM build_outcome WHERE state = 'PROPOSED' ORDER BY proposed_at");
    }

    public Row require(String ref) {
        return rows("SELECT * FROM build_outcome WHERE public_id = ?", BuildDeliveryService.normalised(ref)).stream()
                .findFirst().orElseThrow(() -> new ExperienceNotFoundException(ref));
    }

    private Row decidable(String ref, CallerIdentity caller, String action) {
        var row = rows("SELECT * FROM build_outcome WHERE public_id = ? FOR UPDATE", BuildDeliveryService.normalised(ref))
                .stream().findFirst().orElseThrow(() -> new ExperienceNotFoundException(ref));
        var build = builds.find(row.build()).orElseThrow();
        var areas = delivery.areasOf(build);
        if (caller.actorType() != ActorType.HUMAN || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)
                || !authority.canValidate(caller, areas)) {
            audit.recordDenied(caller, action, OBJECT, null, row.ref(), null,
                    Map.of("reason", caller.actorType() != ActorType.HUMAN ? "not a person" : "no authority over " + areas));
            throw new NotAuthorizedException("Whether a build relieved a pain is decided by a person with authority over "
                    + String.join(", ", areas) + "; an agent only proposes it.");
        }
        if (!"PROPOSED".equals(row.state())) {
            throw new RefusedException("ALREADY_DECIDED", 409, row.ref() + " is " + row.state() + ".",
                    "Propose a new outcome if the people now say something else.");
        }
        return row;
    }

    private void decide(Row row, String state, String reason, CallerIdentity caller, String action) {
        var why = reason == null || reason.isBlank() ? null : reason.strip();
        jdbc.update("UPDATE build_outcome SET state = ?, decided_by = ?, decided_at = ?, decision_reason = ? WHERE public_id = ?",
                state, caller.subject(), Timestamp.from(clock.instant()), why, row.ref());
        var detail = new LinkedHashMap<String, Object>();
        detail.put("build", row.build());
        detail.put("pain", row.pain());
        detail.put("relief", row.relief());
        if (why != null) {
            detail.put("reason", why);
        }
        audit.recordAllowed(caller, action, OBJECT, null, row.ref(), null, detail);
    }

    /** The people's words, each found verbatim in a person's turn of one of the caller's own sessions. */
    private List<Map<String, Object>> peoplesWords(List<Quote> quotes, CallerIdentity caller) {
        if (quotes == null || quotes.isEmpty()) {
            throw new RefusedException("PEOPLES_WORDS_REQUIRED", 422, "An outcome rests on the people's own words.",
                    "Quote what they said, with the session it was said in.");
        }
        var out = new ArrayList<Map<String, Object>>();
        for (var q : quotes) {
            if (q == null || q.session() == null || q.session().isBlank() || q.text() == null || q.text().isBlank()) {
                throw new RefusedException("QUOTE_INVALID", 422, "Each quote names its session and its words.",
                        "Send {session, text}, and turnRef when you have it.");
            }
            var session = sessions.findByPublicId(q.session().strip()).orElse(null);
            if (session == null || session.getAgentId() == null || !session.getAgentId().equalsIgnoreCase(caller.agentId())) {
                throw new RefusedException("QUOTE_NOT_FROM_YOUR_SESSIONS", 422, q.session() + " is not one of your "
                        + "sessions.", "Quote from the session you held with them.");
            }
            var needle = CitationService.normalise(q.text());
            var turnRef = q.turnRef() == null || q.turnRef().isBlank() ? null : q.turnRef().strip();
            var found = turns.findBySessionIdOrderBySequenceAsc(session.getId()).stream()
                    .filter(AgentSessionTurn::isStatement)
                    .filter(t -> turnRef == null || turnRef.equals(t.getTurnRef()))
                    .anyMatch(t -> CitationService.normalise(t.getText()).contains(needle));
            if (!found || needle.split(" ").length < 3) {
                throw new RefusedException("QUOTE_NOT_THEIRS", 422, "The words are not found, word for word, in a "
                        + "person's turn of " + q.session() + " (at least three words).", "Quote them exactly as they spoke.");
            }
            var one = new LinkedHashMap<String, Object>();
            one.put("session", session.getPublicId());
            one.put("turnRef", turnRef == null ? "" : turnRef);
            one.put("text", q.text().strip());
            out.add(one);
        }
        return out;
    }

    private List<Row> rows(String sql, Object... args) {
        return jdbc.query(sql, this::row, args);
    }

    private Row row(ResultSet rs, int n) throws SQLException {
        var decided = rs.getTimestamp("decided_at");
        return new Row(rs.getString("public_id"), rs.getString("build_request"), rs.getString("experience_public_id"),
                rs.getLong("experience_version"), rs.getString("pain_public_id"), rs.getString("relief"),
                json.readValue(rs.getString("quotes"), QUOTES), rs.getString("said_by"), rs.getString("state"),
                rs.getString("proposed_by"), rs.getTimestamp("proposed_at").toInstant().toString(),
                rs.getString("decided_by"), decided == null ? null : decided.toInstant().toString(),
                rs.getString("decision_reason"));
    }
}
