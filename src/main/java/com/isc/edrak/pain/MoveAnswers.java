package com.isc.edrak.pain;

import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.observability.CorrelationId;
import com.isc.edrak.security.CallerIdentity;
import com.isc.edrak.session.AgentSessionService;
import com.isc.edrak.session.SpokenWords;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * The expert's answer to one move EdrakQi directed, linked to that move (ADR-103 part A; audit A-11, B-8; goal §5.5):
 * {@code edrak.record_answer}. The answer is one of six kinds:
 * <ul>
 *   <li>{@code REVISES}, {@code REFINES}, {@code REAFFIRMS}: routed to {@link PainRevisions#revise} (REVISION,
 *       REFINEMENT) or {@link PainRevisions#reaffirm}, under every rule of theirs; the answer names the version or the
 *       PRA- they made ({@code result}). The suggestion the move put is among the causes, so the investigation knows
 *       it was answered in any later conversation.</li>
 *   <li>{@code NEW_UNCERTAINTY}, {@code NEW_FACET}: recorded PROPOSED, awaiting a person. Never a stance, never a
 *       change of the pain: what the expert raised is evidence for a person to take up.</li>
 *   <li>{@code NEEDS_MORE_INVESTIGATION}: the expert could not answer yet. Recorded, closing nothing: the question
 *       retires in this conversation and may be asked again in the next.</li>
 * </ul>
 * Each is linked to the move (the agenda event, its SUG-, the discriminating question's key and focus the move
 * carried), to the pain version it is about (the move must have named the pain, audit B-6), and to the expert's words,
 * every quote found in a person's turn synced after the move (audit B-13). Idempotent per session on the agent's
 * {@code requestId} (audit B-12): the same content returns the answer already recorded; other content is refused.
 */
@Service
public class MoveAnswers {

    public static final String ACTION_ANSWER_RECORDED = "MOVE_ANSWER_RECORDED";
    public static final String OBJECT_MOVE_ANSWER = "MOVE_ANSWER";

    public enum Kind {
        REVISES, REFINES, REAFFIRMS, NEW_UNCERTAINTY, NEW_FACET, NEEDS_MORE_INVESTIGATION;

        /** Routed to the pain's own record (a new wording or a PRA-). */
        public boolean routed() {
            return this == REVISES || this == REFINES || this == REAFFIRMS;
        }

        /** Recorded as a proposal awaiting a person. */
        public boolean awaitsPerson() {
            return this == NEW_UNCERTAINTY || this == NEW_FACET;
        }

        /** Whether it answers the question it was asked (so it is not asked again in the expert's next conversation). */
        public boolean answers() {
            return this != NEEDS_MORE_INVESTIGATION;
        }
    }

    /** What the agent brings. */
    public record Record(String sessionId, String pain, Long version, String kind, String answering,
                         String questionKey, List<String> sourceQuotes, String statement, String language,
                         List<String> evidence, String note, List<String> causedBy, String requestId) {
    }

    /** The answer, as recorded. */
    public record Answer(String ref, String kind, String state, String pain, long version, String session,
                         Integer turn, String turnRef, String answering, String moveKind, String suggestion,
                         String questionKey, Map<String, Object> focus, List<String> quotes, String note,
                         List<String> causedBy, String result, boolean replayed, String next) {
    }

    private final PainRegister register;
    private final PainRevisions revisions;
    private final SpokenWords spokenWords;
    private final JdbcTemplate jdbc;
    private final AuditService audit;
    private final ObjectMapper json;
    private final Clock clock;
    private final ObjectProvider<AgentSessionService> sessions;

    public MoveAnswers(PainRegister register, PainRevisions revisions, SpokenWords spokenWords, JdbcTemplate jdbc,
                       AuditService audit, ObjectMapper json, Clock clock,
                       ObjectProvider<AgentSessionService> sessions) {
        this.register = register;
        this.revisions = revisions;
        this.spokenWords = spokenWords;
        this.jdbc = jdbc;
        this.audit = audit;
        this.json = json;
        this.clock = clock;
        this.sessions = sessions;
    }

    @Transactional
    public Answer record(Record r, CallerIdentity caller) {
        var kind = kindOf(r.kind());
        if (r.pain() == null || r.pain().isBlank()) {
            throw new IllegalArgumentException("Name the pain the move asked about: its PAIN- reference.");
        }
        var painRef = r.pain().strip().toUpperCase(Locale.ROOT);
        if (!caller.hasScope(CallerIdentity.SCOPE_PROPOSE)) {
            audit.recordDenied(caller, ACTION_ANSWER_RECORDED, OBJECT_MOVE_ANSWER, null, painRef, r.version(),
                    Map.of("reason", "missing scope " + CallerIdentity.SCOPE_PROPOSE));
            throw new NotAuthorizedException("Caller lacks the %s scope.".formatted(CallerIdentity.SCOPE_PROPOSE));
        }
        var session = spokenWords.heldSession(r.sessionId(), "An answer to a move", caller);
        var requestId = r.requestId() == null || r.requestId().isBlank() ? null : r.requestId().strip();
        var requestHash = requestId == null ? null : PainRevisions.hash("record_answer", painRef, r.version(),
                kind.name(), r.answering(), r.questionKey(), r.sourceQuotes(), r.statement(), r.language(),
                r.evidence(), r.note(), r.causedBy());
        if (requestId != null) {
            var replay = replayed(session.getPublicId(), requestId, requestHash);
            if (replay != null) {
                return replay;
            }
        }
        var quotes = quotes(r.sourceQuotes());
        var words = new LinkedHashSet<String>(quotes);
        if (kind == Kind.REVISES || kind == Kind.REFINES) {
            if (r.statement() == null || r.statement().isBlank()) {
                throw new RefusedException("STATEMENT_REQUIRED", 422, kind + " proposes the pain's next wording: send "
                        + "the statement, in the expert's words.", "Send statement and language.", "statement");
            }
            words.add(r.statement().strip());
        }
        if (kind.awaitsPerson() && (r.note() == null || r.note().isBlank())) {
            throw new RefusedException("NOTE_REQUIRED", 422, kind + " names what the expert raised: send note (the "
                    + (kind == Kind.NEW_FACET ? "facet" : "uncertainty") + ", in a few words of yours).",
                    "Send note.", "note");
        }
        spokenWords.requireSpoken(session, words);
        var answered = revisions.requireAnswering(session, r.answering(), painRef,
                r.questionKey() == null || r.questionKey().isBlank() ? null : r.questionKey().strip());
        var spokenIn = revisions.spokenIn(session, List.copyOf(words), answered);
        var suggestion = answered.suggestion();
        var causes = new ArrayList<>(revisions.causes(r.causedBy(), painRef));
        if (suggestion != null && !causes.contains(suggestion) && causes.size() < PainRevisions.MOST_CAUSES) {
            causes.add(0, suggestion);
        }

        var versions = register.versions(painRef, caller);
        var pain = versions.getFirst().getPain();
        var held = r.version() == null
                ? (kind == Kind.REVISES || kind == Kind.REFINES
                ? versions.stream().filter(v -> v.getState() == LifecycleState.PROPOSED).findFirst()
                        .or(() -> versions.stream().filter(v -> v.getState() == LifecycleState.CONFIRMED).findFirst())
                : versions.stream().filter(v -> v.getState() == LifecycleState.CONFIRMED).findFirst()
                        .or(() -> versions.stream().filter(v -> v.getState() == LifecycleState.PROPOSED).findFirst()))
                .orElse(null)
                : versions.stream().filter(v -> v.getVersion() == r.version()).findFirst().orElse(null);
        if (held == null || (held.getState() != LifecycleState.CONFIRMED
                && held.getState() != LifecycleState.PROPOSED)) {
            throw new RefusedException("ANSWER_NOT_CURRENT", 409, held == null
                    ? "%s has no version %s.".formatted(pain.getPublicId(), r.version())
                    : "%s version %d is %s: not the pain's current hypothesis.".formatted(pain.getPublicId(),
                    held.getVersion(), held.getState()), "Answer about the version in force, or the pending one.",
                    "version");
        }

        var version = held.getVersion();
        String result = null;
        switch (kind) {
            case REVISES, REFINES -> {
                var rev = revisions.revise(new PainRevisions.Revise(session.getPublicId(), painRef, held.getVersion(),
                        kind == Kind.REVISES ? "REVISION" : "REFINEMENT", r.statement(), r.language(), quotes,
                        r.answering(), causes), caller);
                result = rev.pain() + "@" + rev.version();
            }
            case REAFFIRMS -> {
                var pra = revisions.reaffirm(new PainRevisions.Reaffirm(session.getPublicId(), painRef,
                        held.getVersion(), quotes, r.evidence(), r.answering(), causes), caller);
                result = pra.ref();
            }
            default -> {
            }
        }
        var state = kind.awaitsPerson() ? "PROPOSED" : "RECORDED";
        var note = r.note() == null || r.note().isBlank() ? null : r.note().strip();
        if (note != null && note.length() > 600) {
            throw new IllegalArgumentException("The note is a few words naming what was raised: at most 600 characters.");
        }
        var id = UUID.randomUUID();
        var ref = "ANS-%08d".formatted(jdbc.queryForObject("select nextval('move_answer_public_id_seq')", Long.class));
        var now = clock.instant();
        var focus = answered.focus();
        jdbc.update("""
                        insert into move_answer (id, public_id, session_id, session_public_id, pain_id, pain_public_id,
                            pain_version, kind, state, answering, answering_event_sequence, move_kind, suggestion_ref,
                            question_key, focus, quotes, note, caused_by, result_ref, turn_sequence, turn_ref,
                            request_id, request_hash, recorded_by, recorded_at, correlation_id)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?::jsonb, ?, ?, ?, ?,
                            ?, ?, ?, ?)""",
                id, ref, session.getId(), session.getPublicId(), pain.getId(), pain.getPublicId(), version,
                kind.name(), state, answered.answering(), answered.sequence(), answered.moveKind(), suggestion,
                answered.questionKey(), json.writeValueAsString(focus), json.writeValueAsString(quotes), note,
                json.writeValueAsString(causes), result, spokenIn.sequence(), spokenIn.ref(), requestId, requestHash,
                caller.subject(), Timestamp.from(now), CorrelationId.current());
        var detail = new LinkedHashMap<String, Object>();
        detail.put("kind", kind.name());
        detail.put("state", state);
        detail.put("pain", pain.getPublicId());
        detail.put("version", version);
        detail.put("session", session.getPublicId());
        detail.put("answering", answered.answering());
        if (suggestion != null) {
            detail.put("suggestion", suggestion);
        }
        if (answered.questionKey() != null) {
            detail.put("questionKey", answered.questionKey());
        }
        detail.put("causedBy", causes);
        if (result != null) {
            detail.put("result", result);
        }
        audit.recordAllowed(caller, ACTION_ANSWER_RECORDED, OBJECT_MOVE_ANSWER, id, ref, version, detail);
        var s = sessions.getIfAvailable();
        if (s != null) {
            var payload = new LinkedHashMap<String, Object>();
            payload.put("action", ACTION_ANSWER_RECORDED);
            payload.put("publicId", ref);
            payload.put("ref", ref);
            payload.put("kind", kind.name());
            payload.put("pain", pain.getPublicId());
            payload.put("version", version);
            payload.put("answering", answered.answering());
            if (result != null) {
                payload.put("result", result);
            }
            payload.put("note", "an answer to a move: it confirms nothing");
            s.pushGovernanceAction(session.getPublicId(), payload, state, List.of(ref));
        }
        return new Answer(ref, kind.name(), state, pain.getPublicId(), version, session.getPublicId(),
                spokenIn.sequence(), spokenIn.ref(), answered.answering(), answered.moveKind(), suggestion,
                answered.questionKey(), focus, quotes, note, List.copyOf(causes), result, false,
                next(kind, ref, pain.getPublicId(), version, answered.answering(), result));
    }

    private static String next(Kind kind, String ref, String pain, long version, String answering, String result) {
        return switch (kind) {
            case REVISES, REFINES -> "%s links the expert's answer to %s: %s is PROPOSED; a person with authority over "
                    + "the area decides it. Do not say it is confirmed.".formatted(ref, answering, result);
            case REAFFIRMS -> "%s links the expert's answer to %s: %s records them holding %s version %d; the pain is "
                    + "unchanged.".formatted(ref, answering, result, pain, version);
            case NEW_UNCERTAINTY, NEW_FACET -> ("%s records what the expert raised, answering %s, as a proposal "
                    + "awaiting a person: it is no finding and changes nothing on %s. Do not present it as "
                    + "established.").formatted(ref, answering, pain);
            case NEEDS_MORE_INVESTIGATION -> ("%s records that the expert could not answer %s yet. It is not an "
                    + "answer: the question may be asked again in a later conversation.").formatted(ref, answering);
        };
    }

    private Answer replayed(String session, String requestId, String requestHash) {
        var rows = jdbc.queryForList("""
                        select public_id, kind, state, pain_public_id, pain_version, session_public_id, turn_sequence,
                               turn_ref, answering, move_kind, suggestion_ref, question_key, focus::text as focus,
                               quotes::text as quotes, note, caused_by::text as caused_by, result_ref, request_hash
                        from move_answer where session_public_id = ? and request_id = ?""", session, requestId);
        if (rows.isEmpty()) {
            return null;
        }
        var row = rows.getFirst();
        if (!requestHash.equals(row.get("request_hash"))) {
            throw new RefusedException(PainRevisions.REQUEST_ID_REUSED, 409, ("requestId %s already recorded %s with "
                    + "other content in %s.").formatted(requestId, row.get("public_id"), session),
                    "Use a new requestId for a different answer; resend the same content to get the same record.",
                    "requestId");
        }
        var ref = (String) row.get("public_id");
        @SuppressWarnings("unchecked")
        Map<String, Object> focus = row.get("focus") == null ? Map.of()
                : json.readValue(String.valueOf(row.get("focus")), Map.class);
        return new Answer(ref, (String) row.get("kind"), (String) row.get("state"), (String) row.get("pain_public_id"),
                ((Number) row.get("pain_version")).longValue(), (String) row.get("session_public_id"),
                row.get("turn_sequence") == null ? null : ((Number) row.get("turn_sequence")).intValue(),
                (String) row.get("turn_ref"), (String) row.get("answering"), (String) row.get("move_kind"),
                (String) row.get("suggestion_ref"), (String) row.get("question_key"), focus,
                strings(row.get("quotes")), (String) row.get("note"), strings(row.get("caused_by")),
                (String) row.get("result_ref"), true,
                "Already recorded: " + ref + " (the same requestId and content); nothing new was written.");
    }

    @SuppressWarnings("unchecked")
    private List<String> strings(Object text) {
        return text == null ? List.of()
                : ((List<Object>) json.readValue(String.valueOf(text), List.class)).stream().map(String::valueOf)
                .toList();
    }

    private static Kind kindOf(String kind) {
        try {
            return Kind.valueOf(kind == null ? "" : kind.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            throw new RefusedException("ANSWER_KIND", 422, "An answer is REVISES, REFINES, REAFFIRMS, NEW_UNCERTAINTY, "
                    + "NEW_FACET or NEEDS_MORE_INVESTIGATION, not " + kind + ".", "Send one of the six kinds.", "kind");
        }
    }

    private static List<String> quotes(List<String> given) {
        var out = given == null ? List.<String>of() : given.stream().filter(q -> q != null && !q.isBlank())
                .map(String::strip).distinct().toList();
        if (out.isEmpty()) {
            throw new RefusedException("SOURCE_QUOTES_REQUIRED", 422, "The expert's answer is recorded in their own "
                    + "words: at least one quote, verbatim from a turn of this session synced after the move.",
                    "Send sourceQuotes, as the expert said them.", "sourceQuotes");
        }
        return out;
    }

    /**
     * What closes a question for a pain across conversations (ADR-103 part A; audit A-7, B-7): for each suggestion of
     * the pain, whether an answer was recorded on it in any conversation (a revision, refinement or reaffirmation
     * naming it, an AFFIRMED or DECLINED outcome — never NOT_HEARD — or an answer of a kind that answers), and the
     * question keys answered by a NEW_UNCERTAINTY or NEW_FACET (the suggestion stays open, that question does not).
     */
    public record Answered(java.util.Set<String> suggestions, java.util.Set<String> questionKeys) {

        public static final Answered NONE = new Answered(java.util.Set.of(), java.util.Set.of());
    }

    /** What was answered about these pains, in any conversation. Never fails: what was not read closes nothing. */
    @Transactional(readOnly = true)
    public Answered answeredFor(java.util.Collection<String> painRefs) {
        if (painRefs == null || painRefs.isEmpty()) {
            return Answered.NONE;
        }
        var pains = painRefs.toArray(String[]::new);
        var suggestions = new java.util.HashSet<String>();
        var keys = new java.util.HashSet<String>();
        jdbc.query("""
                        select c.ref from (
                            select caused_by from pain_version_cause where pain_public_id = any(?)
                            union all
                            select caused_by from pain_reaffirmation where pain_public_id = any(?)) a,
                        lateral jsonb_array_elements_text(a.caused_by) c(ref)
                        where c.ref like 'SUG-%'""",
                rs -> {
                    suggestions.add(rs.getString(1));
                }, pains, pains);
        jdbc.query("""
                        select a.suggestion_ref, a.question_key, a.kind from move_answer a
                        where a.pain_public_id = any(?) and a.kind <> 'NEEDS_MORE_INVESTIGATION'""",
                rs -> {
                    var kind = Kind.valueOf(rs.getString(3));
                    if (kind.routed() && rs.getString(1) != null) {
                        suggestions.add(rs.getString(1));
                    }
                    if (rs.getString(2) != null) {
                        keys.add(rs.getString(2));
                    }
                }, (Object) pains);
        return new Answered(suggestions, keys);
    }

    /** Of these suggestions, those with an AFFIRMED or DECLINED outcome in any conversation; NOT_HEARD is no answer. */
    @Transactional(readOnly = true)
    public java.util.Set<String> outcomeAnswered(java.util.Collection<String> suggestionRefs) {
        var out = new java.util.HashSet<String>();
        if (suggestionRefs == null || suggestionRefs.isEmpty()) {
            return out;
        }
        jdbc.query("""
                        select distinct s.public_id from helix_suggestion_outcome o
                        join helix_suggestion s on s.id = o.suggestion_id
                        where s.public_id = any(?) and o.outcome in ('AFFIRMED', 'DECLINED')""",
                rs -> {
                    out.add(rs.getString(1));
                }, (Object) suggestionRefs.toArray(String[]::new));
        return out;
    }
}
