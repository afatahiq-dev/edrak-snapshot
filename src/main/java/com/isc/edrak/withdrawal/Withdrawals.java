package com.isc.edrak.withdrawal;

import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.provenance.CitationService;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.AgentSessionRepository;
import com.isc.edrak.session.AgentSessionTurn;
import com.isc.edrak.session.AgentSessionTurnRepository;
import com.isc.edrak.session.SpokenWords;
import com.isc.edrak.session.governance.ReviewDispositionRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The rule that an agent withdraws only what the person took back (ADR-081,
 * decisions 1, 2, 3 and 6), in one place, for the six registers that write
 * WITHDRAWN. Each register locks its object, finds the version, and asks
 * {@link #require} before it changes anything; then it writes the state, the
 * validation record, the audit row and the outbox event as its rejection does,
 * and {@link #record} keeps the why in {@code proposal_withdrawal} (V125).
 *
 * <p>The refusals, each a {@link RefusedException} with its code and field,
 * so an agent can branch on them (they reach MCP clients as JSON):
 * <table>
 *   <caption>What refuses a withdrawal</caption>
 *   <tr><td>{@code NOT_YOUR_PROPOSAL}</td><td>the caller is not an agent, the session is not its own, another
 *       credential proposed the version, or it was proposed in another session (or in none)</td></tr>
 *   <tr><td>{@code ALREADY_DECIDED}</td><td>the version is not PROPOSED, or a person deferred it: what a person
 *       decided is changed only by a person</td></tr>
 *   <tr><td>{@code REASON_REQUIRED}</td><td>no reason was given</td></tr>
 *   <tr><td>{@code NO_PERSONS_WORD}</td><td>no quote, or a quote not found word for word (three words at least)
 *       in a person's turn of that session synced after the version was proposed</td></tr>
 *   <tr><td>{@code ASK_A_PERSON}</td><td>the object was already withdrawn or superseded three times in this
 *       session; it is put on What needs you with the session's quotes ({@link WithdrawalAsks})</td></tr>
 * </table>
 *
 * <p>Who proposed is the version's own {@code proposed_by} (the credential's
 * subject); where it was proposed is the session its {@code <KIND>_PROPOSED}
 * event carries ({@link com.isc.edrak.session.OriginSession}, ruling R-C), the
 * one record every kind keeps alike, else the session the version records
 * itself. A version proposed outside any conversation was taken back in none,
 * and is refused.
 */
@Component
public class Withdrawals {

    /** Withdrawals and supersessions of one object in one session; the next is refused ASK_A_PERSON. */
    public static final int LIMIT_PER_SESSION = 3;

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /**
     * What an agent asked: the session it speaks from, why, and the person's words. Or, with {@code testRun}, what a
     * validator asked: the output of a test run withdrawn with it (ADR-082), quoting nobody.
     */
    public record Request(String sessionId, String reason, List<String> sourceQuotes, boolean testRun) {
        public Request {
            sourceQuotes = sourceQuotes == null ? List.of() : List.copyOf(sourceQuotes);
        }

        public Request(String sessionId, String reason, List<String> sourceQuotes) {
            this(sessionId, reason, sourceQuotes, false);
        }

        /** A validator withdrawing what the test run {@code sessionId} proposed (ADR-082). */
        public static Request testRun(String sessionId, String reason) {
            return new Request(sessionId, reason, List.of(), true);
        }
    }

    /**
     * The version as the rule reads it.
     *
     * @param aggregateId     the identity's id: the outbox aggregate the PROPOSED event was recorded against
     * @param recordedSession the session the version records itself, if it does ({@code origin_ref}, {@code session_ref})
     * @param title           what the What-needs-you line calls it, if it comes to that
     */
    public record Proposal(ProposalKind kind, String ref, long version, UUID aggregateId, LifecycleState state,
                           String proposedBy, Instant proposedAt, String recordedSession, String title,
                           List<String> domainCodes, Classification classification) {
    }

    /**
     * What passed the rule: the person's word, ready to be recorded with the withdrawal. For a test run's output
     * (ADR-082), no quote, and {@code testRunBy} the validator who withdrew it.
     */
    public record PersonsWord(String sessionId, String agentId, String reason, List<Withdrawal.Quote> quotes,
                              String testRunBy) {

        public PersonsWord(String sessionId, String agentId, String reason, List<Withdrawal.Quote> quotes) {
            this(sessionId, agentId, reason, quotes, null);
        }

        /** The audit detail every register writes alike. */
        public Map<String, Object> detail(Long supersededBy, boolean retired) {
            var detail = new LinkedHashMap<String, Object>();
            detail.put("reason", reason);
            detail.put("sessionId", sessionId);
            detail.put("agentId", agentId);
            detail.put("quotes", quotes.stream().map(q -> Map.of("turnRef", String.valueOf(q.turnRef()),
                    "text", q.text())).toList());
            if (supersededBy != null) {
                detail.put("supersededBy", supersededBy);
            }
            if (retired) {
                detail.put("retired", true);
            }
            if (testRunBy != null) {
                detail.put("testRun", true);
            }
            return detail;
        }
    }

    private final AgentSessionRepository sessions;
    private final AgentSessionTurnRepository turns;
    private final ReviewDispositionRepository dispositions;
    private final WithdrawalAsks asks;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    public Withdrawals(AgentSessionRepository sessions, AgentSessionTurnRepository turns,
                       ReviewDispositionRepository dispositions, WithdrawalAsks asks, JdbcTemplate jdbc, Clock clock) {
        this.sessions = sessions;
        this.turns = turns;
        this.dispositions = dispositions;
        this.asks = asks;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /**
     * The person's word for withdrawing {@code p}, or the refusal that says
     * why not. Writes nothing, except the What-needs-you item a fourth
     * withdrawal leaves (in its own transaction, so the refusal keeps it).
     */
    public PersonsWord require(Proposal p, Request r, CallerIdentity caller) {
        if (r.testRun()) {
            return requireTestRun(p, r, caller);
        }
        var what = p.ref() + " version " + p.version();
        if (!caller.isAgent()) {
            throw notYours("Only the agent that proposed " + what + " withdraws it; a person decides it instead "
                    + "(confirm or reject).", "Confirm or reject it on the review page.", "ref");
        }
        if (r.sessionId() == null || r.sessionId().isBlank()) {
            throw new RefusedException("SESSION_REQUIRED", 422, "A proposal is withdrawn from the session it was "
                    + "proposed in, on the person's words there: send the sessionId edrak.relationship_open gave you.",
                    "Send sessionId.", "sessionId");
        }
        var sessionId = r.sessionId().strip().toUpperCase(java.util.Locale.ROOT);
        var session = sessions.findByPublicId(sessionId).orElse(null);
        if (session == null || session.getAgentId() == null || caller.agentId() == null
                || !session.getAgentId().equalsIgnoreCase(caller.agentId())) {
            throw notYours(sessionId + " is not one of your sessions.", "Withdraw from the session you proposed "
                    + p.ref() + " in.", "sessionId");
        }
        if (p.proposedBy() == null || !p.proposedBy().equals(caller.subject())) {
            throw notYours(what + " was proposed by another credential; only the agent that proposed a version "
                    + "withdraws it.", "Leave it to its own agent, or to the person deciding it.", "ref");
        }
        var proposedIn = proposedIn(p);
        if (proposedIn == null || !proposedIn.equalsIgnoreCase(sessionId)) {
            throw notYours(what + (proposedIn == null ? " was proposed outside any conversation"
                    : " was proposed in " + proposedIn + ", not " + sessionId) + "; it is withdrawn only from the "
                    + "session it was proposed in, where the person took it back.",
                    proposedIn == null ? "Leave it to the person deciding it." : "Withdraw it from " + proposedIn + ".",
                    "sessionId");
        }
        if (p.state() == LifecycleState.WITHDRAWN) {
            throw new RefusedException("ALREADY_DECIDED", 409, what + " is already WITHDRAWN.", "Withdraw or "
                    + "supersede the version still PROPOSED, if there is one.", "version");
        }
        if (p.state() != LifecycleState.PROPOSED) {
            throw alreadyDecided(what + " is " + p.state() + ", not PROPOSED.");
        }
        var deferred = dispositions.findFirstByPublicIdAndClearedAtIsNullOrderByDecidedAtDesc(p.ref())
                .filter(d -> d.getVersion() == null || d.getVersion() == p.version());
        if (deferred.isPresent()) {
            throw alreadyDecided(what + " was " + deferred.get().getStatus().toLowerCase(java.util.Locale.ROOT)
                    + " by " + deferred.get().getDecidedBy() + ".");
        }
        if (r.reason() == null || r.reason().isBlank()) {
            throw new RefusedException("REASON_REQUIRED", 422, "A withdrawal says why, in a sentence: what the "
                    + "person corrected, withdrew or disowned.", "Send reason.", "reason");
        }
        var quotes = personsWords(r.sourceQuotes(), session.getId(), p.proposedAt(), sessionId);
        var agentId = caller.agentId();
        var earlier = countIn(p.kind(), p.ref(), sessionId);
        if (earlier >= LIMIT_PER_SESSION) {
            asks.ask(p, sessionId, agentId, quotesIn(p.kind(), p.ref(), sessionId, quotes));
            throw new RefusedException("ASK_A_PERSON", 409, p.ref() + " was withdrawn or superseded " + earlier
                    + " times in " + sessionId + "; a point that keeps changing needs a person, not another wording. "
                    + "It waits on What needs you with the person's words from this session.",
                    "Leave " + what + " as it stands and tell the person a reviewer will settle it.", "ref");
        }
        return new PersonsWord(sessionId, agentId, r.reason().strip(), quotes);
    }

    /**
     * A test run's output, withdrawn with it by a validator (ADR-082): the
     * session is a test run, the version was proposed in it and is still
     * PROPOSED. Nobody's word is quoted, because nobody took it back; the
     * per-session limit is not an agent's here, so it does not apply.
     */
    private PersonsWord requireTestRun(Proposal p, Request r, CallerIdentity caller) {
        var what = p.ref() + " version " + p.version();
        if (caller.isAgent() || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            throw new RefusedException("NOT_A_VALIDATOR", 403, "Withdrawing a test run's output is a human "
                    + "validator's act (ADR-082).", "Ask a validator.", "sessionId");
        }
        var sessionId = r.sessionId() == null ? "" : r.sessionId().strip().toUpperCase(java.util.Locale.ROOT);
        var session = sessions.findByPublicId(sessionId).orElse(null);
        if (session == null || !session.isTestRun()) {
            throw new RefusedException("NOT_A_TEST_RUN", 409, sessionId + " is not marked as a test run; mark it "
                    + "first, with the reason.", "Withdraw it as a test run through its session.", "sessionId");
        }
        var proposedIn = proposedIn(p);
        if (proposedIn == null || !proposedIn.equalsIgnoreCase(sessionId)) {
            throw notYours(what + " was not proposed in " + sessionId + "; a test run withdraws only what it "
                    + "proposed.", "Leave it to the person deciding it.", "sessionId");
        }
        if (p.state() != LifecycleState.PROPOSED) {
            throw alreadyDecided(what + " is " + p.state() + ", not PROPOSED.");
        }
        if (r.reason() == null || r.reason().isBlank()) {
            throw new RefusedException("REASON_REQUIRED", 422, "A test run is withdrawn for a reason.",
                    "Send reason.", "reason");
        }
        return new PersonsWord(sessionId, session.getAgentId(), r.reason().strip(), List.of(), caller.subject());
    }

    /**
     * What a withdrawal left: the version, now WITHDRAWN, and why.
     *
     * @param retired whether the object was retired with it, nothing else of it standing
     */
    public record Withdrawn(String ref, long version, String state, boolean retired, Withdrawal withdrawal) {
    }

    /**
     * Keeps the why of a withdrawal; {@code supersededBy} is the version that
     * replaced it, for a correction. Returns what a reader of the version sees.
     */
    public Withdrawal record(Proposal p, PersonsWord word, Long supersededBy) {
        var now = clock.instant();
        jdbc.update("""
                        INSERT INTO proposal_withdrawal (id, kind, ref, version, session_public_id, agent_id, reason,
                                                         quotes, superseded_by_version, created_at, test_run_by)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?)
                        """, UUID.randomUUID(), p.kind().name(), p.ref(), p.version(), word.sessionId(),
                word.agentId(), word.reason(), json(word.quotes()), supersededBy, Timestamp.from(now),
                word.testRunBy());
        return new Withdrawal(word.agentId(), word.sessionId(), word.reason(), word.quotes(), now, supersededBy);
    }

    /** How many times the object was withdrawn or superseded in the session. */
    public int countIn(ProposalKind kind, String ref, String sessionId) {
        var n = jdbc.queryForObject("SELECT count(*) FROM proposal_withdrawal WHERE kind = ? AND ref = ? "
                + "AND session_public_id = ?", Integer.class, kind.name(), ref, sessionId);
        return n == null ? 0 : n;
    }

    /** The session the version was proposed in: its PROPOSED event's, else what the version records. */
    String proposedIn(Proposal p) {
        var found = jdbc.queryForList("""
                SELECT payload ->> 'originSession' FROM outbox_event
                WHERE aggregate_type = ? AND aggregate_id = ? AND event_type = ? AND aggregate_version = ?
                  AND payload ->> 'originSession' IS NOT NULL
                ORDER BY occurred_at LIMIT 1
                """, String.class, p.kind().aggregateType(), p.aggregateId(), p.kind().proposedEvent().name(),
                p.version());
        if (!found.isEmpty()) {
            return found.getFirst();
        }
        var recorded = p.recordedSession();
        return recorded != null && recorded.strip().toUpperCase(java.util.Locale.ROOT).startsWith("SES-")
                ? recorded.strip().toUpperCase(java.util.Locale.ROOT) : null;
    }

    /**
     * Every quote found, word for word, in a person's statement turn of the
     * session recorded after the proposal; each with the latest such turn.
     */
    private List<Withdrawal.Quote> personsWords(List<String> sourceQuotes, UUID sessionId, Instant proposedAt,
                                                String sessionRef) {
        var quotes = sourceQuotes.stream().filter(q -> q != null && !q.isBlank()).toList();
        if (quotes.isEmpty()) {
            throw noPersonsWord("A proposal is withdrawn only on the person's word: quote, verbatim, what they said "
                    + "when they corrected, withdrew or disowned it.");
        }
        var after = turns.findBySessionIdOrderBySequenceAsc(sessionId).stream()
                .filter(AgentSessionTurn::isStatement)
                .filter(t -> t.getText() != null && t.getRecordedAt() != null && t.getRecordedAt().isAfter(proposedAt))
                .toList();
        var out = new ArrayList<Withdrawal.Quote>();
        for (var q : quotes) {
            var needle = CitationService.normalise(q);
            AgentSessionTurn spoken = null;
            if (needle.split(" ").length >= SpokenWords.MINIMUM_WORDS) {
                for (var t : after) {
                    if (CitationService.normalise(t.getText()).contains(needle)) {
                        spoken = t;
                    }
                }
            }
            if (spoken == null) {
                throw noPersonsWord("«" + clip(q) + "» is not found, word for word, in a person's turn of " + sessionRef
                        + " synced after the version was proposed (at least three words). The person's words taking "
                        + "it back come after it.");
            }
            out.add(new Withdrawal.Quote(spoken.getTurnRef(), q.strip()));
        }
        return List.copyOf(out);
    }

    /** The session's earlier quotes on the object, then the refused call's: what a person reads before deciding. */
    private List<Withdrawal.Quote> quotesIn(ProposalKind kind, String ref, String sessionId,
                                            List<Withdrawal.Quote> latest) {
        var all = new ArrayList<Withdrawal.Quote>();
        for (var json : jdbc.queryForList("SELECT quotes::text FROM proposal_withdrawal WHERE kind = ? AND ref = ? "
                + "AND session_public_id = ? ORDER BY created_at", String.class, kind.name(), ref, sessionId)) {
            for (var q : JSON.readValue(json, Withdrawal.Quote[].class)) {
                all.add(q);
            }
        }
        all.addAll(latest);
        return all;
    }

    static String json(List<Withdrawal.Quote> quotes) {
        return JSON.writeValueAsString(quotes);
    }

    private static RefusedException notYours(String reason, String remedy, String field) {
        return new RefusedException("NOT_YOUR_PROPOSAL", 403, reason, remedy, field);
    }

    private static RefusedException alreadyDecided(String reason) {
        return new RefusedException("ALREADY_DECIDED", 409, reason + " What a person decided is changed only by a "
                + "person.", "Leave it; if the person now says otherwise, propose what they say now.", "version");
    }

    private static RefusedException noPersonsWord(String reason) {
        return new RefusedException("NO_PERSONS_WORD", 422, reason, "Sync the turn the person took it back in, "
                + "then quote them exactly; never paraphrase or translate. An agent never withdraws on its own "
                + "judgement.", "sourceQuotes");
    }

    private static String clip(String s) {
        return s.length() <= 80 ? s : s.substring(0, 80) + "…";
    }
}
