package com.isc.edrak.challenge;

import com.isc.edrak.challenge.EvidenceStance.Basis;
import com.isc.edrak.challenge.EvidenceStance.Stance;
import com.isc.edrak.challenge.EvidenceStance.Validation;
import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.AuthorityService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.security.ActorType;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The stances of evidence toward hypotheses (ADR-102 part B; V163): written by rule with each challenge assessment,
 * by a model afterwards (advisory), and by a person with authority over the area, who also validates or rejects what
 * the model said. Only validated stances count in a conclusion ({@link #effective}); a model's stance still advisory is
 * counted apart, as something to ask about.
 *
 * <p>Validation reuses the authority that confirms knowledge: {@link AuthorityService#canValidate} over the
 * assessment's area. An agent never records, validates or rejects a stance. No standing rule applies to a stance (the
 * owner's standing rules are knowledge-only), so none validates one.
 */
@Service
public class EvidenceStances {

    public static final String OBJECT = "EVIDENCE_STANCE";
    public static final String ACTION_JUDGED = "EVIDENCE_STANCE_JUDGED";
    /** The judge was due on an assessment and gave no answer (its outcome in the detail): one attempt. */
    public static final String ACTION_NOT_JUDGED = "EVIDENCE_STANCE_NOT_JUDGED";
    public static final String ACTION_VALIDATED = "EVIDENCE_STANCE_VALIDATED";
    public static final String ACTION_REJECTED = "EVIDENCE_STANCE_REJECTED";
    public static final String ACTION_RECORDED = "EVIDENCE_STANCE_RECORDED";

    /** Who a rule stance is validated by. */
    public static final String RULE_VALIDATOR = "RULE:" + ChallengeAssessments.CHECKED_BY;

    private static final Pattern RECORD = Pattern.compile("^(KN|EXP)-[0-9]{8}$");
    private static final Pattern FACET = Pattern.compile("^[A-Za-z0-9_.:-]{1,64}$");

    // =========================================================================
    // shapes
    // =========================================================================

    /** How many (item, hypothesis) pairs take each stance. */
    public record Tally(int supporting, int contradicting, int inconclusive, int missing) {

        public static final Tally NONE = new Tally(0, 0, 0, 0);

        Tally plus(Stance s) {
            return switch (s) {
                case SUPPORTING -> new Tally(supporting + 1, contradicting, inconclusive, missing);
                case CONTRADICTING -> new Tally(supporting, contradicting + 1, inconclusive, missing);
                case INCONCLUSIVE -> new Tally(supporting, contradicting, inconclusive + 1, missing);
                case MISSING -> new Tally(supporting, contradicting, inconclusive, missing + 1);
            };
        }

        /** {@code C1 S0 I2 M1}: codes for a chain summary. */
        public String codes() {
            return "C" + contradicting + " S" + supporting + " I" + inconclusive + " M" + missing;
        }
    }

    /**
     * What an assessment's evidence comes to: the validated tally (what may be concluded), the advisory one (what a
     * model said and no person has decided: what to ask about), and every stance.
     */
    public record Evidence(Tally validated, Tally advisory, List<EvidenceStance> stances) {

        public static final Evidence NONE = new Evidence(Tally.NONE, Tally.NONE, List.of());

        public Evidence {
            stances = stances == null ? List.of() : List.copyOf(stances);
        }

        /** Of these stances. */
        public static Evidence of(Collection<EvidenceStance> stances) {
            var effective = effective(stances);
            var validated = Tally.NONE;
            for (var s : effective.values()) {
                validated = validated.plus(s.stance());
            }
            var advisory = Tally.NONE;
            for (var s : undecided(stances, effective).values()) {
                advisory = advisory.plus(s.stance());
            }
            return new Evidence(validated, advisory, List.copyOf(stances));
        }

        /** The same, with each stance above {@code ceiling} left out and the tallies counted again. */
        public Evidence within(Classification ceiling) {
            return of(stances.stream().filter(s -> ceiling.isAtLeastAsSensitiveAs(s.classification())).toList());
        }

        /** The items whose validated stance toward {@code towardRef} is {@code stance}, in the order first recorded. */
        public List<String> validatedRefs(String towardRef, Stance stance) {
            return effective(stances).values().stream()
                    .filter(s -> s.towardRef().equals(towardRef) && s.stance() == stance)
                    .sorted(Comparator.comparing(EvidenceStance::createdAt).thenComparing(EvidenceStance::ref))
                    .map(EvidenceStance::itemRef).distinct().toList();
        }

        /** The model's stances toward {@code towardRef} still advisory and undecided: things to ask about. */
        public List<EvidenceStance> advisoryToward(String towardRef) {
            return undecided(stances, effective(stances)).values().stream()
                    .filter(s -> s.towardRef().equals(towardRef))
                    .sorted(Comparator.comparing(EvidenceStance::createdAt).thenComparing(EvidenceStance::ref))
                    .toList();
        }
    }

    /** One hypothesis about a pain version and the evidence toward it (see {@link #forPain}). */
    public record Hypothesis(String ref, String kind, String suggestionRef, String assessmentRef, Tally validated,
                             Tally advisory, List<EvidenceStance> stances) {
    }

    /** The hypotheses about one pain version, the pain's own first (see {@link #forPain}). */
    public record PainEvidence(String painRef, long painVersion, List<Hypothesis> hypotheses) {
    }

    /** A stance to write: what a rule, the model or a person says. */
    record NewStance(String towardRef, String towardKind, String itemKind, String itemRef, Long itemVersion,
                     Stance stance, Basis basis, Double confidence, StanceReason reason,
                     Map<String, Object> provenance, Validation validation, String validatedVia, String validatedBy,
                     String validationReason, String recordedBy, Classification classification) {
    }

    /**
     * What the rules read: the assessment as the check sorted it.
     *
     * @param ownGround the pain's own ground (ADR-103 E, A-4): the pain, its experience, and the records its versions,
     *                  reaffirmations and experience cite. A recorded contradiction is the pain's business only when
     *                  it involves one of these
     */
    record RuleInput(String painRef, long painVersion, String suggestionRef, String suggestionKind,
                     String recallQueryId, String experienceRef, Classification classification,
                     List<Map<String, Object>> contradicting, List<Map<String, Object>> related,
                     List<Map<String, Object>> facetsTouched, java.util.Set<String> ownGround) {

        RuleInput {
            ownGround = ownGround == null ? java.util.Set.of() : java.util.Set.copyOf(ownGround);
        }

        /** With no own ground known: no recorded contradiction is the pain's. */
        RuleInput(String painRef, long painVersion, String suggestionRef, String suggestionKind,
                  String recallQueryId, String experienceRef, Classification classification,
                  List<Map<String, Object>> contradicting, List<Map<String, Object>> related,
                  List<Map<String, Object>> facetsTouched) {
            this(painRef, painVersion, suggestionRef, suggestionKind, recallQueryId, experienceRef, classification,
                    contradicting, related, facetsTouched, null);
        }
    }

    /**
     * Whether a recall hit inside a recorded contradiction is the pain's business (ADR-103 E, A-4): the record itself,
     * or the other side of the REL-, is on the pain's own ground. Otherwise the record is disputed on some other ground,
     * and its similarity to Helix's words proves nothing about the pain.
     */
    static boolean involvesOwnGround(Map<String, Object> hit, java.util.Set<String> ownGround) {
        if (hit == null || ownGround == null || ownGround.isEmpty()) {
            return false;
        }
        return (hit.get("ref") != null && ownGround.contains(String.valueOf(hit.get("ref"))))
                || (hit.get("other") != null && ownGround.contains(String.valueOf(hit.get("other"))));
    }

    // =========================================================================
    // the rules (pure)
    // =========================================================================

    /**
     * The rule stances of one assessment, validated by construction:
     * <ul>
     *   <li>each record recall returned inside an open recorded contradiction <b>that involves the pain's own
     *       ground</b> ({@link RuleInput#ownGround}: the record or the REL-'s other side is the pain's, its
     *       experience's or a record its versions cite) is CONTRADICTING toward the pain version, its REL-s gathered.
     *       This keeps ADR-100 §3's meaning — ISC's own memory is disputed on the pain's own ground, which the expert
     *       must answer — and it is counted as contested ground, never as refutation;</li>
     *   <li>a record in an open recorded contradiction with some <em>other</em> record only (ADR-103 E, A-4) is
     *       INCONCLUSIVE toward the pain version, its provenance flagged {@code disputedGround} with the REL-s: recall
     *       found it similar to Helix's words, and that a record is disputed elsewhere proves nothing about the
     *       pain;</li>
     *   <li>each other record recall returned is INCONCLUSIVE toward it (returned, judged by nobody);</li>
     *   <li>each facet the suggestion touches that the readiness shows MISSING is MISSING toward the suggestion.</li>
     * </ul>
     * Silence gives no stance: nothing recall did not return is said to contradict anything.
     */
    static List<NewStance> ruleStances(RuleInput in) {
        var pain = EvidenceStance.painHypothesis(in.painRef(), in.painVersion());
        var out = new ArrayList<NewStance>();
        var against = new LinkedHashMap<String, List<Map<String, Object>>>();
        var elsewhere = new LinkedHashMap<String, List<Map<String, Object>>>();
        for (var h : in.contradicting()) {
            if (h.get("ref") != null) {
                (involvesOwnGround(h, in.ownGround()) ? against : elsewhere)
                        .computeIfAbsent(String.valueOf(h.get("ref")), k -> new ArrayList<>()).add(h);
            }
        }
        // A hit the check already filed as related keeps its REL-: disputed elsewhere.
        for (var h : in.related()) {
            if (h.get("ref") != null && h.get("relationship") != null && !involvesOwnGround(h, in.ownGround())) {
                elsewhere.computeIfAbsent(String.valueOf(h.get("ref")), k -> new ArrayList<>()).add(h);
            }
        }
        for (var e : against.entrySet()) {
            var first = e.getValue().getFirst();
            var provenance = ruleProvenance(in);
            provenance.put("relationships", gathered(e.getValue(), "relationship"));
            provenance.put("others", gathered(e.getValue(), "other"));
            if (elsewhere.containsKey(e.getKey())) {
                // the same record's contradictions that are not the pain's: kept, counted for nothing
                provenance.put("disputedElsewhere", gathered(elsewhere.get(e.getKey()), "relationship"));
            }
            out.add(rule(pain, EvidenceStance.TOWARD_PAIN, kindOf(first), e.getKey(), versionOf(first),
                    Stance.CONTRADICTING, StanceReason.OPEN_RECORDED_CONTRADICTION, provenance,
                    classificationOf(first, in.classification())));
        }
        var seen = new java.util.HashSet<>(against.keySet());
        for (var e : elsewhere.entrySet()) {
            if (!seen.add(e.getKey())) {
                continue;
            }
            var first = e.getValue().getFirst();
            var provenance = ruleProvenance(in);
            provenance.put(EvidenceStance.DISPUTED_GROUND, true);
            provenance.put("relationships", gathered(e.getValue(), "relationship"));
            provenance.put("others", gathered(e.getValue(), "other"));
            out.add(rule(pain, EvidenceStance.TOWARD_PAIN, kindOf(first), e.getKey(), versionOf(first),
                    Stance.INCONCLUSIVE, StanceReason.RECALLED_NOT_JUDGED, provenance,
                    classificationOf(first, in.classification())));
        }
        for (var h : in.related()) {
            if (h.get("ref") == null || !seen.add(String.valueOf(h.get("ref")))) {
                continue;
            }
            out.add(rule(pain, EvidenceStance.TOWARD_PAIN, kindOf(h), String.valueOf(h.get("ref")), versionOf(h),
                    Stance.INCONCLUSIVE, StanceReason.RECALLED_NOT_JUDGED, ruleProvenance(in),
                    classificationOf(h, in.classification())));
        }
        var facets = new java.util.HashSet<String>();
        for (var f : in.facetsTouched()) {
            if (f.get("code") == null || !"MISSING".equals(String.valueOf(f.get("status")))
                    || !facets.add(String.valueOf(f.get("code")))) {
                continue;
            }
            var provenance = ruleProvenance(in);
            provenance.put("experience", in.experienceRef());
            // ADR-103 E (A-5): the words Helix's text shares with the facet, and their share of the facet's.
            if (f.get("matched") != null) {
                provenance.put("matched", f.get("matched"));
            }
            if (f.get("overlap") != null) {
                provenance.put("overlap", f.get("overlap"));
            }
            out.add(rule(in.suggestionRef(), in.suggestionKind(), EvidenceStance.ITEM_FACET,
                    String.valueOf(f.get("code")), null, Stance.MISSING, StanceReason.FACET_MISSING, provenance,
                    in.classification()));
        }
        return out;
    }

    private static List<String> gathered(List<Map<String, Object>> hits, String key) {
        return hits.stream().map(h -> h.get(key)).filter(java.util.Objects::nonNull).map(String::valueOf).distinct()
                .toList();
    }

    private static NewStance rule(String toward, String towardKind, String itemKind, String itemRef, Long itemVersion,
                                  Stance stance, StanceReason reason, Map<String, Object> provenance,
                                  Classification classification) {
        return new NewStance(toward, towardKind, itemKind, itemRef, itemVersion, stance, Basis.RULE, null, reason,
                provenance, Validation.VALIDATED, EvidenceStance.VIA_CONSTRUCTION, RULE_VALIDATOR, null,
                ChallengeAssessments.CHECKED_BY, classification);
    }

    private static LinkedHashMap<String, Object> ruleProvenance(RuleInput in) {
        var p = new LinkedHashMap<String, Object>();
        p.put("rule", ChallengeAssessments.CHECKED_BY);
        if (in.recallQueryId() != null) {
            p.put("recallQueryId", in.recallQueryId());
        }
        return p;
    }

    private static String kindOf(Map<String, Object> hit) {
        var kind = hit.get("kind") == null ? EvidenceStance.ITEM_KNOWLEDGE : String.valueOf(hit.get("kind"));
        return EvidenceStance.ITEM_EXPERIENCE.equals(kind) ? kind : EvidenceStance.ITEM_KNOWLEDGE;
    }

    private static Long versionOf(Map<String, Object> hit) {
        return hit.get("version") instanceof Number n ? n.longValue() : null;
    }

    private static Classification classificationOf(Map<String, Object> hit, Classification fallback) {
        try {
            return hit.get("classification") == null ? fallback
                    : Classification.valueOf(String.valueOf(hit.get("classification")));
        } catch (IllegalArgumentException unknown) {
            return fallback;
        }
    }

    // =========================================================================
    // conclusions (pure)
    // =========================================================================

    /**
     * The validated stance of each (item, hypothesis) pair: the latest stance a person recorded; else a model's stance
     * a person validated; else the rule's. A rejected stance, and one still advisory, decide nothing.
     */
    static Map<String, EvidenceStance> effective(Collection<EvidenceStance> stances) {
        var out = new LinkedHashMap<String, EvidenceStance>();
        stances.stream().filter(EvidenceStance::validated)
                .sorted(Comparator.comparing(EvidenceStances::precedence)
                        .thenComparing(EvidenceStance::createdAt).thenComparing(EvidenceStance::ref))
                .forEach(s -> out.put(s.pair(), s));
        return out;
    }

    /** The validated stance of each (item, hypothesis) pair among these ({@link #effective}), in no set order. */
    public static List<EvidenceStance> effectiveOf(Collection<EvidenceStance> stances) {
        return List.copyOf(effective(stances).values());
    }

    /** Lower first: what a later one overrides. */
    private static int precedence(EvidenceStance s) {
        return switch (s.basis()) {
            case RULE -> 0;
            case MODEL -> 1;
            case PERSON -> 2;
        };
    }

    /**
     * The model's stances still advisory on pairs no person, and no validated model stance, has decided: what may be
     * asked about, never what is established.
     */
    static Map<String, EvidenceStance> undecided(Collection<EvidenceStance> stances,
                                                 Map<String, EvidenceStance> effective) {
        var out = new LinkedHashMap<String, EvidenceStance>();
        for (var s : stances) {
            if (s.basis() != Basis.MODEL || s.validation() != Validation.ADVISORY || s.superseded()) {
                continue;
            }
            var decided = effective.get(s.pair());
            if (decided != null && decided.basis() != Basis.RULE) {
                continue;
            }
            out.putIfAbsent(s.pair(), s);
        }
        return out;
    }

    // =========================================================================
    // the service
    // =========================================================================

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final AuthorityService authority;
    private final AuditService audit;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final HypothesisParties parties;

    public EvidenceStances(JdbcTemplate jdbc, ObjectMapper json, AuthorityService authority, AuditService audit,
                           ApplicationEventPublisher events, Clock clock, HypothesisParties parties) {
        this.jdbc = jdbc;
        this.json = json;
        this.authority = authority;
        this.audit = audit;
        this.events = events;
        this.clock = clock;
        this.parties = parties;
    }

    /** The refusal's code: a person judging evidence toward a hypothesis they proposed or testified to (A-10). */
    public static final String OWN_HYPOTHESIS = "OWN_HYPOTHESIS";

    private static final Pattern PAIN_VERSION = Pattern.compile("^(PAIN-[0-9]{8})@([0-9]+)$");

    /**
     * A person never judges evidence toward a pain version they proposed, or whose testimony it records (ADR-103 E,
     * audit A-10; goal §5.6 "no self-confirmation"): refused 403 with {@value #OWN_HYPOTHESIS}, audited. A suggestion
     * is Helix's; nobody among the people proposed it.
     */
    private void refuseOwnHypothesis(CallerIdentity caller, String action, UUID id, String ref, String towardRef) {
        var m = towardRef == null ? null : PAIN_VERSION.matcher(towardRef);
        if (m == null || !m.matches() || caller == null) {
            return;
        }
        if (parties.ofVersion(m.group(1), Long.parseLong(m.group(2))).contains(caller.subject())) {
            audit.recordDenied(caller, action, OBJECT, id, ref, null,
                    Map.of("reason", OWN_HYPOTHESIS, "toward", towardRef));
            throw new RefusedException(OWN_HYPOTHESIS, 403, "You proposed " + towardRef + ", or it records your "
                    + "testimony: evidence toward it is judged by someone else.",
                    "Ask another person with authority over the area.");
        }
    }

    /** A stance was decided by a person (validated, rejected, or recorded): heard after the commit. */
    public record Decided(String assessmentRef, String stanceRef, Stance stance, String towardRef,
                          Validation validation) {
    }

    /** The row of the assessment a stance belongs to. */
    private record Owner(UUID id, String ref, String area, String painRef, long painVersion, String suggestionRef,
                         String suggestionKind, Classification classification) {
    }

    /** Writes the stances in the caller's transaction (the assessment's own); a pair already written is kept. */
    void write(UUID assessmentId, String assessmentRef, String areaCode, String painRef, long painVersion,
               String suggestionRef, List<NewStance> stances, Instant at) {
        for (var s : stances) {
            insert(assessmentId, assessmentRef, areaCode, painRef, painVersion, suggestionRef, s, at);
        }
    }

    private String insert(UUID assessmentId, String assessmentRef, String areaCode, String painRef, long painVersion,
                          String suggestionRef, NewStance s, Instant at) {
        return insert(nextRef(), assessmentId, assessmentRef, areaCode, painRef, painVersion, suggestionRef, s, at);
    }

    private String insert(String ref, UUID assessmentId, String assessmentRef, String areaCode, String painRef,
                          long painVersion, String suggestionRef, NewStance s, Instant at) {
        var decided = s.validation() != Validation.ADVISORY;
        var n = jdbc.update("""
                        insert into evidence_stance (id, public_id, assessment_id, assessment_ref, area_code, pain_ref,
                            pain_version, suggestion_ref, toward_ref, toward_kind, item_kind, item_ref, item_version,
                            stance, basis, confidence, reason_code, provenance, validation, validated_via,
                            validated_by, validation_reason, validated_at, recorded_by, classification, created_at)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?, ?, ?, ?, ?)
                        on conflict do nothing""",
                UUID.randomUUID(), ref, assessmentId, assessmentRef, areaCode, painRef, painVersion, suggestionRef,
                s.towardRef(), s.towardKind(), s.itemKind(), s.itemRef(), s.itemVersion(), s.stance().name(),
                s.basis().name(), s.confidence(), s.reason().name(), json.writeValueAsString(s.provenance()),
                s.validation().name(), decided ? s.validatedVia() : null, decided ? s.validatedBy() : null,
                decided ? s.validationReason() : null, decided ? Timestamp.from(at) : null, s.recordedBy(),
                s.classification().name(), Timestamp.from(at));
        return n == 0 ? null : ref;
    }

    /**
     * Records a judge's answer on an assessment, each judgement ADVISORY with its provenance; the pairs it already
     * judged are kept. Returns the stances written. Audited once ({@value #ACTION_JUDGED}).
     *
     * @param shown what each record was shown as: its version and the characters of its content
     */
    @Transactional
    public List<String> recordJudged(String assessmentRef, EvidenceJudge.Answer answer, List<EvidenceJudge.Hypothesis>
            hypotheses, Map<String, EvidenceJudge.Shown> shown, Map<String, Classification> classifications) {
        var owner = owner(assessmentRef).orElseThrow(() -> new ChallengeAssessmentNotFoundException(assessmentRef));
        var byKey = new LinkedHashMap<String, EvidenceJudge.Hypothesis>();
        hypotheses.forEach(h -> byKey.put(h.key(), h));
        var at = clock.instant();
        var written = new ArrayList<String>();
        for (var j : answer.judged()) {
            var h = byKey.get(j.toward());
            var record = shown.get(j.record());
            if (h == null || record == null) {
                continue;
            }
            var provenance = new LinkedHashMap<String, Object>();
            provenance.put("model", answer.model());
            provenance.put("promptVersion", answer.promptVersion());
            provenance.put("read", List.of(Map.of("ref", record.ref(), "version", record.version(),
                    "span", List.of(0, record.content() == null ? 0 : record.content().length()))));
            provenance.put("hypotheses", hypotheses.stream().map(EvidenceJudge.Hypothesis::ref).toList());
            var ref = insert(owner.id(), owner.ref(), owner.area(), owner.painRef(), owner.painVersion(),
                    owner.suggestionRef(), new NewStance(h.ref(), h.kind(), EvidenceStance.ITEM_KNOWLEDGE,
                            record.ref(), record.version(), j.stance(), Basis.MODEL, j.confidence(), j.reason(),
                            provenance, Validation.ADVISORY, null, null, null, StanceJudging.JUDGED_BY,
                            classifications.getOrDefault(record.ref(), owner.classification())), at);
            if (ref != null) {
                written.add(ref);
            }
        }
        var detail = new LinkedHashMap<String, Object>();
        detail.put("assessment", owner.ref());
        detail.put("model", answer.model());
        detail.put("promptVersion", answer.promptVersion());
        detail.put("outcome", answer.outcome().name());
        detail.put("recorded", written);
        audit.recordAllowed(CallerIdentity.system(StanceJudging.JUDGED_BY), ACTION_JUDGED, OBJECT, owner.id(),
                owner.ref(), null, detail);
        return written;
    }

    /** One attempt of the judge that ended without an answer ({@value #ACTION_NOT_JUDGED}): what the sweep counts. */
    @Transactional
    public void recordNotJudged(String assessmentRef, Map<String, Object> detail) {
        audit.recordAllowed(CallerIdentity.system(StanceJudging.JUDGED_BY), ACTION_NOT_JUDGED, OBJECT,
                owner(assessmentRef).map(Owner::id).orElse(null), assessmentRef, null, detail);
    }

    // ── a person's acts ──────────────────────────────────────────────────────

    /**
     * A person with authority over the area validates a model's advisory stance: from here it counts.
     *
     * @param reasonCode a {@link StanceReason.Validation} that validates (CONFIRMED_ON_READING when left out)
     */
    @Transactional
    public EvidenceStance validate(String stanceRef, String reasonCode, CallerIdentity caller) {
        var reason = reasonCode == null || reasonCode.isBlank()
                ? StanceReason.Validation.CONFIRMED_ON_READING
                : StanceReason.Validation.of(reasonCode).filter(StanceReason.Validation::validates)
                .orElseThrow(() -> new RefusedException("NOT_A_VALIDATION_REASON", 400,
                        "A stance is validated for CONFIRMED_ON_READING; got " + reasonCode + ".",
                        "Leave the reason out, or reject it with MISREADS_THE_RECORD, WRONG_HYPOTHESIS, NO_BEARING "
                                + "or RECORD_SUPERSEDED.", "reason"));
        return decide(stanceRef, Validation.VALIDATED, reason, ACTION_VALIDATED, caller);
    }

    /** A person with authority over the area rejects a model's advisory stance: it never counts. */
    @Transactional
    public EvidenceStance reject(String stanceRef, String reasonCode, CallerIdentity caller) {
        var reason = StanceReason.Validation.of(reasonCode).filter(r -> !r.validates())
                .orElseThrow(() -> new RefusedException("NOT_A_REJECTION_REASON", 400,
                        "A stance is rejected for MISREADS_THE_RECORD, WRONG_HYPOTHESIS, NO_BEARING or "
                                + "RECORD_SUPERSEDED; got " + reasonCode + ".", "Name one of them.", "reason"));
        return decide(stanceRef, Validation.REJECTED, reason, ACTION_REJECTED, caller);
    }

    private EvidenceStance decide(String stanceRef, Validation to, StanceReason.Validation reason, String action,
                                  CallerIdentity caller) {
        var stance = find(stanceRef).filter(s -> caller != null && caller.mayRead(s.classification()))
                .orElseThrow(() -> new EvidenceStanceNotFoundException(stanceRef));
        var id = idOf(stance.ref());
        requireAuthority(caller, action, id, stance.ref(), stance.areaCode());
        refuseOwnHypothesis(caller, action, id, stance.ref(), stance.towardRef());
        if (stance.superseded()) {
            throw new RefusedException("SUPERSEDED", 409, stance.ref() + " was replaced by " + stance.supersededBy()
                    + ".", "Decide the stance that replaced it.");
        }
        if (stance.basis() != Basis.MODEL) {
            throw new RefusedException("NOT_ADVISORY", 409, stance.ref() + " is a " + stance.basis()
                    + " stance: " + (stance.basis() == Basis.RULE ? "validated by construction"
                    : "a person's own, validated when recorded") + ".",
                    "Record your own stance on the item instead.");
        }
        var n = jdbc.update("""
                        update evidence_stance set validation = ?, validated_via = ?, validated_by = ?,
                            validation_reason = ?, validated_at = ? where public_id = ? and validation = 'ADVISORY'
                            and superseded_by is null""",
                to.name(), EvidenceStance.VIA_PERSON, caller.subject(), reason.name(), Timestamp.from(clock.instant()),
                stance.ref());
        if (n == 0) {
            throw new RefusedException("ALREADY_DECIDED", 409, stance.ref() + " is already " + stance.validation()
                    + ".", "Record your own stance on the item if you read it differently.");
        }
        var detail = new LinkedHashMap<String, Object>();
        detail.put("assessment", stance.assessmentRef());
        detail.put("stance", stance.stance().name());
        detail.put("toward", stance.towardRef());
        detail.put("item", stance.itemRef());
        detail.put("reason", reason.name());
        detail.put("area", stance.areaCode());
        audit.recordAllowed(caller, action, OBJECT, id, stance.ref(), null, detail);
        events.publishEvent(new Decided(stance.assessmentRef(), stance.ref(), stance.stance(), stance.towardRef(), to));
        return find(stance.ref()).orElseThrow();
    }

    /**
     * A person's own stance on an item of the assessment.
     *
     * @param towardRef the pain version {@code PAIN-…@n} or the suggestion {@code SUG-…} of the assessment, or a later
     *                  version of the same pain proposed (or confirmed) since — a revision (ADR-103 E, A-3)
     * @param itemRef   a KN- or EXP- on the record, or a facet code the assessment touched: a facet may be MISSING, or
     *                  evidenced SUPPORTING / CONTRADICTING / INCONCLUSIVE by a person (ADR-103 E, A-3)
     */
    public record PersonStance(String towardRef, String itemRef, String stance, String reason) {
    }

    /**
     * A person with authority over the area records their own stance, validated at once; a second one on the same
     * item and hypothesis supersedes the first (kept, never deleted: ADR-103 E, A-6). Refused toward a pain version the
     * person proposed or testified to ({@value #OWN_HYPOTHESIS}).
     */
    @Transactional
    public EvidenceStance record(String assessmentRef, PersonStance said, CallerIdentity caller) {
        var owner = owner(assessmentRef).filter(o -> caller != null && caller.mayRead(o.classification()))
                .orElseThrow(() -> new ChallengeAssessmentNotFoundException(assessmentRef));
        requireAuthority(caller, ACTION_RECORDED, owner.id(), owner.ref(), owner.area());
        if (said == null) {
            throw new RefusedException("NO_STANCE", 400, "Name towardRef, itemRef, stance and reason.",
                    "towardRef is the pain version or the suggestion of " + owner.ref() + ".");
        }
        var pain = EvidenceStance.painHypothesis(owner.painRef(), owner.painVersion());
        var toward = said.towardRef() == null ? "" : said.towardRef().strip();
        String towardKind;
        if (toward.equals(pain) || isLaterRevision(owner, toward)) {
            towardKind = EvidenceStance.TOWARD_PAIN;
        } else if (toward.equals(owner.suggestionRef())) {
            towardKind = owner.suggestionKind();
        } else {
            throw new RefusedException("NOT_A_HYPOTHESIS", 400, "towardRef is " + pain + ", a later version of "
                    + owner.painRef() + " proposed since, or " + owner.suggestionRef() + "; got " + said.towardRef()
                    + ".", "Name one of them.", "towardRef");
        }
        refuseOwnHypothesis(caller, ACTION_RECORDED, owner.id(), owner.ref(), toward);
        Stance stance;
        try {
            stance = Stance.valueOf(String.valueOf(said.stance()).strip().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            throw new RefusedException("NOT_A_STANCE", 400, "stance is SUPPORTING, CONTRADICTING, INCONCLUSIVE or "
                    + "MISSING; got " + said.stance() + ".", "Name one of them.", "stance");
        }
        var reason = StanceReason.of(said.reason()).filter(r -> r.fits(stance, Basis.PERSON))
                .orElseThrow(() -> new RefusedException("NOT_A_REASON", 400, "reason is a code that fits " + stance
                        + "; got " + said.reason() + ".", "SUPPORTING: ASSERTS_IT or CONSISTENT_WITH_IT; "
                        + "CONTRADICTING: DENIES_IT or INCONSISTENT_WITH_IT; INCONCLUSIVE: SAME_TOPIC_NO_BEARING or "
                        + "DIFFERENT_SCOPE; MISSING: FACET_MISSING.", "reason"));
        var item = said.itemRef() == null ? "" : said.itemRef().strip();
        String itemKind;
        Long itemVersion = null;
        var classification = owner.classification();
        var m = RECORD.matcher(item);
        if (stance == Stance.MISSING || !m.matches()) {
            if (!FACET.matcher(item).matches() || m.matches()) {
                throw stance == Stance.MISSING
                        ? new RefusedException("NOT_A_FACET", 400, "Only a facet is missing; got " + said.itemRef()
                        + ".", "Name the facet code.", "itemRef")
                        : new RefusedException("NOT_A_RECORD", 400, "itemRef is a KN- or an EXP-, or a facet code; "
                        + "got " + said.itemRef() + ".", "Name the record.", "itemRef");
            }
            // A facet the assessment touched: MISSING, or evidenced / refuted by a person (ADR-103 E, A-3).
            if (!facetsOf(owner.id()).contains(item)) {
                throw new RefusedException(stance == Stance.MISSING ? "NOT_A_FACET" : "NOT_A_RECORD", 400,
                        "itemRef is a KN- or an EXP-, or a facet " + owner.ref() + " touched; got " + said.itemRef()
                                + ".", "Name the record, or one of the assessment's facets.", "itemRef");
            }
            itemKind = EvidenceStance.ITEM_FACET;
        } else {
            itemKind = "KN".equals(m.group(1)) ? EvidenceStance.ITEM_KNOWLEDGE : EvidenceStance.ITEM_EXPERIENCE;
            var held = recordOnFile(itemKind, item);
            if (held == null || !caller.mayRead(held.classification())) {
                throw new RefusedException("NO_SUCH_RECORD", 404, "No record " + item + ".", "Name a record you can "
                        + "read.", "itemRef");
            }
            itemVersion = held.version();
            classification = held.classification().isAtLeastAsSensitiveAs(classification) ? held.classification()
                    : classification;
        }
        var at = clock.instant();
        var provenance = new LinkedHashMap<String, Object>();
        provenance.put("person", caller.subject());
        // One person's stances on one assessment are written one at a time: two at once would race the supersede.
        jdbc.query("select id from challenge_assessment where id = ? for update", rs -> { }, owner.id());
        // Never deleted (ADR-103 E, A-6): the earlier stance is superseded by the new one and stays readable by its
        // ref, so a snapshot that named it still resolves.
        var ref = nextRef();
        var earlier = jdbc.queryForList("""
                        update evidence_stance set superseded_by = ?, superseded_at = ?
                         where assessment_id = ? and item_kind = ? and item_ref = ? and toward_ref = ?
                           and basis = 'PERSON' and recorded_by = ? and superseded_by is null
                        returning public_id""", String.class, ref, Timestamp.from(at), owner.id(), itemKind, item,
                toward, caller.subject());
        if (!earlier.isEmpty()) {
            provenance.put("supersedes", earlier.getFirst());
        }
        ref = insert(ref, owner.id(), owner.ref(), owner.area(), owner.painRef(), owner.painVersion(),
                owner.suggestionRef(), new NewStance(toward, towardKind, itemKind, item, itemVersion, stance,
                        Basis.PERSON, null, reason, provenance, Validation.VALIDATED, EvidenceStance.VIA_PERSON,
                        caller.subject(), StanceReason.Validation.CONFIRMED_ON_READING.name(), caller.subject(),
                        classification), at);
        if (ref == null) {
            throw new RefusedException("RECORDED_MEANWHILE", 409, "Your stance on " + item + " toward " + toward
                    + " was recorded by another request at the same moment.", "Read the assessment and try again.");
        }
        var detail = new LinkedHashMap<String, Object>();
        detail.put("assessment", owner.ref());
        detail.put("stance", stance.name());
        detail.put("toward", toward);
        detail.put("item", item);
        detail.put("reason", reason.name());
        detail.put("area", owner.area());
        audit.recordAllowed(caller, ACTION_RECORDED, OBJECT, idOf(ref), ref, null, detail);
        events.publishEvent(new Decided(owner.ref(), ref, stance, toward, Validation.VALIDATED));
        return find(ref).orElseThrow();
    }

    private void requireAuthority(CallerIdentity caller, String action, UUID id, String ref, String area) {
        if (caller == null || caller.actorType() != ActorType.HUMAN) {
            if (caller != null) {
                audit.recordDenied(caller, action, OBJECT, id, ref, null, Map.of("reason", "not a person"));
            }
            throw new NotAuthorizedException("Only a person with authority over the area decides what evidence shows; "
                    + "a model's stance stays advisory, and an agent asks.");
        }
        if (!authority.canValidate(caller, List.of(area))) {
            audit.recordDenied(caller, action, OBJECT, id, ref, null,
                    Map.of("function", String.valueOf(caller.function()), "areas", List.of(area)));
            throw new NotAuthorizedException("Function %s holds no validation authority over %s."
                    .formatted(caller.function(), area));
        }
    }

    private record Held(long version, Classification classification) {
    }

    /**
     * Whether {@code toward} is a later version of the assessment's pain, proposed (or since confirmed): a revision the
     * expert's answer made, which evidence may now be recorded toward (ADR-103 E, A-3). A rejected, withdrawn or
     * archived version is not a hypothesis anyone weighs.
     */
    private boolean isLaterRevision(Owner owner, String toward) {
        var m = PAIN_VERSION.matcher(toward);
        if (!m.matches() || !m.group(1).equals(owner.painRef())) {
            return false;
        }
        var version = Long.parseLong(m.group(2));
        if (version <= owner.painVersion()) {
            return false;
        }
        var n = jdbc.queryForObject("""
                        select count(*) from pain p join pain_version v on v.pain_id = p.id
                         where p.public_id = ? and v.version = ? and v.state in ('PROPOSED', 'CONFIRMED')""",
                Long.class, owner.painRef(), version);
        return n != null && n > 0;
    }

    /** The facet codes an assessment touched, and those it already holds a stance on. */
    @SuppressWarnings("unchecked")
    private java.util.Set<String> facetsOf(UUID assessmentId) {
        var out = new java.util.LinkedHashSet<String>();
        var touched = jdbc.queryForList("select facets_touched::text from challenge_assessment where id = ?",
                String.class, assessmentId);
        if (!touched.isEmpty() && touched.getFirst() != null) {
            try {
                for (var f : (List<Object>) json.readValue(touched.getFirst(), List.class)) {
                    if (f instanceof Map<?, ?> facet && facet.get("code") != null) {
                        out.add(String.valueOf(facet.get("code")));
                    }
                }
            } catch (RuntimeException unreadable) {
                // the stances still name the facets the check gave a stance to
            }
        }
        out.addAll(jdbc.queryForList("select distinct item_ref from evidence_stance where assessment_id = ? "
                + "and item_kind = 'FACET'", String.class, assessmentId));
        return out;
    }

    /** The record's confirmed version, as a person may name it. */
    private Held recordOnFile(String itemKind, String ref) {
        var rows = EvidenceStance.ITEM_KNOWLEDGE.equals(itemKind)
                ? jdbc.query("""
                        select v.version, v.classification from knowledge_entry e
                        join knowledge_version v on v.knowledge_id = e.id
                        where e.public_id = ? and v.state = 'CONFIRMED' order by v.version desc limit 1""",
                (rs, n) -> new Held(rs.getLong(1), classification(rs.getString(2))), ref)
                : jdbc.query("""
                        select v.version, v.classification from experience e
                        join experience_version v on v.experience_id = e.id
                        where e.public_id = ? and v.state = 'CONFIRMED' order by v.version desc limit 1""",
                (rs, n) -> new Held(rs.getLong(1), classification(rs.getString(2))), ref);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    // ── reads ────────────────────────────────────────────────────────────────

    private static final String COLUMNS = """
            s.public_id, s.assessment_ref, s.suggestion_ref, s.pain_ref, s.pain_version, s.area_code, s.toward_ref,
            s.toward_kind, s.item_kind, s.item_ref, s.item_version, s.stance, s.basis, s.confidence, s.reason_code,
            s.provenance::text as provenance, s.validation, s.validated_via, s.validated_by, s.validation_reason,
            s.validated_at, s.recorded_by, s.classification, s.created_at, s.superseded_by, s.superseded_at""";

    /** One stance, unfiltered: a superseded one too, with what superseded it (an old snapshot's ref resolves). */
    public Optional<EvidenceStance> find(String ref) {
        if (ref == null || ref.isBlank()) {
            return Optional.empty();
        }
        var rows = jdbc.query("select " + COLUMNS + " from evidence_stance s where s.public_id = ?",
                (rs, n) -> stance(rs), ref.strip().toUpperCase(java.util.Locale.ROOT));
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    /**
     * The current stances of these assessments, by assessment ref, oldest first; unfiltered by clearance. A superseded
     * stance is history (ADR-103 E, A-6): it is left out here and read by its ref ({@link #find}, {@link #history}).
     */
    public Map<String, List<EvidenceStance>> ofAssessments(Collection<String> assessmentRefs) {
        return ofAssessments(assessmentRefs, false);
    }

    /** Every stance of these assessments, superseded ones included, oldest first: the history. */
    public Map<String, List<EvidenceStance>> history(Collection<String> assessmentRefs) {
        return ofAssessments(assessmentRefs, true);
    }

    private Map<String, List<EvidenceStance>> ofAssessments(Collection<String> assessmentRefs, boolean superseded) {
        var out = new LinkedHashMap<String, List<EvidenceStance>>();
        if (assessmentRefs == null || assessmentRefs.isEmpty()) {
            return out;
        }
        for (var s : jdbc.query("select " + COLUMNS + " from evidence_stance s where s.assessment_ref = any(?) "
                        + (superseded ? "" : "and s.superseded_by is null ")
                        + "order by s.created_at, s.public_id", (rs, n) -> stance(rs),
                (Object) assessmentRefs.toArray(String[]::new))) {
            out.computeIfAbsent(s.assessmentRef(), k -> new ArrayList<>()).add(s);
        }
        return out;
    }

    /**
     * The hypotheses about one pain version and the evidence toward each (ADR-102 part B; what part C weighs). The
     * pain version first ({@code PAIN-…@n}, kind PAIN), then each assessed suggestion about that version (its SUG-,
     * its kind), oldest first. Each carries every stance toward it within {@code ceiling} — of every basis and
     * validation, rejected ones included — and the validated and advisory tallies over (item, hypothesis) pairs across
     * all the version's assessments. Only {@code validated} may be read as established. An assessment or an item above
     * the ceiling is left out, never named. Read-only, no audit, no caller check, never a model: the caller decides who
     * may see it and passes that reader's ceiling.
     */
    public PainEvidence forPain(String painRef, long version, Classification ceiling) {
        var limit = ceiling == null ? Classification.INTERNAL : ceiling;
        var pain = painRef == null ? "" : painRef.strip();
        var hypothesis = EvidenceStance.painHypothesis(pain, version);
        var assessments = jdbc.query("""
                        select public_id, suggestion_ref, suggestion_kind, classification from challenge_assessment
                        where pain_ref = ? and pain_version = ? order by created_at, public_id""",
                (rs, n) -> new String[]{rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)}, pain,
                version).stream().filter(a -> limit.isAtLeastAsSensitiveAs(classification(a[3]))).toList();
        var all = new ArrayList<EvidenceStance>();
        ofAssessments(assessments.stream().map(a -> a[0]).toList()).values().forEach(all::addAll);
        var visible = all.stream().filter(s -> limit.isAtLeastAsSensitiveAs(s.classification())).toList();
        var out = new ArrayList<Hypothesis>();
        out.add(hypothesis(hypothesis, EvidenceStance.TOWARD_PAIN, null, null, visible));
        for (var a : assessments) {
            out.add(hypothesis(a[1], a[2], a[1], a[0], visible));
        }
        // ADR-103 E (A-3): a person's stance toward a later version (a revision proposed since) on these checks; last,
        // so the pain first and then its suggestions keep their places.
        visible.stream().map(EvidenceStance::towardRef)
                .filter(t -> t.startsWith(pain + "@") && !t.equals(hypothesis)).distinct().sorted()
                .forEach(t -> out.add(hypothesis(t, EvidenceStance.TOWARD_PAIN, null, null, visible)));
        return new PainEvidence(pain, version, out);
    }

    /** {@link #forPain} as a person reads it, within their clearance; an agent is refused (403, audited). */
    public PainEvidence forPain(String painRef, long version, CallerIdentity caller) {
        if (caller == null || caller.isAgent()) {
            if (caller != null) {
                audit.recordDenied(caller, ChallengeAssessments.ACTION_READ, OBJECT, null, painRef, version,
                        Map.of("reason", "an agent is given evidence only as its own conversation's moves"));
            }
            throw new NotAuthorizedException("Evidence stances are read by people. An agent is given what to ask "
                    + "about as INVESTIGATE moves.");
        }
        if (painRef == null || !painRef.strip().matches("PAIN-[0-9]{8}") || version < 1) {
            throw new RefusedException("NOT_A_PAIN_VERSION", 400, "Name pain=PAIN-… and version=n; got " + painRef
                    + " v" + version + ".", "Read the pain's versions first.");
        }
        return forPain(painRef, version, caller.clearance());
    }

    private static Hypothesis hypothesis(String ref, String kind, String suggestionRef, String assessmentRef,
                                         List<EvidenceStance> stances) {
        var toward = stances.stream().filter(s -> s.towardRef().equals(ref)).toList();
        var evidence = Evidence.of(toward);
        return new Hypothesis(ref, kind, suggestionRef, assessmentRef, evidence.validated(), evidence.advisory(),
                toward);
    }

    private Optional<Owner> owner(String assessmentRef) {
        if (assessmentRef == null || assessmentRef.isBlank()) {
            return Optional.empty();
        }
        var rows = jdbc.query("""
                        select id, public_id, area_code, pain_ref, pain_version, suggestion_ref, suggestion_kind,
                               classification from challenge_assessment where public_id = ?""",
                (rs, n) -> new Owner(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getLong(5), rs.getString(6), rs.getString(7), classification(rs.getString(8))),
                assessmentRef.strip().toUpperCase(java.util.Locale.ROOT));
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.getFirst());
    }

    @SuppressWarnings("unchecked")
    private EvidenceStance stance(ResultSet rs) throws SQLException {
        Map<String, Object> provenance;
        try {
            provenance = rs.getString("provenance") == null ? Map.of()
                    : json.readValue(rs.getString("provenance"), Map.class);
        } catch (RuntimeException unreadable) {
            provenance = Map.of();
        }
        var confidence = rs.getBigDecimal("confidence");
        var itemVersion = rs.getObject("item_version") == null ? null : rs.getLong("item_version");
        var validatedAt = rs.getTimestamp("validated_at");
        var supersededAt = rs.getTimestamp("superseded_at");
        return new EvidenceStance(rs.getString("public_id"), rs.getString("assessment_ref"),
                rs.getString("suggestion_ref"), rs.getString("pain_ref"), rs.getLong("pain_version"),
                rs.getString("area_code"), rs.getString("toward_ref"), rs.getString("toward_kind"),
                rs.getString("item_kind"), rs.getString("item_ref"), itemVersion,
                Stance.valueOf(rs.getString("stance")), Basis.valueOf(rs.getString("basis")),
                confidence == null ? null : confidence.doubleValue(), rs.getString("reason_code"), provenance,
                Validation.valueOf(rs.getString("validation")), rs.getString("validated_via"),
                rs.getString("validated_by"), rs.getString("validation_reason"),
                validatedAt == null ? null : validatedAt.toInstant(), rs.getString("recorded_by"),
                classification(rs.getString("classification")), rs.getTimestamp("created_at").toInstant(),
                rs.getString("superseded_by"), supersededAt == null ? null : supersededAt.toInstant());
    }

    private UUID idOf(String ref) {
        var ids = jdbc.queryForList("select id from evidence_stance where public_id = ?", UUID.class, ref);
        return ids.isEmpty() ? null : ids.getFirst();
    }

    private static Classification classification(String said) {
        try {
            return said == null ? Classification.RESTRICTED : Classification.valueOf(said);
        } catch (IllegalArgumentException unknown) {
            return Classification.RESTRICTED;
        }
    }

    private String nextRef() {
        var n = jdbc.queryForObject("select nextval('evidence_stance_public_id_seq')", Long.class);
        return "EVS-%08d".formatted(n);
    }
}
