package com.isc.edrak.provenance;

import com.isc.edrak.accounts.ConsoleAccounts;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.AgentSessionService;
import com.isc.edrak.source.SourceFragmentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Judges the quotes nothing will ever bind (ADR-036 amendment 2).
 *
 * <p>A quote citation waits for the seal of the conversation it was spoken in.
 * Since 9 October a seal binds what its transcript holds and judges nothing
 * else ({@link CitationService#resolveQuotes}), for a good reason: a citation
 * carries no session key, so the seal cannot tell a quote from another
 * conversation from a quote nobody said. That left judgement to "an act that
 * says so", and the act was never built. Measured on production on 3 November
 * 2026: 3,239 quotes waiting, the oldest since 17 September, and not one ever
 * judged. About 985 sat in sessions nobody sealed and had for over a week —
 * 296 sessions were CLOSING, waiting for a person who never came, and a seal
 * is only ever a person's act; 967 were cited in six test-run sessions, which
 * are never sealed; 19 sat in sealed transcripts that do not hold them. Nothing
 * failed. Nothing ran.
 *
 * <p>This is that act. For each quote neither bound nor judged it reads the
 * conversations the quote could have come from — the sealed transcripts of its
 * identity whose window holds the moment it was cited (the seal's own
 * selector), and that identity's sessions open at that moment — and:
 * <ul>
 *   <li>if exactly one sealed transcript holds the words, binds them there, as
 *       that transcript's seal would have;</li>
 *   <li>otherwise, once the quote's conversations are all over, or it has
 *       waited longer than {@code edrak.provenance.judge-after}, records why it
 *       is still unresolved, as a code the record can count;</li>
 *   <li>otherwise leaves it waiting.</li>
 * </ul>
 *
 * <p>It never touches the object that cites the quote: no state, no
 * confirmation, no version. And a judgement is not a sentence. A later seal
 * that holds the words binds them and clears it, because the reason a seal
 * stopped judging — one conversation's silence is not every conversation's —
 * applies to this pass as much as to a seal.
 *
 * <p>Every write is a guarded single-row update ({@code where} the row is
 * still neither bound nor judged), so a seal running at the same moment wins
 * and a second run changes nothing: the pass is idempotent by construction.
 */
@Service
public class CitationJudge {

    private static final Logger log = LoggerFactory.getLogger(CitationJudge.class);

    public static final String ACTION_JUDGED = "CITATIONS_JUDGED";
    public static final String OBJECT_CITATIONS = "OBJECT_SOURCE_REF";
    /** Who the scheduled pass acts as on the record. */
    public static final String JUDGE = "edrakqi-citation-judge";

    /** A sealed transcript of the quote's window holds none of its words in order. */
    public static final String QUOTE_NOT_IN_TRANSCRIPT = "QUOTE_NOT_IN_TRANSCRIPT";
    /** A statement of the quote's window holds most of its words, but not as said: a paraphrase, not a quote. */
    public static final String PARAPHRASED = "PARAPHRASED";
    /** More than one sealed transcript of the window holds the words; binding either would be a guess. */
    public static final String QUOTE_IN_SEVERAL_TRANSCRIPTS = "QUOTE_IN_SEVERAL_TRANSCRIPTS";
    /** Its session was sealed, but the quote was cited after the sealed window closed (more than an hour after the last word). */
    public static final String CITED_OUTSIDE_SEALED_WINDOW = "CITED_OUTSIDE_SEALED_WINDOW";
    /** Its sessions were a test run or discarded as never testimony (ADR-082): nothing of them is ever sealed. */
    public static final String SESSION_WAS_NOT_TESTIMONY = "SESSION_WAS_NOT_TESTIMONY";
    /** Its sessions ended with nothing a seal could bind (ADR-067). */
    public static final String SESSION_HAS_NO_TRANSCRIPT = "SESSION_HAS_NO_TRANSCRIPT";
    /** No session or transcript of its identity was open when it was cited. */
    public static final String NO_SESSION_IN_WINDOW = "NO_SESSION_IN_WINDOW";
    /** The quote has no letters or digits at all, so no statement can hold it. */
    public static final String QUOTE_HAS_NO_WORDS = "QUOTE_HAS_NO_WORDS";
    /** Followed by the wait, e.g. {@code SESSION_NEVER_SEALED_AFTER_P7D}: a session that could be sealed never was. */
    public static final String SESSION_NEVER_SEALED_AFTER = "SESSION_NEVER_SEALED_AFTER_";

    /** At least this share of a quote's words in one statement reads as a paraphrase. */
    static final double PARAPHRASE_SHARE = 0.8;
    /** A paraphrase needs this many distinct words; fewer would call every short quote one. */
    static final int PARAPHRASE_MIN_WORDS = 3;

    /** What one pass did. */
    public record Judging(int examined, int resolved, int judged, int waiting, Map<String, Integer> judgedByReason,
                          String judgeAfter) {

        public Judging {
            judgedByReason = judgedByReason == null ? Map.of() : Map.copyOf(judgedByReason);
        }

        boolean changedAnything() {
            return resolved > 0 || judged > 0;
        }
    }

    private record Waiting(UUID id, String createdBy, Instant createdAt, String quote) {
    }

    private record Transcript(UUID artifactId, Instant from, Instant to) {
    }

    private record Session(boolean sealed, boolean sealable, boolean notTestimony, Instant from, Instant to) {
    }

    private record Statement(UUID fragmentId, String normalised, Set<String> words) {
    }

    private final JdbcTemplate jdbc;
    private final CitationService citations;
    private final SourceFragmentRepository fragments;
    private final AuditService audit;
    private final ProvenanceProperties properties;
    private final Clock clock;
    private final TransactionTemplate inTransaction;
    /** One pass at a time: the timer and an administrator's backfill must not interleave their reads. */
    private final AtomicBoolean running = new AtomicBoolean();

    public CitationJudge(JdbcTemplate jdbc, CitationService citations, SourceFragmentRepository fragments,
                         AuditService audit, ProvenanceProperties properties, Clock clock,
                         PlatformTransactionManager transactions) {
        this.inTransaction = new TransactionTemplate(transactions);
        this.jdbc = jdbc;
        this.citations = citations;
        this.fragments = fragments;
        this.audit = audit;
        this.properties = properties;
        this.clock = clock;
    }

    /**
     * The administrator's backfill: the same pass, over every waiting quote or
     * only those of {@code createdBy}, audited whatever it found. edrak.admin,
     * a person.
     */
    public Judging judgeAsAdministrator(CallerIdentity caller, String createdBy) {
        if (caller.isAgent() || !caller.hasScope(ConsoleAccounts.SCOPE_ADMIN)) {
            audit.recordDenied(caller, ACTION_JUDGED, OBJECT_CITATIONS, null, null, null,
                    Map.of("reason", "not an administrator"));
            throw new NotAuthorizedException("Judging the waiting citations is an administrator's act: a person "
                    + "holding " + ConsoleAccounts.SCOPE_ADMIN + ".");
        }
        var judging = run(createdBy == null || createdBy.isBlank() ? null : createdBy.strip());
        record(caller, judging, createdBy);
        return judging;
    }

    /** The timer's pass ({@link ScheduledCitationJudging}): audited only when it bound or judged something. */
    public Judging judgeOnSchedule() {
        var judging = run(null);
        if (judging.changedAnything()) {
            record(CallerIdentity.system(JUDGE), judging, null);
        }
        return judging;
    }

    private void record(CallerIdentity caller, Judging judging, String createdBy) {
        var detail = new LinkedHashMap<String, Object>();
        detail.put("examined", judging.examined());
        detail.put("resolved", judging.resolved());
        detail.put("judged", judging.judged());
        detail.put("waiting", judging.waiting());
        detail.put("judgedByReason", judging.judgedByReason());
        detail.put("judgeAfter", judging.judgeAfter());
        if (createdBy != null && !createdBy.isBlank()) {
            detail.put("createdBy", createdBy.strip());
        }
        // The pass writes row by row, each update its own; the record of the pass is one more write.
        inTransaction.executeWithoutResult(status ->
                audit.recordAllowed(caller, ACTION_JUDGED, OBJECT_CITATIONS, null, null, null, detail));
    }

    /** One pass, over every waiting quote or only {@code createdBy}'s. Writes only object_source_ref rows. */
    Judging run(String createdBy) {
        if (!running.compareAndSet(false, true)) {
            log.info("A citation judging pass is already running; this one is skipped.");
            return new Judging(0, 0, 0, 0, Map.of(), properties.judgeAfterCode());
        }
        try {
            return pass(createdBy);
        } finally {
            running.set(false);
        }
    }

    private Judging pass(String createdBy) {
        var now = clock.instant();
        var waiting = jdbc.query("""
                        select id, created_by, created_at, quote from object_source_ref
                         where source_fragment_id is null and unresolved_reason is null and quote is not null
                           and (cast(? as varchar) is null or created_by = ?)
                         order by created_at""",
                (rs, n) -> new Waiting(rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getTimestamp(3).toInstant(), rs.getString(4)), createdBy, createdBy);
        var transcriptsOf = new HashMap<String, List<Transcript>>();
        var sessionsOf = new HashMap<String, List<Session>>();
        var statementsOf = new HashMap<UUID, List<Statement>>();
        var byReason = new TreeMap<String, Integer>();
        var resolved = 0;
        var judged = 0;
        var cutoff = now.minus(properties.judgeAfter());
        var neverSealed = SESSION_NEVER_SEALED_AFTER + properties.judgeAfterCode();
        for (var quote : waiting) {
            var at = quote.createdAt();
            var transcripts = transcriptsOf.computeIfAbsent(quote.createdBy(), this::transcriptsOf).stream()
                    .filter(t -> !at.isBefore(t.from()) && !at.isAfter(t.to())).toList();
            var sessions = sessionsOf.computeIfAbsent(quote.createdBy(), this::sessionsOf).stream()
                    .filter(s -> !at.isBefore(s.from()) && !at.isAfter(s.to())).toList();
            var needle = CitationService.normalise(quote.quote());

            // Bind first, judge only what cannot be bound: the same whole-quote
            // containment, the same empty-needle guard, as every seal.
            Statement holding = null;
            var holders = 0;
            if (!needle.isEmpty()) {
                for (var transcript : transcripts) {
                    var found = statementsOf.computeIfAbsent(transcript.artifactId(), this::statementsOf).stream()
                            .filter(s -> s.normalised().contains(needle)).findFirst();
                    if (found.isPresent()) {
                        holders++;
                        holding = holding == null ? found.get() : holding;
                    }
                }
            }
            if (holders == 1 && bind(quote.id(), holding.fragmentId(), now)) {
                resolved++;
                continue;
            }

            var unsealed = sessions.stream().anyMatch(Session::sealable);
            var over = !unsealed && (!transcripts.isEmpty() || !sessions.isEmpty());
            if (!over && at.isAfter(cutoff)) {
                continue; // still waiting for a seal that may yet come
            }
            String reason;
            if (needle.isEmpty()) {
                reason = QUOTE_HAS_NO_WORDS;
            } else if (holders > 1) {
                reason = QUOTE_IN_SEVERAL_TRANSCRIPTS;
            } else if (unsealed) {
                reason = neverSealed;
            } else if (!transcripts.isEmpty()) {
                reason = paraphrased(needle, transcripts, statementsOf) ? PARAPHRASED : QUOTE_NOT_IN_TRANSCRIPT;
            } else if (sessions.stream().anyMatch(Session::sealed)) {
                reason = CITED_OUTSIDE_SEALED_WINDOW;
            } else if (!sessions.isEmpty() && sessions.stream().allMatch(Session::notTestimony)) {
                reason = SESSION_WAS_NOT_TESTIMONY;
            } else if (!sessions.isEmpty()) {
                reason = SESSION_HAS_NO_TRANSCRIPT;
            } else {
                reason = NO_SESSION_IN_WINDOW;
            }
            if (judge(quote.id(), reason, now)) {
                judged++;
                byReason.merge(reason, 1, Integer::sum);
            }
        }
        var stillWaiting = waiting.size() - resolved - judged;
        if (resolved > 0 || judged > 0) {
            log.info("Citation judging: {} waiting quote(s) examined, {} bound, {} judged {}, {} still waiting.",
                    waiting.size(), resolved, judged, byReason, stillWaiting);
        }
        return new Judging(waiting.size(), resolved, judged, stillWaiting, byReason, properties.judgeAfterCode());
    }

    /** The sealed conversations of an identity, by the window its seal bound in. */
    private List<Transcript> transcriptsOf(String identity) {
        return jdbc.query("""
                        select id, started_at, closed_at from source_artifact
                         where kind = 'CONVERSATION' and agent_identity = ?
                           and started_at is not null and closed_at is not null""",
                (rs, n) -> new Transcript(rs.getObject(1, UUID.class), rs.getTimestamp(2).toInstant(),
                        rs.getTimestamp(3).toInstant()), identity);
    }

    /**
     * The sessions of an identity, each with the span it was open: to its close,
     * or, while it is still open, to its last activity. Sealable means a person
     * could still seal it: not sealed, not discarded, not a test run, and not
     * closed as holding nothing a seal could bind.
     */
    private List<Session> sessionsOf(String identity) {
        return jdbc.query("""
                        select sealed_artifact_id is not null,
                               sealed_artifact_id is null and discarded_at is null and test_run_at is null
                                 and coalesce(close_reason, '') <> ?,
                               discarded_at is not null or test_run_at is not null,
                               opened_at, coalesce(closed_at, last_activity_at)
                          from agent_session where subject = ?""",
                (rs, n) -> new Session(rs.getBoolean(1), rs.getBoolean(2), rs.getBoolean(3),
                        rs.getTimestamp(4).toInstant(), rs.getTimestamp(5).toInstant()), AgentSessionService.NOTHING_TO_SEAL, identity);
    }

    private List<Statement> statementsOf(UUID artifactId) {
        return jdbc.query("""
                        select id, excerpt from source_fragment
                         where source_artifact_id = ? and locator_type = 'STATEMENT' and excerpt is not null
                         order by sequence""",
                (rs, n) -> {
                    var normal = CitationService.normalise(rs.getString(2));
                    return new Statement(rs.getObject(1, UUID.class), normal, words(normal));
                }, artifactId);
    }

    /**
     * Most of the quote's words, in one statement, but not as one run: what the
     * agent wrote is the speaker's meaning in its own words. Said, because a
     * paraphrase is a different finding from words nobody said.
     */
    private boolean paraphrased(String needle, List<Transcript> transcripts,
                                Map<UUID, List<Statement>> statementsOf) {
        var wanted = words(needle);
        if (wanted.size() < PARAPHRASE_MIN_WORDS) {
            return false;
        }
        for (var transcript : transcripts) {
            for (var statement : statementsOf.computeIfAbsent(transcript.artifactId(), this::statementsOf)) {
                var held = wanted.stream().filter(statement.words()::contains).count();
                if (held >= Math.ceil(wanted.size() * PARAPHRASE_SHARE)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Set<String> words(String normalised) {
        var words = new LinkedHashSet<String>();
        if (normalised == null || normalised.isBlank()) {
            return words;
        }
        Arrays.stream(normalised.split(" ")).filter(w -> w.length() >= 2).forEach(words::add);
        return words;
    }

    /** Binds as a seal binds, with the same person key; only if the row is still unbound. */
    private boolean bind(UUID citationId, UUID fragmentId, Instant now) {
        // In a transaction because the person key reads the fragment's artifact, which loads lazily.
        return Boolean.TRUE.equals(inTransaction.execute(status -> {
            var fragment = fragments.findById(fragmentId).orElse(null);
            if (fragment == null) {
                return false;
            }
            return jdbc.update("""
                            update object_source_ref
                               set source_fragment_id = ?, resolved_at = ?, person_key = ?,
                                   unresolved_reason = null, judged_at = null
                             where id = ? and source_fragment_id is null""",
                    fragmentId, Timestamp.from(now), citations.personKeyOf(fragment), citationId) == 1;
        }));
    }

    /** Judges, only if the row is still neither bound nor judged. */
    private boolean judge(UUID citationId, String reason, Instant now) {
        return jdbc.update("""
                        update object_source_ref set unresolved_reason = ?, judged_at = ?
                         where id = ? and source_fragment_id is null and unresolved_reason is null""",
                reason, Timestamp.from(now), citationId) == 1;
    }
}
