package com.isc.edrak.pain;

import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.provenance.CitationService;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.AgentSession;
import com.isc.edrak.session.AgentSessionService;
import com.isc.edrak.session.AgentSessionTurn;
import com.isc.edrak.session.AgentSessionTurnRepository;
import com.isc.edrak.session.SessionEventType;
import com.isc.edrak.session.SpokenWords;
import com.isc.edrak.session.attribution.SessionAttribution;
import com.isc.edrak.session.attribution.SessionAttributions;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The expert's answer to a challenge, on the pain it answers (ADR-100 part B; audit round two, "the manufacturing
 * chain"): a supported REVISION (the hypothesis changed), a REFINEMENT (narrowed or sharpened, the same claim) or a
 * REAFFIRMATION (the expert holds it), each with why — the move the agent was answering and what caused it.
 *
 * <ul>
 *   <li><strong>A revision or refinement</strong> ({@link #revise}) is a new PROPOSED wording of the pain, through the
 *       register under its rules, also when the revised wording is CONFIRMED: that one stays in force until a person
 *       confirms the new one, which supersedes it as every confirmation does (and the own-proposal check applies to
 *       that confirmation as to any other). Revising the pending wording withdraws it on the expert's words, by the
 *       rules of {@code supersedes}. Its cause is written beside it ({@code pain_version_cause}).</li>
 *   <li><strong>A reaffirmation</strong> ({@link #reaffirm}, {@code PRA-}) changes nothing on the pain: it is evidence.
 *       When it answers a standing contest of the pain (a {@code PCT-} among its causes) it is attached to that
 *       contest as the expert's response evidence only when the session is attributed EXPERT (ADR-097); otherwise it
 *       is recorded and says why it was not attached. Attaching never answers or decides the contest: the expert
 *       answers it, and a second person decides it, as people (ADR-090 amendment 3).</li>
 *   <li><strong>The words are the person's</strong>, as {@code edrak.propose_pain} holds them ({@link SpokenWords}),
 *       and the turn they were found in is recorded. <strong>The move answered</strong> must be one EdrakQi directed
 *       in this session before those words were synced: a {@code DIR-} directive, or
 *       {@code <agendaVersion>/<KIND>[/<ref>]} of an {@code EDRAKQI_TURN}. Causes are references, kept as text.</li>
 *   <li>Nothing is sent to an external advisor here (EOC-001 art. 11 unchanged), and nothing is confirmed.</li>
 * </ul>
 */
@Service
public class PainRevisions {

    public static final String ACTION_REVISION_PROPOSED = "PAIN_REVISION_PROPOSED";
    public static final String ACTION_REAFFIRMED = "PAIN_REAFFIRMED";
    public static final String ACTION_CONTEST_EVIDENCE_ATTACHED = "PAIN_CONTEST_EVIDENCE_ATTACHED";
    public static final String ACTION_HISTORY_READ = "PAIN_HISTORY_READ";
    public static final String OBJECT_PAIN_REAFFIRMATION = "PAIN_REAFFIRMATION";

    /** A cause: SUG-, CHA-, KN-, PCT-, or any reference of that shape, kept as text. */
    static final Pattern CAUSE = Pattern.compile("^[A-Z]{2,4}-\\d{8}$");
    static final int MOST_CAUSES = 8;
    private static final Pattern MOVE = Pattern.compile("^(\\d+)/([A-Za-z_]+)(?:/(.+))?$");

    public enum Kind {
        /** The hypothesis changed. */
        REVISION,
        /** Narrowed or sharpened: the same claim. */
        REFINEMENT
    }

    /** What the agent brings for a revision or refinement. */
    public record Revise(String sessionId, String pain, Long revises, String kind, String statement, String language,
                         List<String> sourceQuotes, String answering, List<String> causedBy) {
    }

    /** What the agent brings for a reaffirmation. */
    public record Reaffirm(String sessionId, String pain, Long version, List<String> sourceQuotes,
                           List<String> evidence, String answering, List<String> causedBy, String requestId) {

        /** Without an idempotency key: each call records a reaffirmation. */
        public Reaffirm(String sessionId, String pain, Long version, List<String> sourceQuotes, List<String> evidence,
                        String answering, List<String> causedBy) {
            this(sessionId, pain, version, sourceQuotes, evidence, answering, causedBy, null);
        }
    }

    /** The answer to a revision. */
    public record Revision(String pain, long version, String state, String kind, long revises, String revisesState,
                           String session, Integer turn, String turnRef, String answering, List<String> causedBy,
                           String next) {
    }

    /** The answer to a reaffirmation. */
    public record Reaffirmation(String ref, String pain, long version, String versionState, List<String> quotes,
                                List<String> evidence, String session, Integer turn, String turnRef, String answering,
                                List<String> causedBy, String contest, boolean attached, String notAttachedReason,
                                String attribution, String next) {
    }

    /**
     * One entry of a pain's history: a VERSION (with its kind and cause when an answer produced it) or a
     * REAFFIRMATION, in the order they were recorded.
     */
    public record HistoryEntry(String type, Instant at, String ref, Long version, String state, String statement,
                               String kind, Long revises, Long supersedesVersion, String proposedBy,
                               String validatedBy, Instant validatedAt, String session, Integer turn, String turnRef,
                               String answering, List<String> causedBy, List<String> quotes, List<String> evidence,
                               String contest, Boolean attached, String notAttachedReason, String attribution) {
    }

    public record History(String pain, List<HistoryEntry> entries) {
    }

    /**
     * The move answered, verified, as stored: its kind, its refs and its args as the agenda carried them (empty for a
     * DIR- directive).
     */
    record Answered(String answering, long sequence, Instant issuedAt, String moveKind, List<String> refs,
                    Map<String, Object> args) {

        Answered {
            refs = refs == null ? List.of() : List.copyOf(refs);
            args = args == null ? Map.of() : args;
        }

        /** The suggestion the move put to the expert (its first SUG-), or null. */
        String suggestion() {
            return refs.stream().filter(r -> r.startsWith("SUG-")).findFirst().orElse(null);
        }

        /** The discriminating question's key the move carried ({@code SUG-…|FOCUS|evidence}), or null. */
        String questionKey() {
            return args.get("questionKey") instanceof String k && !k.isBlank() ? k : null;
        }

        /** The focus the move carried (facet, record, EVS-), or empty. */
        @SuppressWarnings("unchecked")
        Map<String, Object> focus() {
            return args.get("focus") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
        }
    }

    /** ADR-103 part A (audit B-6): an answer names a pain the move it answers did not name. */
    public static final String ANSWER_OTHER_PAIN = "ANSWER_OTHER_PAIN";
    /** ADR-103 part A (audit B-12): a request id reused for a different call. */
    public static final String REQUEST_ID_REUSED = "REQUEST_ID_REUSED";
    private static final Pattern PAIN_REF = Pattern.compile("PAIN-\\d{8}");

    /** The person's turn the words were found in. */
    record SpokenIn(Integer sequence, String ref) {
    }

    private final PainRegister register;
    private final SpokenWords spokenWords;
    private final AgentSessionTurnRepository turns;
    private final JdbcTemplate jdbc;
    private final AuditService audit;
    private final ObjectMapper json;
    private final Clock clock;
    private final ObjectProvider<SessionAttributions> attributions;
    private final ObjectProvider<AgentSessionService> sessions;

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    public PainRevisions(PainRegister register, SpokenWords spokenWords, AgentSessionTurnRepository turns,
                         JdbcTemplate jdbc, AuditService audit, ObjectMapper json, Clock clock,
                         ObjectProvider<SessionAttributions> attributions,
                         ObjectProvider<AgentSessionService> sessions) {
        this.register = register;
        this.spokenWords = spokenWords;
        this.turns = turns;
        this.jdbc = jdbc;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
        this.attributions = attributions;
        this.sessions = sessions;
    }

    /**
     * The competing hypotheses of a steered pain, re-weighed once a revision or reaffirmation commits (ADR-103 T): the
     * set's history records every answer, not only those given while something was still open to ask. Optional, and
     * never fails the answer: a weighing that cannot be written now is written at the next sync.
     */
    private com.isc.edrak.hypothesis.PainHypotheses hypotheses;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setHypotheses(@org.springframework.context.annotation.Lazy com.isc.edrak.hypothesis.PainHypotheses hypotheses) {
        this.hypotheses = hypotheses;
    }

    /** Tells that a pending pain was reworded, so its new wording is weighed (23 November 2026); absent in a hand-built test. */
    private org.springframework.context.ApplicationEventPublisher events;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setEvents(org.springframework.context.ApplicationEventPublisher events) {
        this.events = events;
    }

    /** Re-weighing runs after the answer commits, in a transaction of its own (review-2). */
    private org.springframework.transaction.PlatformTransactionManager transactions;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setTransactions(org.springframework.transaction.PlatformTransactionManager transactions) {
        this.transactions = transactions;
    }

    private void reweighAfterCommit(String painRef, String sessionRef, String area) {
        var h = hypotheses;
        if (h == null || area == null || !h.steers(area)) {
            return;
        }
        Runnable weigh = () -> {
            try {
                var ceilings = new java.util.LinkedHashSet<String>();
                ceilings.add(com.isc.edrak.common.Classification.INTERNAL.name());
                ceilings.addAll(jdbc.queryForList("select distinct ceiling from pain_hypothesis_set where pain_ref = ?",
                        String.class, painRef));
                for (var c : ceilings) {
                    h.reweigh(painRef, sessionRef, com.isc.edrak.common.Classification.valueOf(c));
                }
            } catch (RuntimeException failed) {
                org.slf4j.LoggerFactory.getLogger(PainRevisions.class)
                        .warn("{}: re-weighing its hypotheses after the answer failed: {}", painRef, failed.getMessage());
            }
        };
        // In afterCommit the committed transaction's resources are still bound: a REQUIRED transaction would join it
        // and never commit. REQUIRES_NEW gives the snapshot its own (Spring's TransactionSynchronization#afterCommit).
        Runnable reweigh = transactions == null ? weigh : () -> {
            var tt = new org.springframework.transaction.support.TransactionTemplate(transactions);
            tt.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            try {
                tt.executeWithoutResult(status -> weigh.run());
            } catch (RuntimeException failed) {
                org.slf4j.LoggerFactory.getLogger(PainRevisions.class)
                        .warn("{}: re-weighing its hypotheses after the answer failed: {}", painRef, failed.getMessage());
            }
        };
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            reweigh.run();
                        }
                    });
        } else {
            reweigh.run();
        }
    }

    // =========================================================================
    // revise
    // =========================================================================

    @Transactional
    public Revision revise(Revise r, CallerIdentity caller) {
        var kind = kindOf(r.kind());
        var painRef = requireRef(r.pain());
        if (r.revises() == null || r.revises() < 1) {
            throw new RefusedException("REVISES_REQUIRED", 422, "A revision names the version of the pain it revises.",
                    "Send revises: the version the expert's answer changes (the CONFIRMED one, or the pending one).",
                    "revises");
        }
        if (r.statement() == null || r.statement().isBlank()) {
            throw new IllegalArgumentException("A revision needs the new statement, in the expert's words.");
        }
        if (r.language() == null || r.language().isBlank()) {
            throw new IllegalArgumentException("A revision needs the language its statement was spoken in (ar, en).");
        }
        var session = spokenWords.heldSession(r.sessionId(), "A pain's revision", caller);
        var quotes = quotes(r.sourceQuotes());
        var words = new LinkedHashSet<String>();
        words.add(r.statement().strip());
        words.addAll(quotes);
        spokenWords.requireSpoken(session, words);
        var answered = requireAnswering(session, r.answering(), painRef, null);
        // ADR-103 part A (audit B-13): the statement and every quote were said after the move, not only the first.
        var spokenIn = spokenIn(session, reordered(words, quotes), answered);
        var causes = causes(r.causedBy(), painRef);

        var versions = register.versions(painRef, caller);
        var pain = versions.getFirst().getPain();
        var revised = versions.stream().filter(v -> v.getVersion() == r.revises()).findFirst()
                .orElseThrow(() -> new RefusedException("REVISES_NOT_CURRENT", 409,
                        "%s has no version %d.".formatted(pain.getPublicId(), r.revises()),
                        "Revise the version in force (CONFIRMED) or the pending one.", "revises"));
        var pending = versions.stream().filter(v -> v.getState() == LifecycleState.PROPOSED).findFirst();
        if (revised.getState() != LifecycleState.CONFIRMED && revised.getState() != LifecycleState.PROPOSED) {
            throw new RefusedException("REVISES_NOT_CURRENT", 409, "%s version %d is %s: it is not the pain's current "
                    .formatted(pain.getPublicId(), revised.getVersion(), revised.getState()) + "hypothesis.",
                    "Revise the version in force (CONFIRMED) or the pending one.", "revises");
        }
        if (revised.getState() == LifecycleState.CONFIRMED && pending.isPresent()) {
            throw new RefusedException("PAIN_REVISION_PENDING", 409, ("%s already has version %d awaiting a person; one "
                    + "pending wording per pain.").formatted(pain.getPublicId(), pending.get().getVersion()),
                    ("Revise version %d instead (its wording is withdrawn on the expert's words when it is your own), "
                            + "or wait for a person to decide it.").formatted(pending.get().getVersion()), "revises");
        }
        var evidence = new PainEvidence(List.copyOf(words), List.of());
        var command = new ProposePainCommand(r.statement(), r.language(), revised.getAreaCode(),
                revised.getPersonaCodes(), revised.getFeltBy(), revised.getClassification(),
                PainOrigin.AGENT_CONVERSATION, session.getPublicId(), evidence);
        var proposed = revised.getState() == LifecycleState.PROPOSED
                ? register.proposeSuperseding(pain.getPublicId(), command,
                        new com.isc.edrak.withdrawal.Supersedes(revised.getVersion(), quotes, pain.getPublicId()), caller)
                : register.proposeNewVersion(pain.getPublicId(), command, caller);

        // The wording is written by JPA, the cause beside it by JDBC: the row it references goes first.
        entityManager.flush();
        var now = clock.instant();
        jdbc.update("""
                        insert into pain_version_cause (pain_version_id, pain_id, pain_public_id, version, kind,
                            revises_version, session_public_id, turn_sequence, turn_ref, answering,
                            answering_event_sequence, caused_by, source_quotes, recorded_by, recorded_at)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?)""",
                proposed.getId(), pain.getId(), pain.getPublicId(), proposed.getVersion(), kind.name(),
                revised.getVersion(), session.getPublicId(), spokenIn.sequence(), spokenIn.ref(), answered.answering(),
                answered.sequence(), json.writeValueAsString(causes), json.writeValueAsString(quotes),
                caller.subject(), Timestamp.from(now));
        var detail = new LinkedHashMap<String, Object>();
        detail.put("kind", kind.name());
        detail.put("revises", revised.getVersion());
        detail.put("revisesState", revised.getState().name());
        detail.put("session", session.getPublicId());
        detail.put("turn", spokenIn.sequence());
        detail.put("answering", answered.answering());
        detail.put("causedBy", causes);
        detail.put("sourceQuotes", quotes);
        audit.recordAllowed(caller, ACTION_REVISION_PROPOSED, PainRegister.OBJECT_PAIN_VERSION, proposed.getId(),
                pain.getPublicId(), proposed.getVersion(), detail);

        var payload = new LinkedHashMap<String, Object>();
        payload.put("action", kind == Kind.REVISION ? "PAIN_REVISED" : "PAIN_REFINED");
        payload.put("publicId", pain.getPublicId());
        payload.put("ref", pain.getPublicId());
        payload.put("version", proposed.getVersion());
        payload.put("state", proposed.getState().name());
        payload.put("kind", kind.name());
        payload.put("revises", revised.getVersion());
        payload.put("revisesState", revised.getState().name());
        payload.put("answering", answered.answering());
        payload.put("turn", spokenIn.sequence());
        payload.put("causedBy", causes);
        payload.put("quotes", quotes);
        payload.put("decidedBy", "a person with authority over " + revised.getAreaCode());
        tell(session, payload, proposed.getState().name(), pain.getPublicId());

        var inForce = revised.getState() == LifecycleState.CONFIRMED
                ? " Version %d stays in force until a person confirms version %d, which then supersedes it."
                .formatted(revised.getVersion(), proposed.getVersion())
                : " Version %d, pending, was withdrawn on the expert's words.".formatted(revised.getVersion());
        var next = ("%s: the expert's answer is version %d of %s, PROPOSED, answering %s.%s A person with authority "
                + "over %s decides it; do not say it is confirmed.").formatted(
                kind == Kind.REVISION ? "Revised" : "Refined", proposed.getVersion(), pain.getPublicId(),
                answered.answering(), inForce, revised.getAreaCode());
        reweighAfterCommit(pain.getPublicId(), session.getPublicId(), revised.getAreaCode());
        if (events != null && revised.getState() != LifecycleState.CONFIRMED) {
            // A pending wording reworded: the new one is weighed by Helix, as REVISED, once this commits. A confirmed
            // pain's next wording waits for the person who confirms it.
            events.publishEvent(new PainReworded(pain.getPublicId(), proposed.getVersion(), proposed.getAreaCode(),
                    session.getPublicId()));
        }
        return new Revision(pain.getPublicId(), proposed.getVersion(), proposed.getState().name(), kind.name(),
                revised.getVersion(), revised.getState().name(), session.getPublicId(), spokenIn.sequence(),
                spokenIn.ref(), answered.answering(), causes, next);
    }

    // =========================================================================
    // reaffirm
    // =========================================================================

    @Transactional
    public Reaffirmation reaffirm(Reaffirm r, CallerIdentity caller) {
        var painRef = requireRef(r.pain());
        if (!caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            audit.recordDenied(caller, ACTION_REAFFIRMED, OBJECT_PAIN_REAFFIRMATION, null, painRef, r.version(),
                    Map.of("reason", "missing scope " + CallerIdentity.SCOPE_PROPOSE));
            throw new NotAuthorizedException("Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE));
        }
        var session = spokenWords.heldSession(r.sessionId(), "A reaffirmation", caller);
        // ADR-103 part A (audit B-12): a retry with the same request id is the same reaffirmation.
        var requestId = r.requestId() == null || r.requestId().isBlank() ? null : r.requestId().strip();
        var requestHash = requestId == null ? null : hash("reaffirm", painRef, r.version(), r.sourceQuotes(),
                r.evidence(), r.answering(), r.causedBy());
        if (requestId != null) {
            var replay = replayedReaffirmation(session.getPublicId(), requestId, requestHash);
            if (replay != null) {
                return replay;
            }
        }
        var quotes = quotes(r.sourceQuotes());
        spokenWords.requireSpoken(session, quotes);
        var answered = requireAnswering(session, r.answering(), painRef, null);
        var spokenIn = spokenIn(session, quotes, answered);
        var causes = causes(r.causedBy(), painRef);
        var evidence = refs(r.evidence(), "evidence");

        var versions = register.versions(painRef, caller);
        var pain = versions.getFirst().getPain();
        if (pain.isMerged() || pain.isArchived()) {
            throw new IllegalStateException("%s is %s; reaffirm the pain that stands.".formatted(pain.getPublicId(),
                    pain.isMerged() ? "merged into another pain" : "archived"));
        }
        var held = r.version() == null
                ? versions.stream().filter(v -> v.getState() == LifecycleState.CONFIRMED).findFirst()
                        .or(() -> versions.stream().filter(v -> v.getState() == LifecycleState.PROPOSED).findFirst())
                        .orElse(null)
                : versions.stream().filter(v -> v.getVersion() == r.version()).findFirst().orElse(null);
        if (held == null || (held.getState() != LifecycleState.CONFIRMED
                && held.getState() != LifecycleState.PROPOSED)) {
            throw new RefusedException("REAFFIRMS_NOT_CURRENT", 409, held == null
                    ? "%s has no version %s to reaffirm.".formatted(pain.getPublicId(), r.version())
                    : "%s version %d is %s: it is not the pain's current hypothesis.".formatted(pain.getPublicId(),
                    held.getVersion(), held.getState()), "Reaffirm the version in force (CONFIRMED) or the pending "
                    + "one.", "version");
        }

        // The standing contest it answers: a PCT- of this pain among its causes.
        String contest = null;
        UUID contestId = null;
        for (var c : causes) {
            if (!c.startsWith("PCT-")) {
                continue;
            }
            var rows = jdbc.queryForList("select id, state from pain_contest where public_id = ? and pain_public_id = ?",
                    c, pain.getPublicId());
            if (!rows.isEmpty() && List.of("OPEN", "RESPONDED").contains(String.valueOf(rows.getFirst().get("state")))) {
                contest = c;
                contestId = (UUID) rows.getFirst().get("id");
                break;
            }
        }
        var attribution = attributionOf(session);
        var status = attribution == null ? null : attribution.status();
        String notAttached = null;
        if (contest != null && !SessionAttribution.EXPERT.equals(status)) {
            notAttached = attribution == null
                    ? ("%s is a %s session, not a business agent's: whose words these are is not attributed to the "
                    + "pain's expert (ADR-097), so they are recorded as evidence and not attached to %s.")
                    .formatted(session.getPublicId(), session.getAgentClass(), contest)
                    : ("%s is attributed %s, not EXPERT (ADR-097): the words are recorded as evidence and not "
                    + "attached to %s as the expert's response evidence. A person attributing the session to its "
                    + "expert settles it.").formatted(session.getPublicId(), status, contest);
        }
        var attached = contest != null && notAttached == null;
        var personSub = attribution == null || !attached ? null : attribution.personSub();

        var id = UUID.randomUUID();
        var ref = "PRA-%08d".formatted(jdbc.queryForObject("select nextval('pain_reaffirmation_public_id_seq')",
                Long.class));
        var now = clock.instant();
        jdbc.update("""
                        insert into pain_reaffirmation (id, public_id, pain_id, pain_public_id, pain_version,
                            pain_version_id, quotes, evidence_refs, session_public_id, turn_sequence, turn_ref,
                            answering, answering_event_sequence, caused_by, contest_public_id, attached_to_contest,
                            not_attached_reason, attribution_status, attributed_person_sub, recorded_by, recorded_at,
                            request_id, request_hash)
                        values (?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?, ?, ?, ?, ?, ?)""",
                id, ref, pain.getId(), pain.getPublicId(), held.getVersion(), held.getId(),
                json.writeValueAsString(quotes), json.writeValueAsString(evidence), session.getPublicId(),
                spokenIn.sequence(), spokenIn.ref(), answered.answering(), answered.sequence(),
                json.writeValueAsString(causes), contest, attached, notAttached, status, personSub, caller.subject(),
                Timestamp.from(now), requestId, requestHash);
        var detail = new LinkedHashMap<String, Object>();
        detail.put("pain", pain.getPublicId());
        detail.put("version", held.getVersion());
        detail.put("session", session.getPublicId());
        detail.put("turn", spokenIn.sequence());
        detail.put("answering", answered.answering());
        detail.put("causedBy", causes);
        detail.put("quotes", quotes);
        detail.put("evidence", evidence);
        if (contest != null) {
            detail.put("contest", contest);
            detail.put("attached", attached);
            if (notAttached != null) {
                detail.put("notAttachedReason", notAttached);
            }
        }
        if (status != null) {
            detail.put("attribution", status);
        }
        audit.recordAllowed(caller, ACTION_REAFFIRMED, OBJECT_PAIN_REAFFIRMATION, id, ref, held.getVersion(), detail);
        if (attached) {
            // On the contest's own trail: evidence offered for the expert's response, never the response itself.
            audit.recordAllowed(caller, ACTION_CONTEST_EVIDENCE_ATTACHED, PainContests.OBJECT_PAIN_CONTEST, contestId,
                    contest, held.getVersion(), Map.of("reaffirmation", ref, "pain", pain.getPublicId(),
                            "session", session.getPublicId(), "attribution", SessionAttribution.EXPERT));
        }

        var payload = new LinkedHashMap<String, Object>();
        payload.put("action", "PAIN_REAFFIRMED");
        payload.put("publicId", ref);
        payload.put("ref", ref);
        payload.put("pain", pain.getPublicId());
        payload.put("version", held.getVersion());
        payload.put("answering", answered.answering());
        payload.put("turn", spokenIn.sequence());
        payload.put("causedBy", causes);
        payload.put("quotes", quotes);
        payload.put("evidence", evidence);
        if (contest != null) {
            payload.put("contest", contest);
            payload.put("attached", attached);
            if (notAttached != null) {
                payload.put("notAttachedReason", notAttached);
            }
        }
        payload.put("note", "evidence: the pain is unchanged, and a contest is answered and decided by people");
        tell(session, payload, held.getState().name(), ref);

        var next = new StringBuilder("Reaffirmed: %s records the expert holding %s version %d (%s), answering %s. The "
                .formatted(ref, pain.getPublicId(), held.getVersion(), held.getState(), answered.answering())
                + "pain is unchanged.");
        if (attached) {
            next.append(" Attached to ").append(contest).append(" as evidence for the expert's response; the expert ")
                    .append("answers the contest and a second person decides it, as people — never you.");
        } else if (contest != null) {
            next.append(" Not attached to ").append(contest).append(": ").append(notAttached);
        }
        reweighAfterCommit(pain.getPublicId(), session.getPublicId(), held.getAreaCode());
        return new Reaffirmation(ref, pain.getPublicId(), held.getVersion(), held.getState().name(), quotes, evidence,
                session.getPublicId(), spokenIn.sequence(), spokenIn.ref(), answered.answering(), causes, contest,
                attached, notAttached, status, next.toString());
    }

    // =========================================================================
    // history
    // =========================================================================

    /** Every version, with its kind and cause, and every reaffirmation, in the order recorded. People only. */
    @Transactional(readOnly = true)
    public History history(String painRef, CallerIdentity caller) {
        if (caller.isAgent() || !caller.hasScope(CallerIdentity.SCOPE_READ)) {
            audit.recordDenied(caller, ACTION_HISTORY_READ, PainRegister.OBJECT_PAIN_VERSION, null, painRef, null,
                    Map.of("actorType", caller.actorType().name()));
            throw new NotAuthorizedException(caller.isAgent()
                    ? "A pain's history is read by people; an agent reads the pain list (edrak.recall_pains)."
                    : "Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_READ));
        }
        var versions = register.versions(painRef, caller);
        var pain = versions.getFirst().getPain();
        var causes = new LinkedHashMap<Long, Map<String, Object>>();
        jdbc.queryForList("select version, kind, revises_version, session_public_id, turn_sequence, turn_ref, "
                        + "answering, caused_by::text as caused_by, source_quotes::text as source_quotes "
                        + "from pain_version_cause where pain_id = ?", pain.getId())
                .forEach(row -> causes.put(((Number) row.get("version")).longValue(), row));
        var entries = new ArrayList<HistoryEntry>();
        for (var v : versions) {
            var c = causes.get(v.getVersion());
            entries.add(new HistoryEntry("VERSION", v.getProposedAt(), v.getPain().getPublicId(), v.getVersion(),
                    v.getState().name(), v.getStatement(), c == null ? (v.getVersion() == 1 ? "ORIGINAL" : null)
                    : (String) c.get("kind"), c == null ? null : ((Number) c.get("revises_version")).longValue(),
                    v.getSupersedesVersion(), v.getProposedBy(), v.getValidatedBy(), v.getValidatedAt(),
                    c == null ? (v.getOriginRef() != null && v.getOriginRef().startsWith("SES-") ? v.getOriginRef()
                            : null) : (String) c.get("session_public_id"),
                    c == null || c.get("turn_sequence") == null ? null : ((Number) c.get("turn_sequence")).intValue(),
                    c == null ? null : (String) c.get("turn_ref"), c == null ? null : (String) c.get("answering"),
                    c == null ? List.of() : list(c.get("caused_by")),
                    c == null ? List.of() : list(c.get("source_quotes")), List.of(), null, null, null, null));
        }
        var visible = versions.stream().map(PainVersion::getVersion).collect(java.util.stream.Collectors.toSet());
        jdbc.queryForList("""
                        select public_id, pain_version, quotes::text as quotes, evidence_refs::text as evidence_refs,
                            session_public_id, turn_sequence, turn_ref, answering, caused_by::text as caused_by,
                            contest_public_id, attached_to_contest, not_attached_reason, attribution_status,
                            recorded_by, recorded_at
                        from pain_reaffirmation where pain_id = ? order by recorded_at, public_id""", pain.getId())
                .stream().filter(row -> visible.contains(((Number) row.get("pain_version")).longValue()))
                .forEach(row -> entries.add(new HistoryEntry("REAFFIRMATION",
                        ((Timestamp) row.get("recorded_at")).toInstant(), (String) row.get("public_id"),
                        ((Number) row.get("pain_version")).longValue(), null, null, "REAFFIRMATION", null, null,
                        (String) row.get("recorded_by"), null, null, (String) row.get("session_public_id"),
                        row.get("turn_sequence") == null ? null : ((Number) row.get("turn_sequence")).intValue(),
                        (String) row.get("turn_ref"), (String) row.get("answering"), list(row.get("caused_by")),
                        list(row.get("quotes")), list(row.get("evidence_refs")),
                        (String) row.get("contest_public_id"), (Boolean) row.get("attached_to_contest"),
                        (String) row.get("not_attached_reason"), (String) row.get("attribution_status"))));
        entries.sort(Comparator.comparing(HistoryEntry::at).thenComparing(e -> e.version() == null ? 0 : e.version())
                .thenComparing(HistoryEntry::type, Comparator.reverseOrder()));
        audit.recordRead(caller, ACTION_HISTORY_READ, PainRegister.OBJECT_PAIN_VERSION, null, pain.getPublicId(), null,
                Map.of("entries", entries.size()));
        return new History(pain.getPublicId(), List.copyOf(entries));
    }

    // =========================================================================
    // helpers
    // =========================================================================

    private static Kind kindOf(String kind) {
        try {
            return Kind.valueOf(kind == null ? "" : kind.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            throw new RefusedException("REVISION_KIND", 422, "A revision is REVISION (the hypothesis changed) or "
                    + "REFINEMENT (narrowed or sharpened, the same claim), not " + kind + ".",
                    "Send kind REVISION or REFINEMENT; when the expert holds the hypothesis, use edrak.reaffirm_pain.",
                    "kind");
        }
    }

    private static String requireRef(String ref) {
        if (ref == null || ref.isBlank()) {
            throw new IllegalArgumentException("Name the pain: its PAIN- reference.");
        }
        return ref.strip().toUpperCase(Locale.ROOT);
    }

    private static List<String> quotes(List<String> given) {
        var out = given == null ? List.<String>of() : given.stream().filter(q -> q != null && !q.isBlank())
                .map(String::strip).distinct().toList();
        if (out.isEmpty()) {
            throw new RefusedException("SOURCE_QUOTES_REQUIRED", 422, "The expert's answer is recorded in their own "
                    + "words: at least one quote, verbatim from a turn of this session.",
                    "Send sourceQuotes, as the expert said them.", "sourceQuotes");
        }
        return out;
    }

    private static List<String> refs(List<String> given, String field) {
        var out = given == null ? List.<String>of() : given.stream().filter(q -> q != null && !q.isBlank())
                .map(String::strip).distinct().toList();
        if (out.size() > 16) {
            throw new IllegalArgumentException("At most 16 " + field + " references.");
        }
        return out;
    }

    /** The causes, each a reference of the shape ^[A-Z]{2,4}-\d{8}$; a PCT- must be a contest of this pain. */
    List<String> causes(List<String> given, String painRef) {
        var out = given == null ? List.<String>of() : given.stream().filter(c -> c != null && !c.isBlank())
                .map(c -> c.strip().toUpperCase(Locale.ROOT)).distinct().toList();
        if (out.size() > MOST_CAUSES) {
            throw new RefusedException("CAUSED_BY_INVALID", 422, "At most %d causes.".formatted(MOST_CAUSES),
                    "Name the challenges, suggestions, knowledge or contests the answer responds to.", "causedBy");
        }
        for (var c : out) {
            if (!CAUSE.matcher(c).matches()) {
                throw new RefusedException("CAUSED_BY_INVALID", 422, c + " is not a reference (SUG-, CHA-, KN-, PCT-, "
                        + "followed by eight digits).", "Name what caused the answer by its reference.", "causedBy");
            }
            if (c.startsWith("PCT-")) {
                var of = jdbc.queryForList("select pain_public_id from pain_contest where public_id = ?", String.class, c);
                if (of.isEmpty() || !of.getFirst().equalsIgnoreCase(painRef)) {
                    throw new RefusedException("CAUSED_BY_INVALID", 422, c + (of.isEmpty() ? " is no contest."
                            : " contests " + of.getFirst() + ", not " + painRef + "."),
                            "Name a contest of this pain, or leave it out.", "causedBy");
                }
            }
        }
        return out;
    }

    /**
     * The move answered, verified in this session: a {@code DIR-} directive, or {@code <agendaVersion>/<KIND>[/<ref>]}
     * — a move of that kind (naming that ref) in the {@code EDRAKQI_TURN} at that sequence.
     */
    Answered requireAnswering(AgentSession session, String answering) {
        return requireAnswering(session, answering, null, null);
    }

    /**
     * The same, for an answer about {@code painRef} (ADR-103 part A; audit B-6): the move must name that pain, or name
     * no pain at all; a move that names other pains only is not answered by words about this one
     * ({@value #ANSWER_OTHER_PAIN}). With {@code questionKey}, the move must carry that discriminating question.
     */
    @SuppressWarnings("unchecked")
    Answered requireAnswering(AgentSession session, String answering, String painRef, String questionKey) {
        if (answering == null || answering.isBlank()) {
            throw new RefusedException("ANSWERING_REQUIRED", 422, "Say which move EdrakQi directed the answer answers.",
                    "Send answering: the DIR- directive, or <agendaVersion>/<KIND>[/<ref>] of the move on the agenda.",
                    "answering");
        }
        var given = answering.strip();
        if (given.toUpperCase(Locale.ROOT).startsWith("DIR-")) {
            var rows = jdbc.queryForList("select sequence, created_at from agent_session_event where session_id = ? "
                    + "and event_type = ? and correlation_id = ?", session.getId(), SessionEventType.DIRECTIVE.name(),
                    given.toUpperCase(Locale.ROOT));
            if (rows.isEmpty()) {
                throw notAMove(session, given, "no directive " + given + " was issued in it");
            }
            var dirSequence = ((Number) rows.getFirst().get("sequence")).longValue();
            var named = new LinkedHashSet<String>();
            jdbc.queryForList("select payload::text from agent_session_event where session_id = ? and sequence = ?",
                    String.class, session.getId(), dirSequence).forEach(text -> {
                        var m = PAIN_REF.matcher(text == null ? "" : text);
                        while (m.find()) {
                            named.add(m.group());
                        }
                    });
            if (painRef != null && !named.isEmpty() && !named.contains(painRef)) {
                throw otherPain(session, given, painRef, named);
            }
            return new Answered(given.toUpperCase(Locale.ROOT), dirSequence,
                    ((Timestamp) rows.getFirst().get("created_at")).toInstant(), "DIRECTIVE", List.copyOf(named),
                    Map.of());
        }
        var m = MOVE.matcher(given);
        if (!m.matches()) {
            throw notAMove(session, given, "it is neither a DIR- directive nor <agendaVersion>/<KIND>[/<ref>]");
        }
        var sequence = Long.parseLong(m.group(1));
        var moveKind = m.group(2).toUpperCase(Locale.ROOT);
        var ref = m.group(3) == null ? null : m.group(3).strip();
        var rows = jdbc.queryForList("select payload::text as payload, created_at from agent_session_event "
                + "where session_id = ? and sequence = ? and event_type = ?", session.getId(), sequence,
                SessionEventType.EDRAKQI_TURN.name());
        if (rows.isEmpty()) {
            throw notAMove(session, given, "agenda " + sequence + " is not one of its EDRAKQI_TURN events");
        }
        var matching = new ArrayList<Map<?, ?>>();
        if (json.readValue(String.valueOf(rows.getFirst().get("payload")), Map.class) instanceof Map<?, ?> payload
                && payload.get("moves") instanceof List<?> moves) {
            for (var move : moves) {
                if (move instanceof Map<?, ?> mv && moveKind.equals(String.valueOf(mv.get("kind")))
                        && (ref == null || (mv.get("refs") instanceof List<?> refs
                        && refs.stream().anyMatch(x -> ref.equalsIgnoreCase(String.valueOf(x)))))) {
                    matching.add(mv);
                }
            }
        }
        if (matching.isEmpty()) {
            throw notAMove(session, given, "agenda " + sequence + " directed no " + moveKind
                    + (ref == null ? "" : " naming " + ref));
        }
        if (questionKey != null) {
            matching.removeIf(mv -> !(mv.get("args") instanceof Map<?, ?> a
                    && questionKey.strip().equals(String.valueOf(a.get("questionKey")))));
            if (matching.isEmpty()) {
                throw notAMove(session, given, "agenda " + sequence + " directed no " + moveKind
                        + " asking the question " + questionKey.strip());
            }
        }
        // ADR-103 part A (audit B-6): the move named this pain, or no pain at all.
        Map<?, ?> chosen = null;
        var otherPains = new LinkedHashSet<String>();
        for (var mv : matching) {
            var pains = painsNamed(mv.get("refs"));
            if (painRef == null || pains.contains(painRef)) {
                chosen = mv;
                break;
            }
            if (pains.isEmpty() && chosen == null) {
                chosen = mv;
            }
            otherPains.addAll(pains);
        }
        if (chosen == null) {
            throw otherPain(session, given, painRef, otherPains);
        }
        var moveRefs = chosen.get("refs") instanceof List<?> l ? l.stream().map(String::valueOf).toList()
                : List.<String>of();
        var moveArgs = chosen.get("args") instanceof Map<?, ?> a ? (Map<String, Object>) a : Map.<String, Object>of();
        return new Answered(sequence + "/" + moveKind + (ref == null ? "" : "/" + ref.toUpperCase(Locale.ROOT)),
                sequence, ((Timestamp) rows.getFirst().get("created_at")).toInstant(), moveKind, moveRefs, moveArgs);
    }

    /** The PAIN- refs a move names, without a version pin. */
    private static java.util.Set<String> painsNamed(Object refs) {
        var out = new LinkedHashSet<String>();
        if (refs instanceof List<?> l) {
            for (var x : l) {
                var m = PAIN_REF.matcher(String.valueOf(x).toUpperCase(Locale.ROOT));
                if (m.lookingAt()) {
                    out.add(m.group());
                }
            }
        }
        return out;
    }

    private static RefusedException otherPain(AgentSession session, String given, String painRef,
                                              java.util.Collection<String> named) {
        return new RefusedException(ANSWER_OTHER_PAIN, 422, ("«%s» in %s is about %s, not %s: an answer is recorded "
                + "on the pain the move named.").formatted(given, session.getPublicId(), String.join(", ", named),
                painRef), "Answer about the pain the move named, or name the move that asked about " + painRef + ".",
                "pain");
    }

    private static RefusedException notAMove(AgentSession session, String given, String why) {
        return new RefusedException("ANSWERING_NOT_A_MOVE", 422, ("«%s» is not a move EdrakQi directed in %s: %s.")
                .formatted(given, session.getPublicId(), why), "Name the move you were answering: the DIR- directive, "
                + "or <agendaVersion>/<KIND>[/<ref>] from the agenda the sync answered with.", "answering");
    }

    /**
     * The person's turn the first quote was found in, synced after the move was directed: the latest such. Refused
     * when any of the words were said only before the move — they do not answer it (ADR-103 part A, audit B-13: every
     * quote is checked, not only the first).
     */
    SpokenIn spokenIn(AgentSession session, List<String> quotes, Answered answered) {
        var statements = turns.findBySessionIdOrderBySequenceAsc(session.getId()).stream()
                .filter(AgentSessionTurn::isStatement)
                .filter(t -> t.getText() != null)
                .toList();
        AgentSessionTurn first = null;
        for (var quote : quotes) {
            var needle = CitationService.normalise(quote);
            var after = statements.stream()
                    .filter(t -> CitationService.normalise(t.getText()).contains(needle))
                    .filter(t -> !t.getRecordedAt().isBefore(answered.issuedAt())).toList();
            if (after.isEmpty()) {
                throw new RefusedException("ANSWER_BEFORE_MOVE", 422, ("The expert's words «%s» were synced before %s "
                        + "was directed: they do not answer it.").formatted(clip(quote), answered.answering()),
                        "Quote what the expert said in answer to the move, synced after it.", "sourceQuotes");
            }
            if (first == null) {
                first = after.getLast();
            }
        }
        return new SpokenIn(first.getSequence(), first.getTurnRef());
    }

    /** The quotes first (the turn recorded is the first quote's), then the rest of the words. */
    private static List<String> reordered(java.util.Collection<String> words, List<String> quotes) {
        var out = new LinkedHashSet<String>(quotes);
        out.addAll(words);
        return List.copyOf(out);
    }

    /** A stable hash of what a call carried: blank and null, empty and absent alike. */
    static String hash(String tool, Object... parts) {
        var normalised = new StringBuilder(tool);
        for (var part : parts) {
            normalised.append('\u001f');
            if (part instanceof List<?> list) {
                normalised.append(list.stream().filter(x -> x != null && !String.valueOf(x).isBlank())
                        .map(x -> String.valueOf(x).strip()).toList());
            } else if (part != null && !String.valueOf(part).isBlank()) {
                normalised.append(String.valueOf(part).strip());
            }
        }
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(normalised.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** The reaffirmation a request id already recorded in this session; null when none; refused for other content. */
    private Reaffirmation replayedReaffirmation(String session, String requestId, String requestHash) {
        var rows = jdbc.queryForList("""
                        select a.public_id, a.pain_public_id, a.pain_version, v.state, a.quotes::text as quotes,
                               a.evidence_refs::text as evidence, a.session_public_id, a.turn_sequence, a.turn_ref,
                               a.answering, a.caused_by::text as caused_by, a.contest_public_id, a.attached_to_contest,
                               a.not_attached_reason, a.attribution_status, a.request_hash
                        from pain_reaffirmation a join pain_version v on v.id = a.pain_version_id
                        where a.session_public_id = ? and a.request_id = ?""", session, requestId);
        if (rows.isEmpty()) {
            return null;
        }
        var row = rows.getFirst();
        if (!requestHash.equals(row.get("request_hash"))) {
            throw new RefusedException(REQUEST_ID_REUSED, 409, ("requestId %s already recorded %s with other content "
                    + "in %s.").formatted(requestId, row.get("public_id"), session),
                    "Use a new requestId for a different answer; resend the same content to get the same record.",
                    "requestId");
        }
        var ref = (String) row.get("public_id");
        return new Reaffirmation(ref, (String) row.get("pain_public_id"), ((Number) row.get("pain_version")).longValue(),
                (String) row.get("state"), list(row.get("quotes")), list(row.get("evidence")),
                (String) row.get("session_public_id"),
                row.get("turn_sequence") == null ? null : ((Number) row.get("turn_sequence")).intValue(),
                (String) row.get("turn_ref"), (String) row.get("answering"), list(row.get("caused_by")),
                (String) row.get("contest_public_id"), Boolean.TRUE.equals(row.get("attached_to_contest")),
                (String) row.get("not_attached_reason"), (String) row.get("attribution_status"),
                "Already recorded: " + ref + " (the same requestId and content); nothing new was written.");
    }

    private SessionAttribution attributionOf(AgentSession session) {
        var a = attributions.getIfAvailable();
        return a == null ? null : a.of(session.getPublicId());
    }

    /** Into the conversation, so a reader of it sees the answer's effect (a closed session is told nothing). */
    private void tell(AgentSession session, Map<String, Object> payload, String state, String ref) {
        var s = sessions.getIfAvailable();
        if (s == null) {
            return;
        }
        // In the act's transaction: the conversation shows it exactly when it is on the record.
        s.pushGovernanceAction(session.getPublicId(), payload, state, List.of(ref));
    }

    @SuppressWarnings("unchecked")
    private List<String> list(Object text) {
        if (text == null) {
            return List.of();
        }
        var read = json.readValue(String.valueOf(text), List.class);
        return ((List<Object>) read).stream().map(String::valueOf).toList();
    }

    private static String clip(String s) {
        return s.length() <= 80 ? s : s.substring(0, 80) + "…";
    }
}
