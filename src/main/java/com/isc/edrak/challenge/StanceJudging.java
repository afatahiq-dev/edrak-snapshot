package com.isc.edrak.challenge;

import com.isc.edrak.aspectauthority.gate.ConstitutionalGateProperties;
import com.isc.edrak.challenge.EvidenceStance.Basis;
import com.isc.edrak.challenge.EvidenceStance.Stance;
import com.isc.edrak.common.Classification;
import com.isc.edrak.pain.AdvisorDisclosure;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * Asks the evidence judge about the records a challenge's memory check found related, after the check commits, on
 * its own single thread (ADR-102 part B): the landing never waits for it, and a judge that is off, not configured,
 * slow or out of shape leaves the assessment with its rule stances only.
 *
 * <p>What may be shown is decided here, as {@code ConstitutionalGate} decides it for its advisor: nothing above the
 * advice ceiling ({@code edrak.capability-authority.gate.advice-ceiling}, default INTERNAL) — neither the assessment
 * nor any record — and the pain's statement only when Article 11 lets it go to the external advisor now
 * ({@link AdvisorDisclosure#mayBeWeighed}); otherwise the judge is not asked at all. Never a person, a session or a
 * quote. Every judgement is recorded ADVISORY ({@link EvidenceStances#recordJudged}).
 *
 * <p>Nothing is lost to the in-memory queue: an attempt that does not end in an answer is audited
 * ({@value EvidenceStances#ACTION_NOT_JUDGED}, with its outcome), and a timed sweep ({@link #sweep}) submits again each
 * assessment in a judged area that has no answer on the record ({@value EvidenceStances#ACTION_JUDGED}) and fewer than
 * {@code edrak.evidence-stance.max-attempts} such attempts — so a restart that drops the queue, or an assessment read
 * before it was visible, is judged later, and a model that keeps failing is asked a bounded number of times.
 * ({@code ChallengeChecks.check} submits after {@code ChallengeAssessments.assess} returns; assess writes in its own
 * REQUIRES_NEW transaction, committed by then, even when the check runs in an AFTER_COMMIT listener.)
 */
@Component
public class StanceJudging implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(StanceJudging.class);

    /** The system identity that records the model's stances. */
    public static final String JUDGED_BY = "edrakqi-evidence-judge";
    /** How many characters of a record's content the judge is shown. */
    static final int CONTENT_SHOWN = 600;

    /** What one judging did. */
    public enum Outcome {
        /** The judge answered; its stances are recorded, advisory. */
        JUDGED,
        /** EDRAK_EVIDENCE_STANCE_MODEL is off, or the area is not listed. */
        OFF,
        /** The assessment is above the advice ceiling. */
        ABOVE_CEILING,
        /** Article 11 does not let the pain's statement go now. */
        NOT_DISCLOSABLE,
        /** No related knowledge record within the ceiling. */
        NOTHING_TO_JUDGE,
        /** The judge already answered on this assessment: it is asked once. */
        ALREADY_JUDGED,
        /** The judge could not answer (busy, slow, failing, out of shape): an attempt. */
        UNANSWERED,
        /** No model is configured: nobody was asked, so no attempt is spent; it stays due until one is. */
        NO_JUDGE,
        /** No such assessment. */
        UNKNOWN
    }

    public record Judging(Outcome outcome, String detail, List<String> recorded) {

        public Judging {
            recorded = recorded == null ? List.of() : List.copyOf(recorded);
        }

        static Judging not(Outcome outcome, String detail) {
            return new Judging(outcome, detail, List.of());
        }
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final EvidenceStances stances;
    private final EvidenceJudge judge;
    private final EvidenceStanceProperties properties;
    private final ObjectProvider<ConstitutionalGateProperties> gate;
    private final ObjectProvider<AdvisorDisclosure> disclosure;
    /** What waits on the judging thread: a sweep does not queue it twice. */
    private final java.util.Set<String> queued = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        var t = new Thread(r, "edrak-evidence-stance");
        t.setDaemon(true);
        return t;
    });

    public StanceJudging(JdbcTemplate jdbc, ObjectMapper json, EvidenceStances stances, EvidenceJudge judge,
                         EvidenceStanceProperties properties, ObjectProvider<ConstitutionalGateProperties> gate,
                         ObjectProvider<AdvisorDisclosure> disclosure) {
        this.jdbc = jdbc;
        this.json = json;
        this.stances = stances;
        this.judge = judge;
        this.properties = properties;
        this.gate = gate;
        this.disclosure = disclosure;
    }

    /** The outcomes that count as an attempt toward {@code max-attempts}: the judge was due and gave no answer. */
    private static final java.util.Set<Outcome> ATTEMPTS = java.util.EnumSet.of(Outcome.ABOVE_CEILING,
            Outcome.NOT_DISCLOSABLE, Outcome.NOTHING_TO_JUDGE, Outcome.UNANSWERED);

    /** Submits again what is due ({@link #due}); on its own schedule, never on the landing's thread. */
    @Scheduled(fixedDelayString = "${edrak.evidence-stance.sweep-interval:PT15M}",
            initialDelayString = "${edrak.evidence-stance.sweep-initial-delay:PT2M}")
    public void sweep() {
        try {
            reassessRecallFailures();
        } catch (RuntimeException failed) {
            log.warn("The recall re-check did not run: {}", failed.getMessage());
        }
        try {
            due().forEach(this::submit);
        } catch (RuntimeException failed) {
            log.warn("The evidence-stance sweep did not run: {}", failed.getMessage());
        }
    }

    private ObjectProvider<ChallengeAssessments> assessments;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAssessments(ObjectProvider<ChallengeAssessments> assessments) {
        this.assessments = assessments;
    }

    /**
     * ADR-103 E (A-12): each check whose recall failed is run again, whatever the model switch says (recall is not the
     * model); a check that now succeeds is then due to the judge like any other. Returns the refs re-checked
     * successfully.
     */
    public List<String> reassessRecallFailures() {
        var source = assessments == null ? null : assessments.getIfAvailable();
        if (source == null) {
            return List.of();
        }
        var done = new ArrayList<String>();
        for (var ref : source.recallFailed()) {
            try {
                source.reassess(ref).filter(a -> !a.recallFailed()).ifPresent(a -> done.add(a.ref()));
            } catch (RuntimeException failed) {
                log.warn("{}: the failed recall was not run again: {}", ref, failed.getMessage());
            }
        }
        return done;
    }

    /**
     * The assessments the judge is due on: in a judged area, with a related knowledge record that only the rule has
     * spoken to, no answer on the record and fewer than {@code max-attempts} attempts; oldest first, at most
     * {@code sweep-cap}. Empty with the switch off.
     */
    public List<String> due() {
        if (!properties.model()) {
            return List.of();
        }
        return jdbc.queryForList("""
                        select a.public_id from challenge_assessment a
                         where (cardinality(?::text[]) = 0 or lower(a.area_code) = any(?::text[]))
                           and exists (select 1 from evidence_stance s where s.assessment_id = a.id
                                          and s.basis = 'RULE' and s.stance = 'INCONCLUSIVE'
                                          and s.item_kind = 'KNOWLEDGE' and s.superseded_by is null)
                           and not exists (select 1 from audit_event e where e.object_public_id = a.public_id
                                              and e.action = ?)
                           and (select count(*) from audit_event e where e.object_public_id = a.public_id
                                   and e.action = ?) < ?
                         order by a.created_at, a.public_id limit ?""", String.class,
                properties.areas().toArray(String[]::new), properties.areas().toArray(String[]::new),
                EvidenceStances.ACTION_JUDGED, EvidenceStances.ACTION_NOT_JUDGED, properties.maxAttempts(),
                properties.sweepCap());
    }

    /** Judges the assessment later, on the judging thread; never throws, never waits. */
    public void submit(String assessmentRef) {
        if (!properties.model() || assessmentRef == null || !queued.add(assessmentRef)) {
            return;
        }
        try {
            worker.execute(() -> {
                queued.remove(assessmentRef);
                try {
                    var done = judge(assessmentRef);
                    log.debug("{}: evidence judged: {} {}", assessmentRef, done.outcome(), done.detail());
                } catch (RuntimeException failed) {
                    log.warn("{}: the evidence was not judged: {}", assessmentRef, failed.getMessage());
                }
            });
        } catch (RejectedExecutionException closing) {
            queued.remove(assessmentRef);
            log.debug("{}: the judging thread is closed; the assessment keeps its rule stances", assessmentRef);
        }
    }

    private record Row(String ref, String area, String painRef, long painVersion, String suggestionRef,
                       String suggestionKind, Classification classification, String suggestionText,
                       String suggestionDetail) {
    }

    /**
     * Judges one assessment now, on the caller's thread. What a test, and the judging thread, call. An attempt that is
     * due and ends without an answer is audited, so the sweep can bound how often it is made.
     */
    public Judging judge(String assessmentRef) {
        var done = attempt(assessmentRef);
        if (ATTEMPTS.contains(done.outcome())) {
            var detail = new LinkedHashMap<String, Object>();
            detail.put("outcome", done.outcome().name());
            if (done.detail() != null) {
                detail.put("detail", done.detail());
            }
            stances.recordNotJudged(assessmentRef, detail);
        }
        return done;
    }

    private Judging attempt(String assessmentRef) {
        var rows = jdbc.query("""
                        select a.public_id, a.area_code, a.pain_ref, a.pain_version, a.suggestion_ref,
                               a.suggestion_kind, a.classification, s.text, s.detail::text
                          from challenge_assessment a join helix_suggestion s on s.id = a.suggestion_id
                         where a.public_id = ?""",
                (rs, n) -> new Row(rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getString(5),
                        rs.getString(6), classification(rs.getString(7)), rs.getString(8), rs.getString(9)),
                assessmentRef);
        if (rows.isEmpty()) {
            return Judging.not(Outcome.UNKNOWN, assessmentRef);
        }
        var a = rows.getFirst();
        if (!properties.judgesIn(List.of(a.area()))) {
            return Judging.not(Outcome.OFF, a.area());
        }
        var gateProperties = gate.getIfAvailable();
        var ceiling = gateProperties == null ? Classification.INTERNAL : gateProperties.adviceCeiling();
        if (!ceiling.isAtLeastAsSensitiveAs(a.classification())) {
            return Judging.not(Outcome.ABOVE_CEILING, a.classification() + " above " + ceiling);
        }
        var pain = jdbc.query("""
                        select v.statement, v.state, v.classification from pain p join pain_version v on v.pain_id = p.id
                         where p.public_id = ? and v.version = ?""",
                (rs, n) -> new String[]{rs.getString(1), rs.getString(2), rs.getString(3)}, a.painRef(),
                a.painVersion());
        if (pain.isEmpty() || !ceiling.isAtLeastAsSensitiveAs(classification(pain.getFirst()[2]))) {
            return Judging.not(Outcome.ABOVE_CEILING, "the pain version");
        }
        var article11 = disclosure.getIfAvailable();
        if (article11 == null || !article11.mayBeWeighed(a.painRef(), "CONFIRMED".equals(pain.getFirst()[1]))) {
            return Judging.not(Outcome.NOT_DISCLOSABLE, a.painRef());
        }

        // Asked once per assessment: its answer is on the record (EVIDENCE_STANCE_JUDGED), whatever it judged.
        var answered = jdbc.queryForObject("select count(*) from audit_event where action = ? and object_public_id = ?",
                Long.class, EvidenceStances.ACTION_JUDGED, a.ref());
        if (answered != null && answered > 0) {
            return Judging.not(Outcome.ALREADY_JUDGED, a.ref());
        }
        // The records recall returned and no rule decided, not yet judged by the model.
        var held = stances.ofAssessments(List.of(a.ref())).getOrDefault(a.ref(), List.of());
        var judged = new HashSet<String>();
        held.stream().filter(s -> s.basis() == Basis.MODEL).forEach(s -> judged.add(s.itemRef()));
        var shown = new LinkedHashMap<String, EvidenceJudge.Shown>();
        var classifications = new LinkedHashMap<String, Classification>();
        for (var s : held) {
            if (shown.size() >= properties.mostRecords()) {
                break;
            }
            if (s.basis() != Basis.RULE || s.stance() != Stance.INCONCLUSIVE
                    || !EvidenceStance.ITEM_KNOWLEDGE.equals(s.itemKind()) || judged.contains(s.itemRef())
                    || shown.containsKey(s.itemRef()) || !ceiling.isAtLeastAsSensitiveAs(s.classification())) {
                continue;
            }
            var record = knowledge(s.itemRef(), s.itemVersion());
            if (record == null || !ceiling.isAtLeastAsSensitiveAs(record.classification())) {
                continue;
            }
            shown.put(s.itemRef(), record.shown());
            classifications.put(s.itemRef(), record.classification());
        }
        if (shown.isEmpty()) {
            return Judging.not(Outcome.NOTHING_TO_JUDGE, a.ref());
        }
        var hypotheses = new ArrayList<EvidenceJudge.Hypothesis>();
        hypotheses.add(new EvidenceJudge.Hypothesis(EvidenceJudge.PAIN,
                EvidenceStance.painHypothesis(a.painRef(), a.painVersion()), EvidenceStance.TOWARD_PAIN,
                pain.getFirst()[0], null));
        if ("CHALLENGE".equals(a.suggestionKind()) || "ALTERNATIVE".equals(a.suggestionKind())) {
            hypotheses.add(new EvidenceJudge.Hypothesis(EvidenceJudge.SUGGESTION, a.suggestionRef(),
                    a.suggestionKind(), a.suggestionText(), because(a)));
        }
        var answer = judge.judge(new EvidenceJudge.Ask(a.ref(), a.area(), hypotheses, List.copyOf(shown.values())));
        if (answer != null && answer.outcome() == EvidenceJudge.Outcome.UNAVAILABLE && answer.model() == null) {
            return Judging.not(Outcome.NO_JUDGE, a.ref());
        }
        if (answer == null || answer.outcome() != EvidenceJudge.Outcome.JUDGED) {
            return Judging.not(Outcome.UNANSWERED, answer == null ? "no answer" : answer.outcome().name());
        }
        var recorded = stances.recordJudged(a.ref(), answer, hypotheses, shown, classifications);
        return new Judging(Outcome.JUDGED, answer.model(), recorded);
    }

    private record Knowledge(EvidenceJudge.Shown shown, Classification classification) {
    }

    /** The record's confirmed version (the one recall returned, else the latest confirmed): title, first content. */
    private Knowledge knowledge(String ref, Long version) {
        var rows = jdbc.query("""
                        select v.version, v.title, v.content, v.classification from knowledge_entry e
                        join knowledge_version v on v.knowledge_id = e.id
                        where e.public_id = ? and v.state = 'CONFIRMED' and (?::bigint is null or v.version = ?)
                        order by v.version desc limit 1""",
                (rs, n) -> {
                    var content = rs.getString(3) == null ? "" : rs.getString(3);
                    content = content.length() <= CONTENT_SHOWN ? content : content.substring(0, CONTENT_SHOWN);
                    return new Knowledge(new EvidenceJudge.Shown(ref, rs.getLong(1), rs.getString(2), content),
                            classification(rs.getString(4)));
                }, ref, version, version);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    @SuppressWarnings("unchecked")
    private String because(Row a) {
        try {
            var detail = a.suggestionDetail() == null ? Map.of() : json.readValue(a.suggestionDetail(), Map.class);
            var key = "CHALLENGE".equals(a.suggestionKind()) ? "evidence" : "why";
            return detail.get(key) instanceof String said && !said.isBlank() ? said.strip() : null;
        } catch (RuntimeException unreadable) {
            return null;
        }
    }

    private static Classification classification(String said) {
        try {
            return said == null ? Classification.RESTRICTED : Classification.valueOf(said);
        } catch (IllegalArgumentException unknown) {
            return Classification.RESTRICTED;
        }
    }

    @Override
    public void destroy() {
        worker.shutdownNow();
    }
}
