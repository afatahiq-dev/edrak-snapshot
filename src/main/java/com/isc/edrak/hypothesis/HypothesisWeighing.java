package com.isc.edrak.hypothesis;

import com.isc.edrak.challenge.EvidenceStance;
import com.isc.edrak.challenge.EvidenceStance.Basis;
import com.isc.edrak.challenge.EvidenceStance.Stance;
import com.isc.edrak.challenge.EvidenceStance.Validation;
import com.isc.edrak.challenge.EvidenceStances;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;

/**
 * How a pain's competing hypotheses stand, and which question would best tell the leading ones apart (ADR-102 part C;
 * ADR-103 part E). Pure and deterministic: the same hypotheses and stances give the same standing and the same choice.
 *
 * <p><strong>Standing.</strong> From B's effective stances only (a person's, a model's a person validated, a rule's):
 * a validated SUPPORTING is +1, a validated CONTRADICTING by a person or a validated model is −1. A RULE CONTRADICTING
 * (an open recorded contradiction on the pain's own ground) is contested ground and weighs nothing; a MISSING facet is
 * evidence absent; a model's stance no person decided is advisory. Those three are counted apart — the uncertainty kept
 * explicit — and only raise what to ask. A pain version that adopted a suggestion (a revision caused by it) is credited
 * with the suggestion's validated evidence, cited by its EVS- refs, so understanding does not regress when the expert
 * takes the suggestion up (A-2).
 *
 * <p><strong>The question.</strong> Every question pairs the pain in force with one open suggestion and seeks one piece
 * of evidence ({@link Focus}); {@code score = D × relevance × discount}: D is half the difference the two answers would
 * make to {@code standing(pain) − standing(suggestion)}, relevance how many of the pair lead (halves, at least a
 * quarter), discount {@code 1 / (1 + times asked under earlier snapshots)}. Foci read the same effective stances as
 * standing (A-8), and a CONTESTED focus is only about the version in force. Each question says which evidence
 * triggered it and what the set would be under each answer ({@link NextSet}).
 *
 * <p><strong>Established.</strong> The leader stands at least {@code establishSupport} with a margin of at least
 * {@code establishMargin} over the next, nothing validated against it, no contested ground on it, and its support
 * comes from at least {@code establishValidators} distinct people none of whom proposed the pain or testified to it
 * ({@link IndependentSupport}, A-10): investigation of the pain stops. ESTABLISHED is a candidate for a person's
 * confirmation, never a confirmation.
 */
public final class HypothesisWeighing {

    public static final String PAIN = "PAIN";
    public static final String REVISION = "REVISION";
    public static final String REFINEMENT = "REFINEMENT";

    public static final String OPEN = "OPEN";
    public static final String ANSWERED = "ANSWERED";
    public static final String SUPERSEDED = "SUPERSEDED";

    /** The answers each question is projected under (ADR-103 E, goal §5.3 "how the outcome changes the investigation"). */
    public static final List<String> PROJECTED_ANSWERS = List.of("CONFIRMED", "REFUTED", "INCONCLUSIVE", "NO_ANSWER");
    /** Who a projected answer's stance is recorded by: a person with authority, not anyone with a stake. */
    static final String PROJECTED_PERSON = "PROJECTED:a-person-with-authority";
    /** How many of the best questions are projected (the snapshot keeps twelve). */
    static final int MOST_PROJECTED = 12;

    private HypothesisWeighing() {
    }

    /** What a question seeks, and how much its answer could separate the pair it weighs. */
    public enum Focus {
        /** A facet MISSING toward the suggestion: a person's SUPPORTING supports it, CONTRADICTING counts against it. */
        MISSING_EVIDENCE(1.0),
        /** Which side of an open recorded contradiction holds: against the pain, or the pain holds. */
        CONTESTED(1.0),
        /** Whether a model's undecided reading of a record holds: validated it counts, rejected nothing moves. */
        ADVISORY(0.5),
        /** The suggestion itself, nothing on file to seek: the answer is testimony, it moves no validated standing. */
        OPEN(0.25);

        private final double discrimination;

        Focus(double discrimination) {
            this.discrimination = discrimination;
        }

        public double discrimination() {
            return discrimination;
        }
    }

    /** Where the set's understanding is. */
    public enum Understanding { UNDECIDED, LEANING, ESTABLISHED }

    /**
     * One hypothesis as the record holds it.
     *
     * @param ref           {@code PAIN-…@n} or {@code SUG-…}
     * @param kind          PAIN, REVISION, REFINEMENT, CHALLENGE, ALTERNATIVE or EXPERIMENT
     * @param state         a pain version's state (CONFIRMED, PROPOSED, SUPERSEDED), or a suggestion's (OPEN,
     *                      ANSWERED)
     * @param assessmentRef the CHA- of a suggestion; null for a pain version
     * @param answer        what answered a suggestion: {@code PAIN-…@m}, {@code PRA-…}, or an outcome code; null
     */
    public record Hypothesis(String ref, String kind, String state, String assessmentRef, String answer) {

        public boolean suggestion() {
            return ref != null && ref.startsWith("SUG-");
        }

        /** Whether it may lead: every hypothesis but a superseded pain version. */
        public boolean live() {
            return !SUPERSEDED.equals(state);
        }

        /** The pain version {@code PAIN-…@m} whose wording answered this suggestion; null for any other answer. */
        public String adoptedBy() {
            return suggestion() && answer != null && answer.startsWith("PAIN-") ? answer : null;
        }
    }

    /**
     * When a hypothesis is established.
     *
     * @param establishValidators the distinct independent people its support must come from (at least 2; A-10)
     */
    public record Rules(int establishSupport, int establishMargin, int establishValidators) {

        public static final Rules DEFAULT = new Rules(2, 2, 2);

        public Rules {
            establishSupport = Math.max(1, establishSupport);
            establishMargin = Math.max(1, establishMargin);
            establishValidators = Math.max(2, establishValidators);
        }

        public Rules(int establishSupport, int establishMargin) {
            this(establishSupport, establishMargin, 2);
        }
    }

    /**
     * One hypothesis weighed.
     *
     * @param standing              support − against, from validated stances only
     * @param evidence              the validated stances (EVS-) its standing rests on, inherited ones included
     * @param inherited             of those, the EVS- of a suggestion this pain version adopted, cited not copied (A-2)
     * @param independentValidators the distinct people (standing rules as one) its support comes from, the pain's
     *                              proposer and testimony owner not counted (A-10)
     * @param live                  whether it may lead or be established: not a superseded pain version, and not a
     *                              suggestion a pain version in the set (in force or proposed) adopted
     */
    public record HypothesisStanding(String ref, String kind, String state, String answer, String assessmentRef,
                                     int standing, int support, int against, int contested, int missing,
                                     int advisorySupport, int advisoryAgainst, List<String> evidence, boolean live,
                                     List<String> inherited, int independentValidators) {

        public HypothesisStanding {
            evidence = evidence == null ? List.of() : List.copyOf(evidence);
            inherited = inherited == null ? List.of() : List.copyOf(inherited);
        }
    }

    /** What one answer would change: which hypothesis it favours (null: none) and what follows, by ref. */
    public record AnswerEffect(String answer, String favours, String then) {
    }

    /**
     * The set as it would be under one answer to a question (ADR-103 E; goal §5.3 "how the outcome changes the
     * investigation"): weighed again with the stance that answer would bring once a person records it.
     *
     * @param answer        CONFIRMED, REFUTED, INCONCLUSIVE or NO_ANSWER
     * @param understanding the understanding then
     * @param established   the hypothesis established then; null
     * @param nextQuestion  the key of the question asked next; null when none (established, or nothing left)
     * @param nextAbout     the suggestion it is about
     * @param nextFocus     its focus
     */
    public record NextSet(String answer, String understanding, String established, String nextQuestion,
                          String nextAbout, String nextFocus) {
    }

    /**
     * One question, scored.
     *
     * @param key         {@code SUG-…|FOCUS|evidence}: what it is known by across snapshots
     * @param about       the suggestion it puts to the expert
     * @param evidence    the record or facet it seeks; null for OPEN
     * @param stanceRef   the stance (EVS-) behind the focus; null for OPEN
     * @param toward      the hypothesis that stance is toward
     * @param triggeredBy the evidence that raised it: the EVS-, the record or facet, the CHA- (ADR-103 E)
     * @param howItChangesTheInvestigation the set under each answer, CONFIRMED / REFUTED / INCONCLUSIVE / NO_ANSWER
     */
    public record DiscriminatingQuestion(String key, String about, String assessmentRef, Focus focus, String evidence,
                                         String stanceRef, String toward, Double confidence, double discrimination,
                                         double relevance, double discount, double score, List<AnswerEffect> answers,
                                         List<String> triggeredBy, List<NextSet> howItChangesTheInvestigation) {

        public DiscriminatingQuestion {
            answers = answers == null ? List.of() : List.copyOf(answers);
            triggeredBy = triggeredBy == null ? List.of() : List.copyOf(triggeredBy);
            howItChangesTheInvestigation = howItChangesTheInvestigation == null ? List.of()
                    : List.copyOf(howItChangesTheInvestigation);
        }

        DiscriminatingQuestion projected(List<NextSet> next) {
            return new DiscriminatingQuestion(key, about, assessmentRef, focus, evidence, stanceRef, toward, confidence,
                    discrimination, relevance, discount, score, answers, triggeredBy, next);
        }
    }

    /**
     * A set weighed.
     *
     * @param pain           the pain version in force, {@code PAIN-…@n}
     * @param leading        the live hypotheses standing at least the second-highest standing
     * @param margin         the leader's standing over the next
     * @param closeness      {@code 1 / (1 + margin)}
     * @param established    the established hypothesis, when understanding is ESTABLISHED
     * @param establishedBy  the validated stances it rests on
     * @param questions      the questions, best first
     * @param notEstablished why a leader that stands and leads enough is not established (A-10:
     *                       {@value IndependentSupport#TOO_FEW_INDEPENDENT_VALIDATORS}); null otherwise
     */
    public record WeighedHypotheses(String pain, List<HypothesisStanding> hypotheses, List<String> leading, int margin,
                                    double closeness, Understanding understanding, String established,
                                    List<String> establishedBy, List<DiscriminatingQuestion> questions,
                                    String notEstablished) {

        public WeighedHypotheses {
            hypotheses = List.copyOf(hypotheses);
            leading = List.copyOf(leading);
            establishedBy = establishedBy == null ? List.of() : List.copyOf(establishedBy);
            questions = List.copyOf(questions);
        }

        /** The question to ask: none once understanding is established. */
        public Optional<DiscriminatingQuestion> chosen() {
            return understanding == Understanding.ESTABLISHED || questions.isEmpty() ? Optional.empty()
                    : Optional.of(questions.getFirst());
        }

        /** The best question about another suggestion than the chosen one; else the next one. */
        public Optional<DiscriminatingQuestion> runnerUp() {
            var chosen = chosen().orElse(null);
            if (chosen == null || questions.size() < 2) {
                return Optional.empty();
            }
            return questions.stream().skip(1).filter(q -> !q.about().equals(chosen.about())).findFirst()
                    .or(() -> Optional.of(questions.get(1)));
        }

        public Optional<HypothesisStanding> of(String ref) {
            return hypotheses.stream().filter(h -> h.ref().equals(ref)).findFirst();
        }
    }

    /** {@link #weigh(String, List, Collection, Rules, Predicate, Map, Set)} with nobody excluded as a stakeholder. */
    public static WeighedHypotheses weigh(String pain, List<Hypothesis> hypotheses, Collection<EvidenceStance> stances,
                                          Rules rules, Predicate<String> askable, Map<String, Integer> asked) {
        return weigh(pain, hypotheses, stances, rules, askable, asked, Set.of());
    }

    /**
     * Weighs a set.
     *
     * @param pain       the pain version in force, {@code PAIN-…@n}; one of {@code hypotheses}
     * @param hypotheses the pain versions first, then the suggestions, in set order
     * @param stances    every current stance of every check of the pain within the reader's ceiling (B's
     *                   {@code forPain})
     * @param askable    which suggestions this reader may be asked now (open here, not set aside); every OPEN one
     *                   when null
     * @param asked      by question key, how many earlier snapshots it was already asked under; none when null
     * @param excluded   the people with a stake in the pain (its proposers, whose testimony it records): their
     *                   validations are not independent support (A-10)
     */
    public static WeighedHypotheses weigh(String pain, List<Hypothesis> hypotheses, Collection<EvidenceStance> stances,
                                          Rules rules, Predicate<String> askable, Map<String, Integer> asked,
                                          Set<String> excluded) {
        var weighed = compute(pain, hypotheses, stances, rules, askable, asked, excluded);
        var questions = new ArrayList<DiscriminatingQuestion>();
        for (var i = 0; i < weighed.questions().size(); i++) {
            var q = weighed.questions().get(i);
            questions.add(i < MOST_PROJECTED
                    ? q.projected(project(q, pain, hypotheses, stances, rules, askable, asked, excluded)) : q);
        }
        return new WeighedHypotheses(weighed.pain(), weighed.hypotheses(), weighed.leading(), weighed.margin(),
                weighed.closeness(), weighed.understanding(), weighed.established(), weighed.establishedBy(),
                questions, weighed.notEstablished());
    }

    private static WeighedHypotheses compute(String pain, List<Hypothesis> hypotheses,
                                             Collection<EvidenceStance> stances, Rules rules,
                                             Predicate<String> askable, Map<String, Integer> asked,
                                             Set<String> excluded) {
        var all = stances == null ? List.<EvidenceStance>of()
                : stances.stream().filter(s -> !s.superseded()).toList();
        var effective = EvidenceStances.effectiveOf(all);
        var effectiveByPair = new HashMap<String, EvidenceStance>();
        effective.forEach(s -> effectiveByPair.put(s.pair(), s));
        var evidence = EvidenceStances.Evidence.of(all);
        var order = new HashMap<String, Integer>();
        for (var i = 0; i < hypotheses.size(); i++) {
            order.putIfAbsent(hypotheses.get(i).ref(), i);
        }

        // ── standing ──
        // A suggestion whose claim a pain version in the set adopted (a revision causedBy it, in force or proposed)
        // no longer competes with that version: it is history, like a superseded version — and that version is
        // credited with its validated evidence, cited by ref (A-2).
        var painVersions = new HashSet<String>();
        hypotheses.stream().filter(h -> !h.suggestion() && h.live()).forEach(h -> painVersions.add(h.ref()));
        var standings = new ArrayList<HypothesisStanding>();
        var supportOf = new HashMap<String, List<EvidenceStance>>();
        for (var h : hypotheses) {
            int support = 0, against = 0, contested = 0, missing = 0, advisorySupport = 0, advisoryAgainst = 0;
            var rests = new ArrayList<String>();
            var supporting = new ArrayList<EvidenceStance>();
            var items = new HashSet<String>();
            for (var s : sorted(effective)) {
                if (!s.towardRef().equals(h.ref())) {
                    continue;
                }
                items.add(s.itemKind() + "|" + s.itemRef());
                switch (s.stance()) {
                    case SUPPORTING -> {
                        if (s.basis() != Basis.RULE) {
                            support++;
                            rests.add(s.ref());
                            supporting.add(s);
                        }
                    }
                    case CONTRADICTING -> {
                        if (s.basis() == Basis.RULE) {
                            contested++;
                        } else {
                            against++;
                            rests.add(s.ref());
                        }
                    }
                    case MISSING -> missing++;
                    case INCONCLUSIVE -> {
                        // recall returned it, or a reader said it bears on nothing: no weight either way
                    }
                }
            }
            var inherited = new ArrayList<String>();
            if (!h.suggestion() && h.live()) {
                for (var adopted : hypotheses) {
                    if (!h.ref().equals(adopted.adoptedBy())) {
                        continue;
                    }
                    for (var s : sorted(effective)) {
                        if (!s.towardRef().equals(adopted.ref()) || s.basis() == Basis.RULE
                                || !items.add(s.itemKind() + "|" + s.itemRef())) {
                            continue; // the version's own stance on the same item stands over the suggestion's
                        }
                        if (s.stance() == Stance.SUPPORTING) {
                            support++;
                            supporting.add(s);
                        } else if (s.stance() == Stance.CONTRADICTING) {
                            against++;
                        } else {
                            continue;
                        }
                        rests.add(s.ref());
                        inherited.add(s.ref());
                    }
                }
            }
            for (var s : evidence.advisoryToward(h.ref())) {
                if (s.stance() == Stance.SUPPORTING) {
                    advisorySupport++;
                } else if (s.stance() == Stance.CONTRADICTING) {
                    advisoryAgainst++;
                }
            }
            var live = h.live() && (h.adoptedBy() == null || !painVersions.contains(h.adoptedBy()));
            supportOf.put(h.ref(), supporting);
            standings.add(new HypothesisStanding(h.ref(), h.kind(), h.state(), h.answer(), h.assessmentRef(),
                    support - against, support, against, contested, missing, advisorySupport, advisoryAgainst, rests,
                    live, inherited, IndependentSupport.sources(supporting, excluded).size()));
        }

        // ── understanding ──
        var live = standings.stream().filter(HypothesisStanding::live)
                .sorted(Comparator.comparingInt(HypothesisStanding::standing).reversed()
                        .thenComparing(s -> order.getOrDefault(s.ref(), Integer.MAX_VALUE)))
                .toList();
        var v1 = live.isEmpty() ? 0 : live.getFirst().standing();
        var v2 = live.size() < 2 ? v1 : live.get(1).standing();
        var margin = v1 - v2;
        var leading = live.stream().filter(s -> s.standing() >= v2).map(HypothesisStanding::ref)
                .sorted(Comparator.comparing(r -> order.getOrDefault(r, Integer.MAX_VALUE))).toList();
        var leader = live.isEmpty() ? null : live.getFirst();
        var understanding = margin == 0 ? Understanding.UNDECIDED : Understanding.LEANING;
        String established = null;
        String notEstablished = null;
        List<String> establishedBy = List.of();
        if (leader != null && live.size() >= 2 && leader.standing() >= rules.establishSupport()
                && margin >= rules.establishMargin() && leader.against() == 0 && leader.contested() == 0) {
            if (IndependentSupport.suffices(supportOf.get(leader.ref()), excluded, rules.establishValidators())) {
                understanding = Understanding.ESTABLISHED;
                established = leader.ref();
                establishedBy = leader.evidence();
            } else {
                notEstablished = IndependentSupport.TOO_FEW_INDEPENDENT_VALIDATORS;
            }
        }

        // ── the questions ──
        var byRef = new LinkedHashMap<String, HypothesisStanding>();
        standings.forEach(s -> byRef.putIfAbsent(s.ref(), s));
        var liveRefs = new HashSet<String>();
        standings.stream().filter(HypothesisStanding::live).forEach(s -> liveRefs.add(s.ref()));
        var painStanding = byRef.get(pain);
        var leadingSet = new HashSet<>(leading);
        var questions = new ArrayList<DiscriminatingQuestion>();
        for (var h : hypotheses) {
            if (!h.suggestion() || !OPEN.equals(h.state()) || painStanding == null
                    || (askable != null && !askable.test(h.ref()))) {
                continue;
            }
            var relevance = Math.max(0.25, ((leadingSet.contains(pain) ? 1 : 0)
                    + (leadingSet.contains(h.ref()) ? 1 : 0)) / 2.0);
            // This suggestion's check, read through the same effective stances as standing (A-8): a pair a person
            // decided on another check is decided here too.
            var mine = sorted(all.stream()
                    .filter(s -> h.assessmentRef() != null && h.assessmentRef().equals(s.assessmentRef()))
                    .filter(s -> effectiveByPair.get(s.pair()) == s)
                    .toList());
            var seen = new HashSet<String>();
            var foci = new ArrayList<DiscriminatingQuestion>();
            // Evidence the record says is missing toward the suggestion; once a person speaks to the facet, the
            // person's stance is the effective one and the question is answered.
            for (var s : mine) {
                if (s.stance() == Stance.MISSING && s.towardRef().equals(h.ref())) {
                    add(foci, seen, question(h, pain, Focus.MISSING_EVIDENCE, s, relevance, asked));
                }
            }
            // Ground memory disputes, about the version in force only (A-8): which side holds.
            for (var s : mine) {
                if (s.basis() == Basis.RULE && s.stance() == Stance.CONTRADICTING && s.towardRef().equals(pain)) {
                    add(foci, seen, question(h, pain, Focus.CONTESTED, s, relevance, asked));
                }
            }
            // A model's reading no person has decided anywhere, toward a live hypothesis: whether it holds.
            var advisory = new ArrayList<EvidenceStance>();
            var towards = new java.util.LinkedHashSet<String>();
            towards.add(h.ref());
            all.stream().filter(s -> h.assessmentRef() != null && h.assessmentRef().equals(s.assessmentRef()))
                    .map(EvidenceStance::towardRef).filter(liveRefs::contains).forEach(towards::add);
            for (var t : towards) {
                evidence.advisoryToward(t).stream().filter(s -> h.assessmentRef().equals(s.assessmentRef()))
                        .forEach(advisory::add);
            }
            advisory.stream().filter(s -> s.stance() == Stance.SUPPORTING || s.stance() == Stance.CONTRADICTING)
                    .sorted(Comparator.comparing((EvidenceStance s) -> s.confidence() == null ? 0.0 : s.confidence())
                            .reversed().thenComparing(EvidenceStance::itemRef).thenComparing(EvidenceStance::ref))
                    .forEach(s -> add(foci, seen, question(h, pain, Focus.ADVISORY, s, relevance, asked)));
            add(foci, seen, question(h, pain, Focus.OPEN, null, relevance, asked));
            questions.addAll(foci);
        }
        var top = leader == null ? null : leader.ref();
        questions.sort(Comparator.comparingDouble(DiscriminatingQuestion::score).reversed()
                .thenComparing(q -> top != null && (top.equals(q.about()) || top.equals(pain)) ? 0 : 1)
                .thenComparing(Comparator.comparingDouble(DiscriminatingQuestion::discrimination).reversed())
                .thenComparing(Comparator.comparingDouble((DiscriminatingQuestion q) -> q.confidence() == null ? 0.0
                        : q.confidence()).reversed())
                .thenComparing(q -> order.getOrDefault(q.about(), Integer.MAX_VALUE))
                .thenComparing(q -> q.evidence() == null ? "" : q.evidence()));
        return new WeighedHypotheses(pain, standings, leading, margin, round(1.0 / (1 + margin)), understanding,
                established, establishedBy, questions, notEstablished);
    }

    // =========================================================================
    // what each answer would make of the set (ADR-103 E)
    // =========================================================================

    /**
     * The set under each answer to {@code q}: the stance a person would record on that answer (a hypothetical person
     * with authority and no stake), weighed again. NO_ANSWER is the question asked once more with nothing recorded;
     * an INCONCLUSIVE answer to the suggestion itself (OPEN) is the same.
     */
    static List<NextSet> project(DiscriminatingQuestion q, String pain, List<Hypothesis> hypotheses,
                                 Collection<EvidenceStance> stances, Rules rules, Predicate<String> askable,
                                 Map<String, Integer> asked, Set<String> excluded) {
        var base = stances == null ? List.<EvidenceStance>of() : List.copyOf(stances);
        var focusStance = q.stanceRef() == null ? null
                : base.stream().filter(s -> q.stanceRef().equals(s.ref())).findFirst().orElse(null);
        var at = base.stream().map(EvidenceStance::createdAt).max(Comparator.naturalOrder())
                .orElse(Instant.EPOCH).plusSeconds(1);
        var out = new ArrayList<NextSet>();
        for (var answer : PROJECTED_ANSWERS) {
            var hyps = new ArrayList<>(hypotheses);
            var held = new ArrayList<>(base);
            var times = new HashMap<String, Integer>(asked == null ? Map.of() : asked);
            var noAnswer = "NO_ANSWER".equals(answer) || (q.focus() == Focus.OPEN && "INCONCLUSIVE".equals(answer))
                    || (q.focus() != Focus.OPEN && focusStance == null);
            if (noAnswer) {
                times.merge(q.key(), 1, Integer::sum);
            } else {
                switch (q.focus()) {
                    case MISSING_EVIDENCE -> held.add(person(focusStance, focusStance.towardRef(),
                            stanceFor(answer, Stance.SUPPORTING, Stance.CONTRADICTING), at));
                    case CONTESTED -> held.add(person(focusStance, pain,
                            stanceFor(answer, Stance.CONTRADICTING, Stance.SUPPORTING), at));
                    case ADVISORY -> {
                        if ("INCONCLUSIVE".equals(answer)) {
                            held.add(person(focusStance, focusStance.towardRef(), Stance.INCONCLUSIVE, at));
                        } else {
                            held.remove(focusStance);
                            held.add(decided(focusStance, "CONFIRMED".equals(answer) ? Validation.VALIDATED
                                    : Validation.REJECTED, at));
                        }
                    }
                    case OPEN -> {
                        var answered = "CONFIRMED".equals(answer) ? revisionOf(pain, hypotheses) : "PRA-PROJECTED";
                        if ("CONFIRMED".equals(answer)) {
                            hyps.add(new Hypothesis(answered, REVISION, "PROPOSED", null, null));
                        }
                        hyps.replaceAll(h -> h.ref().equals(q.about())
                                ? new Hypothesis(h.ref(), h.kind(), ANSWERED, h.assessmentRef(), answered) : h);
                    }
                }
            }
            var next = compute(pain, hyps, held, rules, askable, times, excluded);
            var chosen = next.chosen().orElse(null);
            out.add(new NextSet(answer, next.understanding().name(), next.established(),
                    chosen == null ? null : chosen.key(), chosen == null ? null : chosen.about(),
                    chosen == null ? null : chosen.focus().name()));
        }
        return out;
    }

    private static Stance stanceFor(String answer, Stance confirmed, Stance refuted) {
        return switch (answer) {
            case "CONFIRMED" -> confirmed;
            case "REFUTED" -> refuted;
            default -> Stance.INCONCLUSIVE;
        };
    }

    /** {@code PAIN-…@(highest version in the set + 1)}: the revision an affirmed suggestion would bring. */
    private static String revisionOf(String pain, List<Hypothesis> hypotheses) {
        var at = pain.lastIndexOf('@');
        var prefix = at < 0 ? pain : pain.substring(0, at);
        var highest = hypotheses.stream().map(Hypothesis::ref).filter(r -> r.startsWith(prefix + "@"))
                .mapToLong(r -> {
                    try {
                        return Long.parseLong(r.substring(prefix.length() + 1));
                    } catch (NumberFormatException notAVersion) {
                        return 0;
                    }
                }).max().orElse(0);
        return prefix + "@" + (highest + 1);
    }

    /** The stance a person would record on {@code like}'s item toward {@code toward}. */
    private static EvidenceStance person(EvidenceStance like, String toward, Stance stance, Instant at) {
        var kind = toward.startsWith("SUG-") ? like.towardKind() : EvidenceStance.TOWARD_PAIN;
        return new EvidenceStance("EVS-PROJECTED", like.assessmentRef(), like.suggestionRef(), like.painRef(),
                like.painVersion(), like.areaCode(), toward, kind, like.itemKind(), like.itemRef(), like.itemVersion(),
                stance, Basis.PERSON, null, "PROJECTED", Map.of(), Validation.VALIDATED, EvidenceStance.VIA_PERSON,
                PROJECTED_PERSON, null, at, PROJECTED_PERSON, like.classification(), at);
    }

    /** A model's stance as a person would decide it. */
    private static EvidenceStance decided(EvidenceStance s, Validation to, Instant at) {
        return new EvidenceStance(s.ref(), s.assessmentRef(), s.suggestionRef(), s.painRef(), s.painVersion(),
                s.areaCode(), s.towardRef(), s.towardKind(), s.itemKind(), s.itemRef(), s.itemVersion(), s.stance(),
                s.basis(), s.confidence(), s.reason(), s.provenance(), to, EvidenceStance.VIA_PERSON,
                PROJECTED_PERSON, null, at, s.recordedBy(), s.classification(), s.createdAt());
    }

    // =========================================================================

    /** {@code SUG-…|FOCUS|evidence}. */
    public static String key(String about, Focus focus, String evidence) {
        return about + "|" + focus.name() + "|" + (evidence == null ? "" : evidence);
    }

    private static void add(List<DiscriminatingQuestion> out, Set<String> seen, DiscriminatingQuestion q) {
        if (seen.add(q.key())) {
            out.add(q);
        }
    }

    private static DiscriminatingQuestion question(Hypothesis s, String pain, Focus focus, EvidenceStance stance,
                                                   double relevance, Map<String, Integer> asked) {
        var evidence = stance == null ? null : stance.itemRef();
        var key = key(s.ref(), focus, evidence);
        var times = asked == null ? 0 : Math.max(0, asked.getOrDefault(key, 0));
        var discount = 1.0 / (1 + times);
        var d = focus.discrimination();
        var triggered = new ArrayList<String>();
        if (stance != null) {
            triggered.add(stance.ref());
            triggered.add(stance.itemRef());
        } else {
            triggered.add(s.ref());
        }
        if (s.assessmentRef() != null) {
            triggered.add(s.assessmentRef());
        }
        return new DiscriminatingQuestion(key, s.ref(), s.assessmentRef(), focus, evidence,
                stance == null ? null : stance.ref(),
                stance == null ? null : stance.towardRef(), stance == null ? null : stance.confidence(), d,
                round(relevance), round(discount), round(d * relevance * discount),
                answers(s.ref(), pain, focus, stance), triggered, List.of());
    }

    /** What each plausible answer would change: refs and codes, never words. */
    static List<AnswerEffect> answers(String s, String pain, Focus focus, EvidenceStance stance) {
        return switch (focus) {
            case MISSING_EVIDENCE -> List.of(
                    new AnswerEffect("CONFIRMED", s, "facet " + stance.itemRef() + " holds as " + s
                            + " says: once a person "
                            + "records it supporting " + s + ", " + s + " +1 over " + pain
                            + "; a revision of the pain in the expert's words becomes likely"),
                    new AnswerEffect("REFUTED", pain, "facet " + stance.itemRef()
                            + " does not hold: once a person records "
                            + "it against " + s + ", " + s + " −1; " + pain + " is reaffirmed on this ground"));
            case CONTESTED -> List.of(
                    new AnswerEffect("CONFIRMED", s, stance.itemRef() + " holds against " + pain
                            + ": once a person records "
                            + "it, " + pain + " −1 and " + s + " gains; a revision becomes likely"),
                    new AnswerEffect("REFUTED", pain, pain + " holds on the disputed ground: once a person records "
                            + stance.itemRef() + " as supporting it, " + pain + " +1; it is reaffirmed against " + s));
            case ADVISORY -> {
                var toward = stance.towardRef();
                var supports = stance.stance() == Stance.SUPPORTING;
                var favoured = supports ? toward : toward.equals(s) ? pain : s;
                yield List.of(
                        new AnswerEffect("CONFIRMED", favoured, "the reading " + stance.ref() + " holds: once a person "
                                + "validates it, " + toward + (supports ? " +1" : " −1")
                                + " and the set leans toward " + favoured),
                        new AnswerEffect("REFUTED", null, "the reading " + stance.ref()
                                + " does not hold: once a person "
                                + "rejects it nothing moves, and this question closes"));
            }
            case OPEN -> List.of(
                    new AnswerEffect("CONFIRMED", s, "the expert recognises " + s + ": their own words revise " + pain
                            + " (edrak.revise_pain), and a person confirms the revision"),
                    new AnswerEffect("REFUTED", pain, "the expert says why " + s + " does not hold: " + pain
                            + " is reaffirmed (edrak.reaffirm_pain)"));
        };
    }

    private static List<EvidenceStance> sorted(Collection<EvidenceStance> stances) {
        return stances.stream().sorted(Comparator.comparing(EvidenceStance::createdAt)
                .thenComparing(EvidenceStance::ref)).toList();
    }

    static double round(double v) {
        return Math.round(v * 10_000.0) / 10_000.0;
    }
}
