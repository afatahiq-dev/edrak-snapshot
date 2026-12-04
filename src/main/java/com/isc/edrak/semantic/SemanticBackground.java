package com.isc.edrak.semantic;

import com.isc.edrak.governance.LifecycleState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * How near any two unrelated objects of one plane of this corpus sit, under this
 * embedding profile (Architecture ruling R-A2, 2026-10-01; extended to any
 * object-type plane by ruling R-A4-02, 2026-10-02).
 *
 * <h2>What this is, and what it is not</h2>
 *
 * <p>This is a <strong>safety gate</strong>. It answers one question —
 * <em>is this candidate unusually close compared with the semantic background
 * of this projection?</em> — and it establishes <strong>semantic
 * distinctiveness</strong> only. Ruling R-A3 is explicit that it must not be
 * called relevance, and the naming here is deliberate: nothing in this class
 * says a candidate is relevant, bears on the question, or should be acted on.
 * Candidate discovery and relevance comprehension are different cognitive
 * faculties, and this is a noise filter in front of the first one.
 *
 * <p>Nor is it <strong>answerability</strong> or <strong>comprehension</strong>,
 * and Architecture asked for that said in as many words. A distinctive
 * candidate is a point that stands clear of its own corpus's background; it is
 * not evidence that the corpus can answer the question, and it is not a reading
 * of what the candidate says. Those are separate faculties with separate
 * evidence, and borrowing this statistic's number for either of them would be
 * the 0.50 mistake again, one level up.
 *
 * <h2>Why a constant could not work</h2>
 *
 * <p>Until 1 October a single cosine, 0.50, decided whether a retrieved
 * experience was worth interrupting a conversation about. Measured against the
 * live staging corpus that number was inside the noise: of the 66 pairs of
 * mutually unrelated experiences in the index, 63 scored at or above it, with
 * a median of 0.585. A query whose best match scored 0.564 therefore cleared
 * the floor while being <em>less</em> similar than two experiences picked at
 * random. The constant was not wrong by a little; it was measuring nothing.
 *
 * <p>A cosine has no absolute meaning. It depends on the model, on any
 * composition over it (bilingual averaging raises every pairwise score by
 * about 0.05 and narrows the spread by a sixth), on the language of the
 * corpus, and on how long the documents are. All of those have changed at
 * least once here and will change again. So the comparison is made against the
 * corpus itself, re-measured whenever the projection identity changes.
 *
 * <h2>One statistic, one plane at a time</h2>
 *
 * <p>The background is a property of <em>a plane under a projection</em>, never
 * of the index as a whole. Knowledge, experiences and Constitution principles
 * are differently written, differently long and differently many; their
 * pairwise distributions are three distributions, and a threshold derived from
 * one of them says nothing about the others. {@link #planeOf(String)} therefore
 * takes the object type and caches per {@code (profileId, objectType)} — which
 * is also what lets the knowledge plane be measured at all.
 *
 * <p>Knowledge measurement is <strong>shadow only</strong> under R-A4-02:
 * nothing gates, refuses or raises on it. It exists so that the question "does
 * the knowledge plane have a background, and where does a given recall sit in
 * it?" has a measured answer before anyone proposes acting on one.
 *
 * <p><em>Since 2026-10-12, by the owner's direction</em>, the knowledge plane's
 * <strong>median</strong> is acted on: knowledge answerability under a real
 * model requires the best candidate to exceed the lower of that median (once
 * the plane is measured) and {@link #wholeIndex()}'s, through
 * {@link SemanticFloor}, as similar-experience recall already did. The
 * knowledge plane's 95th percentile remains shadow only.
 *
 * <h2>Silence over a guess</h2>
 *
 * <p>Ruling R-A4: where the corpus is too small to establish a defensible
 * background distribution, prefer silence. {@link #experiencePlane()} and
 * {@link #distinctivenessFloor()} return empty in that case and every caller
 * must then say nothing, rather than fall back on a constant or surface the
 * least-distant point. A corpus of a dozen objects does not have a background;
 * pretending otherwise is how the original floor came to exist.
 *
 * <p>{@link #planeOf(String)} never returns empty: it returns a measurement
 * carrying a {@link BackgroundStatus} so a shadow reader can tell "no plane"
 * from "plane too small" from "measured". The judging callers keep the
 * {@code Optional}, because for them the only safe reading of anything but
 * {@link BackgroundStatus#MEASURED} is silence.
 */
@Service
public class SemanticBackground {

    private static final Logger log = LoggerFactory.getLogger(SemanticBackground.class);

    /**
     * How far above ordinary a candidate must sit, as a quantile of the
     * background distribution.
     *
     * <p>One number, deliberately, and a quantile rather than an offset:
     * ruling R-A5 forbids turning this into threshold mathematics. It says
     * "nearer than all but the closest 5% of unrelated pairs in this corpus",
     * which is a sentence a person can check against the data. It is not a
     * similarity score and it does not transfer between projections — that is
     * the point of deriving it rather than setting it.
     */
    private static final double DISTINCTIVE_QUANTILE = 0.95;

    /**
     * How many points of the plane are sampled for the distribution.
     *
     * <p>A thousand points is just under half a million pairs, which fixes the
     * 95th percentile far more tightly than any decision taken on it needs, and
     * it bounds the cost: the pairwise loop is quadratic and the plane is not.
     */
    private static final int SAMPLE_LIMIT = 1000;

    /**
     * How many rungs of the empirical distribution are kept for
     * {@link Measurement#percentileOf(double)}.
     *
     * <p>Half a million pairs is four megabytes per plane and there is no
     * reason to hold them: a thousand evenly spaced quantiles answer "what
     * share of the background sits below this cosine" to a tenth of a percent,
     * in eight kilobytes. Two planes cached for a ttl is then a rounding error,
     * which is the only way a per-plane statistic stays affordable as planes
     * are added.
     */
    private static final int LADDER_RUNGS = 1001;

    /**
     * The smallest corpus that gets a background at all.
     *
     * <p><strong>Not settled, and deliberately not a constant.</strong>
     * Architecture was explicit on 2 October that 30 is not an architectural
     * truth — it is the current working value, which is why it stays a
     * configuration property ({@code edrak.semantic.background.minimum-corpus},
     * default 30) and why every {@link Measurement} carries the value it was
     * judged against. Evidence, not this javadoc, should move it.
     *
     * <p>The reasoning behind the current value: thirty objects is 435 pairs,
     * which is enough for a 95th percentile that does not move when one object
     * is added. Below it the distribution is the sampling noise of a handful of
     * documents, and a gate derived from it would be a constant with extra
     * steps. The staging corpus held twelve experiences on 1 October, so this is
     * a live refusal and not a hypothetical one: the previous-experience
     * intervention stays silent there until the corpus grows, which is what
     * R-A4 asks for and what the Gainz incident argues for on its own.
     */
    private final int minimumCorpus;

    /** How long a measurement stands before it is taken again. */
    private final Duration ttl;

    private final SemanticIndex index;
    private final EmbeddingModel embeddingModel;
    private final Clock clock;

    /**
     * The last measurement of each plane, keyed by object type. One field per
     * plane, not one field for the index: the distributions are independent and
     * a knowledge measurement must never be able to answer an experience
     * question. Entries are validated against the live projection id before
     * use, so a re-embedding migration invalidates all of them at once.
     */
    private final Map<String, Measurement> planes = new ConcurrentHashMap<>();

    /**
     * One lock per cache key, so a measurement is taken once however many
     * recalls miss the cache together. The pairwise loop is quadratic in the
     * sample; twenty concurrent misses taking it twenty times is how a cold
     * cache becomes an outage. Per key and never across the map, so measuring
     * the knowledge plane never holds up a reader of the experience plane.
     */
    private final Map<String, Object> measuring = new ConcurrentHashMap<>();

    /**
     * How long a result that is <em>not</em> {@link BackgroundStatus#MEASURED}
     * stands ({@code edrak.semantic.background.unmeasured-ttl}, default 30
     * seconds).
     *
     * <p>Short on purpose. An UNAVAILABLE plane is usually a Qdrant blip, and an
     * INSUFFICIENT_SAMPLE one is often a recall that ran before the backfill
     * finished; holding either for the full ttl turned a one-second outage
     * into thirty minutes without a measured floor. Thirty seconds still keeps
     * a down index from being sampled on every recall.
     */
    private final Duration unmeasuredTtl;

    /** The default of {@code edrak.semantic.background.unmeasured-ttl}. */
    public static final Duration DEFAULT_UNMEASURED_TTL = Duration.ofSeconds(30);

    /**
     * The fewest pairs a stratum of {@link #wholeIndex()} needs before its
     * median counts. Ten pairs is five objects meeting themselves, or two
     * meeting five; below that a stratum's median is one or two cosines and
     * would vote with the weight of a measured distribution.
     */
    static final int MINIMUM_STRATUM_PAIRS = 10;

    /**
     * The smallest whole index that gets a background for
     * {@link #wholeIndex()}.
     *
     * <p>Smaller than {@link #minimumCorpus} on purpose, and only because of
     * what is read from it. The plane minimum of 30 exists for a 95th
     * percentile, which is decided by the closest twenty-odd pairs of the
     * distribution and moves when one object is added. The whole-index
     * background is read only at its <em>median</em>, which is decided by the
     * middle of the distribution: twelve objects are 66 pairs, the size of the
     * staging experience plane whose median (0.585) was itself the measurement
     * that retired the 0.50 constant on 1 October. A configuration property
     * ({@code edrak.semantic.background.minimum-index-corpus}, default 12) for
     * the same reason the plane minimum is one: evidence should move it.
     */
    private final int minimumIndexCorpus;

    /** The default of {@code edrak.semantic.background.minimum-index-corpus}; see {@link #minimumIndexCorpus}. */
    public static final int DEFAULT_MINIMUM_INDEX_CORPUS = 12;

    /** The cache key of {@link #wholeIndex()}: not an object type, so no plane can collide with it. */
    private static final String WHOLE_INDEX = "*";

    /** Every plane the index holds, in the order they are sampled for {@link #wholeIndex()}. */
    private static final List<String> ALL_PLANES = List.of(
            SemanticPayload.OBJECT_TYPE_EXPERIENCE,
            SemanticPayload.OBJECT_TYPE_KNOWLEDGE,
            SemanticPayload.OBJECT_TYPE_PRINCIPLE);

    public SemanticBackground(SemanticIndex index, EmbeddingModel embeddingModel, Clock clock,
                              int minimumCorpus, Duration ttl) {
        this(index, embeddingModel, clock, minimumCorpus, DEFAULT_MINIMUM_INDEX_CORPUS, ttl);
    }

    public SemanticBackground(SemanticIndex index, EmbeddingModel embeddingModel, Clock clock,
                              int minimumCorpus, int minimumIndexCorpus, Duration ttl) {
        this(index, embeddingModel, clock, minimumCorpus, minimumIndexCorpus, ttl, DEFAULT_UNMEASURED_TTL);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public SemanticBackground(SemanticIndex index, EmbeddingModel embeddingModel, Clock clock,
                              @Value("${edrak.semantic.background.minimum-corpus:30}") int minimumCorpus,
                              @Value("${edrak.semantic.background.minimum-index-corpus:12}") int minimumIndexCorpus,
                              @Value("${edrak.semantic.background.ttl:PT30M}") Duration ttl,
                              @Value("${edrak.semantic.background.unmeasured-ttl:PT30S}") Duration unmeasuredTtl) {
        this.index = index;
        this.embeddingModel = embeddingModel;
        this.clock = clock;
        this.minimumCorpus = minimumCorpus;
        this.minimumIndexCorpus = minimumIndexCorpus;
        this.ttl = ttl;
        this.unmeasuredTtl = unmeasuredTtl;
    }

    /**
     * The cached measurement under {@code key} if it still stands, otherwise a
     * fresh one — taken once per key however many callers miss together.
     */
    private Measurement cached(String key, java.util.function.Function<String, Measurement> measure) {
        var profileId = embeddingModel.profile().projectionCompatibilityId();
        var held = fresh(key, profileId);
        if (held != null) {
            return held;
        }
        synchronized (measuring.computeIfAbsent(key, k -> new Object())) {
            // Whoever held the lock may have measured while this caller waited.
            held = fresh(key, profileId);
            if (held != null) {
                return held;
            }
            var measured = measure.apply(profileId);
            planes.put(key, measured);
            return measured;
        }
    }

    private Measurement fresh(String key, String profileId) {
        var held = planes.get(key);
        if (held == null || !held.profileId().equals(profileId)) {
            return null;
        }
        var standing = held.status() == BackgroundStatus.MEASURED ? ttl : unmeasuredTtl;
        return Duration.between(held.measuredAt(), clock.instant()).compareTo(standing) < 0 ? held : null;
    }

    /**
     * The semantic background of one object-type plane — always an answer,
     * never {@code null} and never empty.
     *
     * @param objectType the value stored in the Qdrant payload field
     *                   {@link SemanticPayload#OBJECT_TYPE}:
     *                   {@code "EXPERIENCE"} or {@code "KNOWLEDGE"} today,
     *                   {@code "CONSTITUTION_PRINCIPLE"} if anyone asks for it.
     * @return the plane's measurement, whose {@link BackgroundStatus} says
     *         whether anything may be read from the numbers. A status other than
     *         {@link BackgroundStatus#MEASURED} carries {@code NaN} statistics on
     *         purpose, so a caller that ignores the status gets no number to
     *         misuse.
     * @throws IllegalArgumentException if the object type is null or blank. A
     *         plane has to be named: measuring "whatever the index happens to
     *         hold" is the mistake this method exists to prevent, and a silent
     *         neutral answer here would hide a caller's bug instead of showing
     *         it.
     */
    public Measurement planeOf(String objectType) {
        if (objectType == null || objectType.isBlank()) {
            throw new IllegalArgumentException("a semantic background is measured for a named object-type plane; "
                    + "got " + (objectType == null ? "null" : "a blank type"));
        }
        var plane = objectType.trim();
        return cached(plane, profileId -> measure(profileId, plane, List.of(plane), SAMPLE_LIMIT, minimumCorpus));
    }

    /**
     * The pairwise background of the whole index — every plane sampled
     * together — under this embedding profile. Always an answer, never empty.
     *
     * <p>Not a substitute for {@link #planeOf(String)}, and nothing that judges
     * <em>distinctiveness</em> may read it: the point of the class doc stands,
     * one plane's 95th percentile says nothing about another's. It exists for
     * a weaker question with a different reader. Similar-experience recall
     * ({@code ExperienceRecallFloor}) asks only whether a question's meaning
     * sits nearer an experience than two stored objects of this corpus
     * ordinarily sit to each other, and the experience plane alone is usually
     * too small to say (EdrakDev held two experiences on 12 October). Pairs
     * across planes are unrelated by construction — an experience and a
     * Constitution principle. Since 2026-10-12 knowledge answerability
     * ({@code AnswerabilityMeasure}) reads it the same way, through
     * {@link SemanticFloor}, and for the same weaker question.
     *
     * <h3>Stratified, so it does not drift with the corpus's shape</h3>
     *
     * <p>A pooled median over every pair is a median of whichever stratum has
     * the most pairs, and pairs grow with the square of a plane. On EdrakDev
     * the pooled median was 0.529 only because cross-plane pairs were
     * two-thirds of the 105; add three hundred knowledge entries on a handful
     * of topics and the knowledge-knowledge pairs are nearly all of them, and
     * the "background" becomes the knowledge plane's own ~0.6 or higher —
     * which would refuse the cross-lingual question (0.583) the floor was set
     * to admit. So the statistic is the <strong>median of the per-stratum
     * medians</strong>: one median for each pair of planes (EE, EK, EP, KK, KP,
     * PP) that has at least {@link #MINIMUM_STRATUM_PAIRS} pairs, and the
     * median of those. Each kind of pair gets one vote, however many objects
     * stand behind it, so the answer moves when the corpus changes in kind and
     * not when one plane merely grows.
     *
     * <p>The measurement's {@code median} is that stratified median. It carries
     * no 95th percentile and no distribution ({@code NaN} and empty): a pooled
     * percentile of a stratified sample would be the drift this avoids, and
     * nothing may judge distinctiveness on this measurement anyway.
     *
     * <p>Sampled evenly: each plane contributes at most a third of
     * {@link #SAMPLE_LIMIT}, so the pairwise cost stays bounded. Judged against
     * {@link #minimumIndexCorpus} points, which the measurement carries.
     */
    public Measurement wholeIndex() {
        return cached(WHOLE_INDEX, this::measureStratified);
    }

    private Measurement measureStratified(String profileId) {
        var now = clock.instant();
        var byPlane = new java.util.LinkedHashMap<String, List<float[]>>();
        try {
            for (var plane : ALL_PLANES) {
                byPlane.put(plane, distinct(index.samplePoints(filterFor(plane), SAMPLE_LIMIT / ALL_PLANES.size()))
                        .stream().map(v -> unit(v)).toList());
            }
        } catch (RuntimeException failure) {
            log.warn("Could not measure the stratified background of the whole index; experience recall will set "
                    + "the cosine aside rather than fall back on a constant: {}", failure.getMessage());
            return unmeasured(profileId, now, BackgroundStatus.UNAVAILABLE, 0, minimumIndexCorpus);
        }
        var points = byPlane.values().stream().mapToInt(List::size).sum();
        if (points == 0 && !collectionPresent()) {
            return unmeasured(profileId, now, BackgroundStatus.UNAVAILABLE, 0, minimumIndexCorpus);
        }
        if (points < minimumIndexCorpus) {
            log.info("The whole index holds {} points under profile {}; {} are needed before its background means "
                    + "anything.", points, profileId, minimumIndexCorpus);
            return unmeasured(profileId, now, BackgroundStatus.INSUFFICIENT_SAMPLE, points, minimumIndexCorpus);
        }
        var planesInOrder = new ArrayList<>(byPlane.keySet());
        var strata = new ArrayList<Double>();
        var strataNames = new ArrayList<String>();
        var totalPairs = 0;
        for (var i = 0; i < planesInOrder.size(); i++) {
            for (var j = i; j < planesInOrder.size(); j++) {
                var left = byPlane.get(planesInOrder.get(i));
                var right = byPlane.get(planesInOrder.get(j));
                var cosines = i == j ? withinCosines(left) : acrossCosines(left, right);
                totalPairs += cosines.length;
                if (cosines.length >= MINIMUM_STRATUM_PAIRS) {
                    strata.add(quantile(cosines, 0.50));
                    strataNames.add(planesInOrder.get(i) + "/" + planesInOrder.get(j));
                }
            }
        }
        if (strata.isEmpty()) {
            return unmeasured(profileId, now, BackgroundStatus.INSUFFICIENT_SAMPLE, points, minimumIndexCorpus);
        }
        var medians = strata.stream().mapToDouble(Double::doubleValue).sorted().toArray();
        var median = quantile(medians, 0.50);
        log.info("Stratified background of the whole index under {}: {} points, {} pairs, strata {} with medians {}, "
                + "median of medians {}.", profileId, points, totalPairs, strataNames, strata, round(median));
        return new Measurement(profileId, now, BackgroundStatus.MEASURED, points, totalPairs,
                median, Double.NaN, minimumIndexCorpus);
    }

    private static SemanticSearchFilter filterFor(String plane) {
        return new SemanticSearchFilter(statesOf(plane),
                com.isc.edrak.common.Classification.RESTRICTED, List.of(), null)
                .forObjectType(plane);
    }

    /**
     * One vector per object. The experience plane is sampled over CONFIRMED
     * and PROPOSED, so an experience with an open revision is two points of
     * one object; pairing them would add a near-1.0 "unrelated" pair to the
     * background for every revision in flight. The first point of each object
     * is kept. A point without an object id is kept as it is.
     */
    private static List<float[]> distinct(List<SemanticIndex.SampledPoint> points) {
        var seen = new java.util.HashSet<java.util.UUID>();
        var kept = new ArrayList<float[]>(points.size());
        for (var point : points) {
            if (point.canonicalObjectId() == null || seen.add(point.canonicalObjectId())) {
                kept.add(point.vector());
            }
        }
        return kept;
    }

    private static double[] withinCosines(List<float[]> units) {
        var pairs = new double[units.size() * (units.size() - 1) / 2];
        var at = 0;
        for (var i = 0; i < units.size(); i++) {
            for (var j = i + 1; j < units.size(); j++) {
                pairs[at++] = dot(units.get(i), units.get(j));
            }
        }
        Arrays.sort(pairs);
        return pairs;
    }

    private static double[] acrossCosines(List<float[]> left, List<float[]> right) {
        var pairs = new double[left.size() * right.size()];
        var at = 0;
        for (var a : left) {
            for (var b : right) {
                pairs[at++] = dot(a, b);
            }
        }
        Arrays.sort(pairs);
        return pairs;
    }

    /**
     * What the background of the experience plane looks like right now, or
     * empty when there is not enough of a corpus to say.
     *
     * <p>Unchanged behaviour, and the shape the previous-experience trigger
     * reads: empty unless the status is {@link BackgroundStatus#MEASURED}. The
     * caller that gets an empty answer must stay silent. It must not substitute
     * a constant: that is the behaviour being removed.
     */
    public java.util.Optional<Measurement> experiencePlane() {
        var measured = planeOf(SemanticPayload.OBJECT_TYPE_EXPERIENCE);
        return measured.status() == BackgroundStatus.MEASURED
                ? java.util.Optional.of(measured) : java.util.Optional.empty();
    }

    /**
     * The cosine a candidate must exceed to count as distinctive in the
     * experience plane, or empty when the corpus cannot support the judgement.
     */
    public java.util.OptionalDouble distinctivenessFloor() {
        return experiencePlane()
                .map(m -> java.util.OptionalDouble.of(m.p95()))
                .orElseGet(java.util.OptionalDouble::empty);
    }

    private Measurement measure(String profileId, String objectType, List<String> sampledPlanes,
                                int perPlaneLimit, int minimumCorpus) {
        var now = clock.instant();
        var points = new ArrayList<SemanticIndex.SampledPoint>();
        try {
            // Every point the plane holds, institutional and working memory
            // alike: the background is a property of the projection, not of one
            // caller's clearance, and nothing about it is returned to a caller —
            // only a threshold and a percentile derived from it.
            for (var plane : sampledPlanes) {
                points.addAll(index.samplePoints(filterFor(plane), perPlaneLimit));
            }
        } catch (RuntimeException failure) {
            log.warn("Could not measure the semantic background of the {} plane; retrieval will stay silent rather "
                    + "than fall back on a constant: {}", objectType, failure.getMessage());
            return unmeasured(profileId, now, BackgroundStatus.UNAVAILABLE, 0, minimumCorpus);
        }
        var vectors = distinct(points);
        if (vectors.isEmpty() && !collectionPresent()) {
            // No collection is a different fact from a small collection: there
            // is nothing to grow, and the fix is a deployment one.
            log.debug("No semantic collection, so the {} plane has no background to measure under profile {}.",
                    objectType, profileId);
            return unmeasured(profileId, now, BackgroundStatus.UNAVAILABLE, 0, minimumCorpus);
        }
        if (vectors.size() < minimumCorpus) {
            log.info("The {} plane holds {} points under profile {}; {} are needed before a background distribution "
                            + "means anything, so semantic distinctiveness cannot be judged and any caller that "
                            + "would have judged on it stays silent (ruling R-A4).",
                    objectType, vectors.size(), profileId, minimumCorpus);
            return unmeasured(profileId, now, BackgroundStatus.INSUFFICIENT_SAMPLE, vectors.size(), minimumCorpus);
        }
        var pairs = pairwiseCosines(vectors);
        var median = quantile(pairs, 0.50);
        var distinctive = quantile(pairs, DISTINCTIVE_QUANTILE);
        log.info("Semantic background of the {} plane under {}: {} points, {} pairs, median {}, distinctive above {}.",
                objectType, profileId, vectors.size(), pairs.length, round(median), round(distinctive));
        return new Measurement(profileId, now, BackgroundStatus.MEASURED, vectors.size(), pairs.length,
                median, distinctive, minimumCorpus, ladder(pairs));
    }

    private static Measurement unmeasured(String profileId, Instant now, BackgroundStatus status, int points,
                                          int minimumCorpus) {
        return new Measurement(profileId, now, status, points, 0, Double.NaN, Double.NaN, minimumCorpus);
    }

    /**
     * Which lifecycle states belong in a plane's background.
     *
     * <p>Experiences keep the two states they have always been measured over:
     * a proposed experience is already a candidate the retrieval can return, so
     * leaving it out would measure a different corpus from the one being
     * searched. Knowledge is the opposite — recall is CONFIRMED-only by default
     * ({@link SemanticSearchFilter}), and a background that included proposals
     * would be a distribution over text no recall can reach.
     */
    private static List<LifecycleState> statesOf(String objectType) {
        return SemanticPayload.OBJECT_TYPE_EXPERIENCE.equals(objectType)
                ? List.of(LifecycleState.CONFIRMED, LifecycleState.PROPOSED)
                : List.of(LifecycleState.CONFIRMED);
    }

    /** An absent collection is {@code UNAVAILABLE}; a failing check is too. */
    private boolean collectionPresent() {
        try {
            return index.collectionExists();
        } catch (RuntimeException failure) {
            return false;
        }
    }

    /**
     * Every pairwise cosine among the sampled points. The vectors are unit
     * length under every profile in use, but normalising here costs little and
     * means a future profile that does not normalise cannot silently distort
     * the distribution the gate is derived from.
     */
    private static double[] pairwiseCosines(List<float[]> vectors) {
        var units = new ArrayList<float[]>(vectors.size());
        for (var vector : vectors) {
            units.add(unit(vector));
        }
        var pairs = new double[units.size() * (units.size() - 1) / 2];
        var at = 0;
        for (var i = 0; i < units.size(); i++) {
            for (var j = i + 1; j < units.size(); j++) {
                pairs[at++] = dot(units.get(i), units.get(j));
            }
        }
        Arrays.sort(pairs);
        return pairs;
    }

    /**
     * The sorted distribution, downsampled to a fixed ladder of quantiles.
     *
     * <p>Ascending, first rung the minimum pair and last rung the maximum, so
     * {@link Measurement#percentileOf(double)} can invert it by bracketing. A
     * plane smaller than the ladder keeps its pairs as they are.
     *
     * @param sorted ascending
     */
    private static double[] ladder(double[] sorted) {
        if (sorted.length <= LADDER_RUNGS) {
            return sorted.clone();
        }
        var rungs = new double[LADDER_RUNGS];
        for (var k = 0; k < LADDER_RUNGS; k++) {
            rungs[k] = quantile(sorted, k / (double) (LADDER_RUNGS - 1));
        }
        return rungs;
    }

    private static float[] unit(float[] vector) {
        var norm = 0.0;
        for (var value : vector) {
            norm += (double) value * value;
        }
        norm = Math.sqrt(norm);
        if (norm == 0.0) {
            return vector;
        }
        var scaled = new float[vector.length];
        for (var i = 0; i < vector.length; i++) {
            scaled[i] = (float) (vector[i] / norm);
        }
        return scaled;
    }

    private static double dot(float[] left, float[] right) {
        var sum = 0.0;
        var n = Math.min(left.length, right.length);
        for (var i = 0; i < n; i++) {
            sum += (double) left[i] * right[i];
        }
        return sum;
    }

    /** @param sorted ascending */
    private static double quantile(double[] sorted, double q) {
        if (sorted.length == 0) {
            return Double.NaN;
        }
        var position = q * (sorted.length - 1);
        var lower = (int) Math.floor(position);
        var upper = (int) Math.ceil(position);
        if (lower == upper) {
            return sorted[lower];
        }
        return sorted[lower] + (position - lower) * (sorted[upper] - sorted[lower]);
    }

    private static double round(double value) {
        return Math.round(value * 1000.0) / 1000.0;
    }

    /**
     * One measurement of one plane's background.
     *
     * <p>A measurement is immutable and self-describing: it carries the
     * projection it was taken under, the moment it was taken, and the minimum
     * corpus it was judged against, so a reader a week later can tell whether
     * the refusal they are looking at was the corpus or the configuration.
     *
     * @param profileId     the projection this was measured under; a different one invalidates it
     * @param measuredAt    when it was taken; a measurement older than the ttl is re-taken
     * @param status        whether anything may be read from the numbers at all
     * @param points        how many objects were sampled
     * @param pairs         how many unrelated pairs that gave
     * @param median        the middle of the background distribution — what "ordinary" looks like here
     * @param p95           the cosine a candidate must exceed to be unusual in this corpus
     * @param minimumCorpus the smallest corpus that would have been measured; configurable, not settled
     * @param distribution  the background downsampled to a sorted quantile ladder, for
     *                      {@link #percentileOf(double)}; empty unless the status is
     *                      {@link BackgroundStatus#MEASURED}
     */
    public record Measurement(String profileId, Instant measuredAt, BackgroundStatus status, int points, int pairs,
                              double median, double p95, int minimumCorpus, double[] distribution) {

        /**
         * A measurement without its distribution — the shape every caller
         * documents and constructs. It answers {@link #isDistinctive(double)}
         * and {@link #describe(double)} exactly as the nine-component form
         * does; only {@link #percentileOf(double)} needs the ladder, and says
         * so by returning {@code NaN} without it.
         */
        public Measurement(String profileId, Instant measuredAt, BackgroundStatus status, int points, int pairs,
                           double median, double p95, int minimumCorpus) {
            this(profileId, measuredAt, status, points, pairs, median, p95, minimumCorpus, new double[0]);
        }

        public Measurement {
            distribution = distribution == null ? new double[0] : distribution;
        }

        /**
         * A copy: the background a judgement was made against must not be
         * editable by whoever reads it.
         */
        public double[] distribution() {
            return distribution.clone();
        }

        /**
         * Whether a candidate's cosine stands out against this corpus's own
         * background. False unless the background was measured: an unmeasured
         * plane cannot make anything distinctive.
         */
        public boolean isDistinctive(double cosine) {
            return status == BackgroundStatus.MEASURED && cosine > p95;
        }

        /**
         * Where a cosine sits in this plane's background: the share of
         * background pairs below it, 0..1.
         *
         * <p>The companion to {@link #isDistinctive(double)}, and the reason
         * shadow measurement is worth taking. The boolean says only "past the
         * 95th percentile or not", which cannot distinguish a candidate that
         * barely cleared the gate from one far outside the corpus's experience,
         * and cannot show how far below the gate a refused candidate sat.
         * Reading the percentile over a few hundred turns is how anyone learns
         * whether 0.95 is the right rung — which is a question for evidence,
         * not for this class.
         *
         * @return 0..1, interpolated within the stored quantile ladder;
         *         {@code NaN} unless the status is
         *         {@link BackgroundStatus#MEASURED} and the ladder is present
         *         — there is no honest percentile against a distribution that
         *         was never measured.
         */
        public double percentileOf(double cosine) {
            if (status != BackgroundStatus.MEASURED || distribution.length == 0 || Double.isNaN(cosine)) {
                return Double.NaN;
            }
            if (distribution.length == 1) {
                return cosine > distribution[0] ? 1.0 : 0.0;
            }
            var above = lowerBound(cosine);
            if (above == 0) {
                return 0.0;
            }
            if (above == distribution.length) {
                return 1.0;
            }
            var span = distribution[above] - distribution[above - 1];
            var within = span <= 0.0 ? 0.0 : (cosine - distribution[above - 1]) / span;
            var share = (above - 1 + within) / (distribution.length - 1);
            return Math.min(1.0, Math.max(0.0, share));
        }

        /** The first rung at or above {@code cosine}; the ladder is ascending. */
        private int lowerBound(double cosine) {
            var low = 0;
            var high = distribution.length;
            while (low < high) {
                var mid = (low + high) >>> 1;
                if (distribution[mid] < cosine) {
                    low = mid + 1;
                } else {
                    high = mid;
                }
            }
            return low;
        }

        /** The sentence that goes into an intervention's rule, so the judgement can be argued with. */
        public String describe(double cosine) {
            if (status != BackgroundStatus.MEASURED) {
                return "semantic distinctiveness: not judged — this projection's background is %s (%d points sampled, "
                        .formatted(status, points)
                        + "%d needed, profile %s)".formatted(minimumCorpus, profileId);
            }
            return "semantic distinctiveness: cosine %.3f against this projection's background of %d pairs "
                    .formatted(cosine, pairs)
                    + "(median %.3f, distinctive above %.3f, this cosine at the %.1fth percentile of the background, "
                    .formatted(median, p95, percentileOf(cosine) * 100.0)
                    + "profile %s)".formatted(profileId);
        }
    }
}
