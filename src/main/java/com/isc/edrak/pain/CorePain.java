package com.isc.edrak.pain;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Which pain is the core pain (ADR-088): one ordering of pains by weight, shared by every place EdrakQi chooses the
 * pain to manufacture from — the candidate's pains ({@code OpportunityEvidence}), the pain a candidate is composed on
 * ({@code ComposeOnCandidate}), which pains with demand are carried forward first ({@code PainCarriedForward}), and
 * which pain of a conversation the agenda asks a solution for first.
 *
 * <p>Until 26 October the core pain was only counted: the candidate rule checked that a confirmed pain existed, the
 * evidence listed pains by public id, and the composer took the first that composed — the lowest id, not the weightiest.
 * Helix's weighing (PAIN_WEIGHT, ADR-053 amendment 2) was read only to offer an expert's pain to a customer.
 *
 * <p>The order, weightiest first:
 * <ol>
 *   <li>a person's ruling (ADR-090 amendment 2; ADR-095 §1, knowledge authority decides which pains are core): a pain
 *       a person with authority over its area ruled core comes first, one ruled not core after every pain nobody ruled
 *       on ({@link PainContests#rule});</li>
 *   <li>when {@code edrak.pain.contested.exclude-from-core} is on (off until ADR-095 ruling 3 is approved), a pain with
 *       an OPEN contest comes after every other, and is never chosen the core pain: when every pain is contested, none
 *       is chosen and {@link Choice#why()} says so;</li>
 *   <li>Helix judged it core (and did not judge it unreal);</li>
 *   <li>Helix's rank among the confirmed pains competing for the same experience or area (PAIN_RANK, ADR-090),
 *       when one ranking holds two or more of the pains ordered; ranked before unranked;</li>
 *   <li>Helix's importance: HIGH, then MEDIUM, then LOW, then none;</li>
 *   <li>the distinct people observed with it (a merged pain's people on its survivor), then its observations;</li>
 *   <li>its public id, so the order is total and stable.</li>
 * </ol>
 *
 * <p>Helix's weight is an outside agent's view at 0.5, never ISC's knowledge (ADR-053: Helix advises, never decides):
 * it orders the pains nobody ruled on and is cited as Helix's advice in {@link Choice#why()}, and it changes no pain's
 * state. A person's ruling outranks it, and the choice says whose ruling decided. A person still confirms what is
 * composed.
 *
 * <p>ADR-103 part A (audit B-4): a choice no person ruled on says so — {@link Choice#ruled()} false,
 * {@link Choice#ruledBy()} {@value Choice#NONE} — and its order is advisory, kept for display. A ruling counts only for
 * the version it was made on ({@link PainContests#rulingsOf}).
 */
@Component
public class CorePain {

    private static final Logger log = LoggerFactory.getLogger(CorePain.class);

    /** How Helix's weighing is named wherever the choice is said. */
    public static final String HELIX_STANDING = "Helix's advice (" + PainHelixWeights.STANDING + ")";

    private final PainHelixWeights weights;
    private final PainObservations observations;
    private final PainContests contests;
    private final boolean excludeContested;

    public CorePain(PainHelixWeights weights, PainObservations observations, PainContests contests,
                    PainProperties properties) {
        this.weights = weights;
        this.observations = observations;
        this.contests = contests;
        this.excludeContested = properties != null && properties.excludeContestedFromCore();
    }

    /**
     * One pain, weighed.
     *
     * @param helix        Helix's latest weighing, or null when it never weighed it
     * @param persons      distinct people observed with it
     * @param observations how many times it was observed
     * @param ruling       a person's live ruling that it is, or is not, core; null when nobody ruled on it
     * @param contests     its OPEN contests (PCT-), empty when none
     * @param excluded     kept from being chosen the core pain: contested, with exclusion switched on
     */
    public record Weighed(String ref, PainHelixWeights.Helix helix, int persons, int observations,
                          PainHelixWeights.Rank cohortRank, PainContests.CoreRuling ruling, List<String> contests,
                          boolean excluded) {

        public Weighed {
            contests = contests == null ? List.of() : List.copyOf(contests);
        }

        public Weighed(String ref, PainHelixWeights.Helix helix, int persons, int observations,
                       PainHelixWeights.Rank cohortRank) {
            this(ref, helix, persons, observations, cohortRank, null, List.of(), false);
        }

        public Weighed(String ref, PainHelixWeights.Helix helix, int persons, int observations) {
            this(ref, helix, persons, observations, null);
        }

        /** 0 ruled core by a person, 1 nobody ruled, 2 ruled not core. */
        int ruled() {
            return ruling == null ? 1 : ruling.core() ? 0 : 2;
        }

        public boolean contested() {
            return !contests.isEmpty();
        }

        /** Helix's place for it among the pains weighed together; past every ranked pain when it has none here. */
        int place() {
            return cohortRank == null ? Integer.MAX_VALUE : cohortRank.rank();
        }

        boolean core() {
            return helix != null && Boolean.TRUE.equals(helix.core()) && !Boolean.FALSE.equals(helix.real());
        }

        int importance() {
            var i = helix == null || helix.importance() == null ? "" : helix.importance().toUpperCase(Locale.ROOT);
            return switch (i) {
                case "HIGH" -> 3;
                case "MEDIUM" -> 2;
                case "LOW" -> 1;
                default -> 0;
            };
        }
    }

    /**
     * The weightiest first: a person's ruling, then (with exclusion on) uncontested before contested, then Helix
     * core, Helix's rank in the cohort the pains were ranked in (ADR-090), Helix importance, distinct people,
     * observations, then the id.
     */
    public static final Comparator<Weighed> ORDER = Comparator
            .<Weighed>comparingInt(Weighed::ruled)
            .thenComparingInt(w -> w.excluded() ? 1 : 0)
            .thenComparingInt(w -> w.core() ? 0 : 1)
            .thenComparingInt(Weighed::place)
            .thenComparingInt(w -> -w.importance())
            .thenComparingInt(w -> -w.persons())
            .thenComparingInt(w -> -w.observations())
            .thenComparing(w -> w.ref() == null ? "" : w.ref());

    /**
     * The core pain of a set, and why: the first of {@link #rank}, its weight said, the others named as weighed below
     * it.
     *
     * @param painRef the core pain; null when every pain was kept from being chosen (contested, exclusion on)
     * @param why     which rule decided: a person's ruling (by function, with its PCR-), or Helix's weight cited as
     *                Helix's advice at 0.5, and the people who met it; the contested pains set aside (PCT-)
     * @param helixRef the Helix request whose weighing was used (ENR-), or null
     * @param over    the other pains, in the order they were weighed
     * @param ruled   whether a person's live ruling that binds the pain's version in force ruled it core (ADR-103
     *                part A; audit B-4). False: the order is advisory — Helix's advice and the record's counts — and
     *                completion or design that needs the core pain settled requires a person's ruling first
     * @param ruledBy who ruled it core (their sign-in subject), or {@value #NONE}
     */
    public record Choice(String painRef, String why, String helixRef, List<String> over, boolean ruled,
                         String ruledBy) {

        /** {@code ruledBy} when no person ruled the pain core. */
        public static final String NONE = "none";

        public Choice {
            over = over == null ? List.of() : List.copyOf(over);
            ruledBy = ruled && ruledBy != null && !ruledBy.isBlank() ? ruledBy : NONE;
        }

        /** A choice nobody ruled on: advisory. */
        public Choice(String painRef, String why, String helixRef, List<String> over) {
            this(painRef, why, helixRef, over, false, NONE);
        }

        /** Whether the order that picked it is advisory only: no person ruled it core. */
        public boolean advisory() {
            return !ruled;
        }
    }

    /** Said of a choice no person ruled on (ADR-103 part A). */
    static final String UNRULED = " No person has ruled which pain is core (ruledBy: none): this order is advisory, "
            + "and the core pain is not settled until a person with confirming authority over the area, independent "
            + "of the pain, rules it (goal §5.6).";

    /** The pains, weightiest first; duplicates and blanks dropped. Never fails: unread weights order by id. */
    public List<Weighed> rank(Collection<String> painRefs) {
        var refs = new LinkedHashSet<String>();
        if (painRefs != null) {
            painRefs.stream().filter(r -> r != null && !r.isBlank()).map(String::strip).forEach(refs::add);
        }
        if (refs.isEmpty()) {
            return List.of();
        }
        Map<String, PainHelixWeights.Helix> helix = Map.of();
        Map<String, PainObservations.Count> counts = Map.of();
        Map<String, PainHelixWeights.Rank> ranks = Map.of();
        try {
            helix = weights.of(refs);
            counts = observations.observedBy(refs);
            ranks = cohortOf(weights.ranks(refs));
        } catch (RuntimeException unread) {
            log.warn("The weight of {} pain(s) was not read; they are ordered by id: {}", refs.size(),
                    unread.getMessage());
        }
        Map<String, PainContests.CoreRuling> rulings = Map.of();
        Map<String, List<String>> open = Map.of();
        try {
            rulings = contests.rulingsOf(refs);
            open = contests.openOf(refs);
        } catch (RuntimeException unread) {
            log.warn("The rulings and contests of {} pain(s) were not read; they are ordered without them: {}",
                    refs.size(), unread.getMessage());
        }
        var out = new ArrayList<Weighed>();
        for (var ref : refs) {
            var count = counts.getOrDefault(ref, PainObservations.Count.NONE);
            var contested = open.getOrDefault(ref, List.of());
            out.add(new Weighed(ref, helix.get(ref), count.persons(), count.observations(), ranks.get(ref),
                    rulings.get(ref), contested, excludeContested && !contested.isEmpty()));
        }
        return order(out);
    }

    /**
     * Of the pains' latest ranks, those of one cohort only — the one that ranked the most of them, the latest on a tie
     * — and only when it ranked two or more: ranks from different rankings do not compare (ADR-090).
     */
    static Map<String, PainHelixWeights.Rank> cohortOf(Map<String, PainHelixWeights.Rank> ranks) {
        var byCohort = new LinkedHashMap<String, List<String>>();
        ranks.forEach((ref, rank) -> byCohort.computeIfAbsent(rank.cohortHash() + "|" + rank.enrichmentRef(),
                k -> new ArrayList<>()).add(ref));
        var best = byCohort.entrySet().stream()
                .max(Comparator.<Map.Entry<String, List<String>>>comparingInt(e -> e.getValue().size())
                        .thenComparing(Map.Entry::getKey))
                .filter(e -> e.getValue().size() >= 2).orElse(null);
        if (best == null) {
            return Map.of();
        }
        var out = new LinkedHashMap<String, PainHelixWeights.Rank>();
        best.getValue().forEach(ref -> out.put(ref, ranks.get(ref)));
        return out;
    }

    /** The given pains in {@link #ORDER}. */
    public static List<Weighed> order(Collection<Weighed> weighed) {
        return weighed.stream().sorted(ORDER).toList();
    }

    /** The public ids, weightiest first. */
    public List<String> ordered(Collection<String> painRefs) {
        return rank(painRefs).stream().map(Weighed::ref).toList();
    }

    /** The core pain of {@code painRefs}, and why; null when there is none. */
    public Choice choose(Collection<String> painRefs) {
        return choice(rank(painRefs));
    }

    /**
     * The core pain of pains already weighed, in their order: the first not kept from being chosen; null when there
     * are none. When every one is kept from it (contested, exclusion on), a choice of none, with why.
     */
    public static Choice choice(List<Weighed> ranked) {
        if (ranked == null || ranked.isEmpty()) {
            return null;
        }
        var core = ranked.stream().filter(w -> !w.excluded()).findFirst().orElse(null);
        if (core == null) {
            var all = ranked.stream().map(Weighed::ref).toList();
            return new Choice(null, "No pain is taken as the core pain: every one of them is contested ("
                    + contestsSaid(ranked) + "), and a contested pain is never chosen the core pain while "
                    + "edrak.pain.contested.exclude-from-core is on (ADR-095 §6.3). A person with authority over its "
                    + "area answers the contest first.", null, all);
        }
        var others = ranked.stream().filter(w -> w != core).toList();
        var over = others.stream().map(Weighed::ref).toList();
        // ADR-103 part A (audit B-4): only a person's ruling settles the core pain; without one the order is advice.
        var ruled = core.ruling() != null && core.ruling().core();
        return new Choice(core.ref(), whyAmong(core, others),
                core.helix() == null ? null : core.helix().enrichmentRef(), over, ruled,
                ruled ? core.ruling().ruledBy() : Choice.NONE);
    }

    private static String contestsSaid(List<Weighed> weighed) {
        return String.join(", ", weighed.stream().limit(5)
                .map(w -> w.ref() + (w.contests().isEmpty() ? "" : " " + String.join(" ", w.contests()))).toList())
                + (weighed.size() > 5 ? " and " + (weighed.size() - 5) + " more" : "");
    }

    /**
     * Why this pain is the core pain, with what the others say: a person's ruling outranks Helix, and the contested
     * pains set aside and the pains ruled not core are named with their references.
     */
    static String whyAmong(Weighed core, List<Weighed> others) {
        var over = others.stream().map(Weighed::ref).toList();
        var said = new StringBuilder(whyItself(core, over));
        var setAside = others.stream().filter(Weighed::excluded).toList();
        if (!setAside.isEmpty()) {
            said.append(" Set aside as contested until a person answers the contest (ADR-095 §6.3): ")
                    .append(contestsSaid(setAside)).append('.');
        }
        var ruledOut = others.stream().filter(w -> w.ruling() != null && !w.ruling().core()).toList();
        if (!ruledOut.isEmpty()) {
            said.append(" Ruled not core by a person: ").append(String.join(", ", ruledOut.stream().limit(5)
                    .map(w -> w.ref() + " (" + by(w.ruling()) + ", " + w.ruling().ref() + ")").toList())).append('.');
        }
        return said.toString();
    }

    private static String by(PainContests.CoreRuling r) {
        return r.ruledByFunction() == null ? r.ruledBy() : r.ruledByFunction();
    }

    /** Why this pain is the core pain, in one sentence. Helix is cited as Helix's advice, never as fact. */
    public static String why(Weighed core, List<String> over) {
        return whyItself(core, over);
    }

    private static String whyItself(Weighed core, List<String> over) {
        var said = new StringBuilder(core.ref()).append(" is taken as the core pain");
        var because = new ArrayList<String>();
        if (core.ruling() != null) {
            var r = core.ruling();
            because.add((r.core() ? "a person ruled it core"
                    : "a person ruled it not core, as every pain that could be chosen was") +" (" + by(r) + ", " + r.ref() + ": \"" + r.reason()
                    + "\"); a person's ruling decides, Helix only advises");
        }
        if (core.contested() && !core.excluded()) {
            because.add("it stands contested (" + String.join(", ", core.contests()) + "): recorded and shown, and "
                    + "not kept from the choice until ADR-095 ruling 3 is approved");
        }
        if (core.cohortRank() != null) {
            var r = core.cohortRank();
            because.add("Helix ranked it " + r.rank() + " of " + r.of() + " among the confirmed pains competing for "
                    + (r.cohort() == null ? "the same experience" : r.cohort().replaceFirst("^experience:", "")
                    .replaceFirst("^area:", "the area ")) + (r.tier() == null ? "" : ", tier " + r.tier()) + " ("
                    + HELIX_STANDING + (r.enrichmentRef() == null ? "" : ", " + r.enrichmentRef()) + ")");
        }
        if (core.helix() != null && (core.core() || core.importance() > 0)) {
            var judged = new ArrayList<String>();
            if (core.core()) {
                judged.add("core");
            }
            if (core.importance() > 0) {
                judged.add("of " + core.helix().importance().toUpperCase(Locale.ROOT) + " importance");
            }
            because.add("Helix weighed it " + String.join(" and ", judged) + " (" + HELIX_STANDING
                    + (core.helix().enrichmentRef() == null ? "" : ", " + core.helix().enrichmentRef()) + ")");
        }
        if (core.persons() > 0) {
            because.add(core.persons() + " " + (core.persons() == 1 ? "person" : "different people") + " met it ("
                    + core.observations() + " observation" + (core.observations() == 1 ? "" : "s") + ")");
        }
        if (because.isEmpty()) {
            because.add("nothing weighs one pain above another yet, so the first by id is taken");
        }
        said.append(": ").append(String.join("; ", because));
        if (over != null && !over.isEmpty()) {
            said.append(". Weighed below it: ").append(String.join(", ", over.stream().limit(5).toList()))
                    .append(over.size() > 5 ? " and " + (over.size() - 5) + " more" : "");
        }
        said.append('.');
        if (core.ruling() == null || !core.ruling().core()) {
            said.append(UNRULED);
        }
        return said.append(" A person confirms what is composed from it.").toString();
    }
}
