package com.isc.edrak.pain;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What Helix last said of each pain it weighed (PAIN_WEIGHT, ADR-053 amendment 2), read straight from
 * {@code enrichment_suggestion} so a list of pains costs one query rather than one enrichment history each — and,
 * since ADR-090, what the world says of it, the experiences built to solve it, and its place among the confirmed pains
 * competing with it (PAIN_RANK).
 *
 * <p>Merges are followed (ADR-090): a pain merged into another carries its weighing to the survivor, and the
 * survivor's own weighing, when it has one, comes first. Asked about a merged pain, the answer is its survivor's.
 *
 * <p>It is an outside agent's view at 0.5, said as such wherever it goes: never ISC's knowledge, never the pain's
 * confirmation, and never a reason to change the pain's own state. Shown beside a pain in {@code edrak.recall_pains},
 * in the console, and in what EdrakQi offers a customer conversation of an expert's pain (ADR-077).
 */
@Component
public class PainHelixWeights {

    /** Said with every weight, in these words (the same as {@code PAIN_WEIGHED}'s notice). */
    public static final String STANDING = "an outside agent's view at 0.5, not ISC's knowledge";
    /** At most this many of Helix's similar pains and places travel with a weight: enough to ask with. */
    static final int MOST = 3;

    /**
     * Each asked pain's merge chain: the pain asked about resolved to its final survivor, then every pain merged into
     * that survivor, the survivor itself first ({@code own}). {@code union}, not {@code union all}: a merge cycle on the
     * record ends the walk instead of hanging it.
     */
    static final String CHAIN = """
            with recursive up(asked, pain_id) as (
                select p.public_id, p.id from pain p where p.public_id = any(?)
                union
                select u.asked, p.merged_into from up u join pain p on p.id = u.pain_id where p.merged_into is not null
            ), survivor as (
                select u.asked, u.pain_id from up u join pain p on p.id = u.pain_id where p.merged_into is null
            ), down(asked, survivor_id, member_id) as (
                select s.asked, s.pain_id, s.pain_id from survivor s
                union
                select d.asked, d.survivor_id, c.id from down d join pain c on c.merged_into = d.member_id
            ), members as (
                select d.asked, m.public_id as member, (d.member_id = d.survivor_id) as own
                from down d join pain m on m.id = d.member_id
            )
            """;

    /** Where Helix says a pain like this is met: its words, kept as data. */
    public record Place(String organisation, String country) {
    }

    /** What the world says of a pain (ADR-090): prevalence, where, and evidence with its sources. Helix's words. */
    public record World(String prevalence, String where, List<Evidence> evidence) {

        public World {
            evidence = evidence == null ? List.of() : List.copyOf(evidence);
        }
    }

    public record Evidence(String text, String source) {
    }

    /** An experience built to solve the pain, filed as Helix's experience suggestion ({@code SUG-}). */
    public record Built(String ref, String name, String who, String where, String how, String transactionPattern,
                        String basis) {

        public Built(String ref, String name, String who, String where, String how, String transactionPattern) {
            this(ref, name, who, where, how, transactionPattern, null);
        }
    }

    /**
     * Why Helix judged the pain real, or core, apart (ADR-103 amendment 2, P3): its words, OBSERVED or INFERRED (null
     * when it did not say) and its sources. Null on a weighing asked before revision 3.
     */
    public record HelixReason(String text, String basis, List<HelixSource> sources) {

        public HelixReason {
            sources = sources == null ? List.of() : List.copyOf(sources);
        }
    }

    /** Where Helix says something it offered comes from: a title and an address, as it gave them (ADR-053 am. 7). */
    public record HelixSource(String title, String url) {
    }

    /**
     * Another explanation of the pain Helix offered (ADR-053 amendment 7): another core pain it may be a symptom of,
     * why, and on what. Filed as its own suggestion ({@code ref}, a {@code SUG-} of kind ALTERNATIVE).
     */
    public record HelixAlternative(String ref, String hypothesis, String why, List<HelixSource> sources) {

        public HelixAlternative {
            sources = sources == null ? List.of() : List.copyOf(sources);
        }
    }

    /** A challenge to the pain as stated, its evidence and sources; a {@code SUG-} of kind CHALLENGE. */
    public record HelixChallenge(String ref, String challenge, String evidence, List<HelixSource> sources) {

        public HelixChallenge {
            sources = sources == null ? List.of() : List.copyOf(sources);
        }
    }

    /** A way to test which explanation holds and what it would show; a {@code SUG-} of kind EXPERIMENT. */
    public record HelixExperiment(String ref, String experiment, String whatItWouldShow, List<HelixSource> sources) {

        public HelixExperiment {
            sources = sources == null ? List.of() : List.copyOf(sources);
        }
    }

    /**
     * The pain's place among the confirmed pains competing with it (PAIN_RANK, ADR-090).
     *
     * @param rank         1 for the most pressing
     * @param of           how many were ranked together
     * @param tier         A, B or C; null when Helix gave none
     * @param cohort       what they compete for: {@code experience:EXP-…} or {@code area:…}
     * @param cohortHash   which set of pains and versions was ranked
     * @param enrichmentRef the ENR- of the ranking
     */
    public record Rank(int rank, int of, String tier, String why, String cohort, String cohortHash,
                       String enrichmentRef) {
    }

    /**
     * Helix's latest weighing of one pain. Each judgement is null when it made none.
     *
     * @param importance HIGH, MEDIUM or LOW
     * @param severity   HIGH (it blocks the outcome or costs money or time weekly), MEDIUM or LOW (ADR-090)
     * @param frequency  HIGH (weekly or more), MEDIUM (about monthly) or LOW (ADR-090)
     * @param weighedRef the pain the weighing was of: the one asked about, or a pain merged into it
     * @param alternatives other explanations of the pain Helix offered, each a {@code SUG-} (ADR-053 amendment 7)
     * @param challenges   challenges to the pain as stated, each a {@code SUG-}
     * @param experiments  ways to test which explanation holds, each a {@code SUG-}
     */
    public record Helix(String importance, Boolean real, Boolean core, Boolean reportedWorldwide,
                        List<String> similarPains, List<Place> seenIn, String enrichmentRef, String standing,
                        String severity, String frequency, String reasoning, World world, List<Built> builtExperiences,
                        String weighedRef, List<HelixAlternative> alternatives, List<HelixChallenge> challenges,
                        List<HelixExperiment> experiments, HelixReason whyReal, HelixReason whyCore) {

        public Helix(String importance, Boolean real, Boolean core, Boolean reportedWorldwide,
                     List<String> similarPains, List<Place> seenIn, String enrichmentRef, String standing,
                     String severity, String frequency, String reasoning, World world, List<Built> builtExperiences,
                     String weighedRef, List<HelixAlternative> alternatives, List<HelixChallenge> challenges,
                     List<HelixExperiment> experiments) {
            this(importance, real, core, reportedWorldwide, similarPains, seenIn, enrichmentRef, standing, severity,
                    frequency, reasoning, world, builtExperiences, weighedRef, alternatives, challenges, experiments,
                    null, null);
        }

        public Helix {
            similarPains = similarPains == null ? List.of() : List.copyOf(similarPains);
            seenIn = seenIn == null ? List.of() : List.copyOf(seenIn);
            builtExperiences = builtExperiences == null ? List.of() : List.copyOf(builtExperiences);
            alternatives = alternatives == null ? List.of() : List.copyOf(alternatives);
            challenges = challenges == null ? List.of() : List.copyOf(challenges);
            experiments = experiments == null ? List.of() : List.copyOf(experiments);
        }

        public Helix(String importance, Boolean real, Boolean core, Boolean reportedWorldwide,
                     List<String> similarPains, List<Place> seenIn, String enrichmentRef, String standing,
                     String severity, String frequency, String reasoning, World world, List<Built> builtExperiences,
                     String weighedRef) {
            this(importance, real, core, reportedWorldwide, similarPains, seenIn, enrichmentRef, standing, severity,
                    frequency, reasoning, world, builtExperiences, weighedRef, List.of(), List.of(), List.of());
        }

        /** The same weighing without the experiences built to solve it. */
        public Helix withoutBuilt() {
            return new Helix(importance, real, core, reportedWorldwide, similarPains, seenIn, enrichmentRef, standing,
                    severity, frequency, reasoning, world, List.of(), weighedRef, alternatives, challenges,
                    experiments, whyReal, whyCore);
        }

        public Helix(String importance, Boolean real, Boolean core, Boolean reportedWorldwide,
                     List<String> similarPains, List<Place> seenIn, String enrichmentRef, String standing) {
            this(importance, real, core, reportedWorldwide, similarPains, seenIn, enrichmentRef, standing, null, null,
                    null, null, List.of(), null);
        }

        /** Real, and core or of high importance: what makes Helix's view count as weight (ADR-077). */
        public boolean weighty() {
            return Boolean.TRUE.equals(real)
                    && (Boolean.TRUE.equals(core) || "HIGH".equalsIgnoreCase(importance == null ? "" : importance));
        }

        /** HIGH and core rank above either alone; for ties only. */
        public int rank() {
            var high = "HIGH".equalsIgnoreCase(importance == null ? "" : importance);
            return (high ? 1 : 0) + (Boolean.TRUE.equals(core) ? 1 : 0);
        }
    }

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public PainHelixWeights(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * The latest weighing of each of {@code painRefs} that Helix weighed, merges followed: the survivor's own first,
     * else the latest of a pain merged into it. A pain never weighed is absent.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Helix> of(Collection<String> painRefs) {
        var out = new LinkedHashMap<String, Helix>();
        if (painRefs == null || painRefs.isEmpty()) {
            return out;
        }
        jdbc.query(CHAIN + """
                        select distinct on (m.asked) m.asked, s.object_ref, s.weight::text as weight,
                               s.seen_in::text as seen_in, r.public_id as request
                        from members m join enrichment_suggestion s on s.object_ref = m.member
                        join enrichment_request r on r.id = s.request_id
                        where s.object_kind = 'PAIN_WEIGHT'
                        order by m.asked, m.own desc, s.created_at desc, s.position""",
                rs -> {
                    Map<String, Object> w;
                    List<Object> places;
                    try {
                        w = rs.getString("weight") == null ? Map.of()
                                : (Map<String, Object>) json.readValue(rs.getString("weight"), Map.class);
                        places = rs.getString("seen_in") == null ? List.of()
                                : (List<Object>) json.readValue(rs.getString("seen_in"), List.class);
                    } catch (RuntimeException unreadable) {
                        return;
                    }
                    out.put(rs.getString("asked"), helix(w, places, rs.getString("request"),
                            rs.getString("object_ref")));
                }, (Object) painRefs.toArray(String[]::new));
        return out;
    }

    /**
     * Each pain's latest place among the confirmed pains competing with it (PAIN_RANK, ADR-090), merges followed as
     * for {@link #of}. A pain never ranked is absent.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Rank> ranks(Collection<String> painRefs) {
        var out = new LinkedHashMap<String, Rank>();
        if (painRefs == null || painRefs.isEmpty()) {
            return out;
        }
        jdbc.query(CHAIN + """
                        select distinct on (m.asked) m.asked, s.weight::text as weight, r.public_id as request
                        from members m join enrichment_suggestion s on s.object_ref = m.member
                        join enrichment_request r on r.id = s.request_id
                        where s.object_kind = 'PAIN_RANK'
                        order by m.asked, m.own desc, s.created_at desc, s.position""",
                rs -> {
                    Map<String, Object> w;
                    try {
                        w = (Map<String, Object>) json.readValue(rs.getString("weight"), Map.class);
                    } catch (RuntimeException unreadable) {
                        return;
                    }
                    if (w.get("rank") instanceof Number rank && w.get("of") instanceof Number of) {
                        out.put(rs.getString("asked"), new Rank(rank.intValue(), of.intValue(), text(w.get("tier")),
                                text(w.get("why")), text(w.get("cohort")), text(w.get("cohortHash")),
                                rs.getString("request")));
                    }
                }, (Object) painRefs.toArray(String[]::new));
        return out;
    }

    static Helix helix(Map<String, Object> w, List<Object> places, String request) {
        return helix(w, places, request, null);
    }

    static Helix helix(Map<String, Object> w, List<Object> places, String request, String weighedRef) {
        var similar = w.get("similarPains") instanceof List<?> l
                ? l.stream().filter(s -> s != null).map(String::valueOf).limit(MOST).toList() : List.<String>of();
        var seen = new ArrayList<Place>();
        for (var p : places) {
            if (p instanceof Map<?, ?> m && seen.size() < MOST) {
                seen.add(new Place(m.get("organisation") == null ? null : String.valueOf(m.get("organisation")),
                        m.get("country") == null ? null : String.valueOf(m.get("country"))));
            }
        }
        World world = null;
        if (w.get("world") instanceof Map<?, ?> wm) {
            var evidence = new ArrayList<Evidence>();
            if (wm.get("evidence") instanceof List<?> items) {
                for (var item : items) {
                    if (item instanceof Map<?, ?> e && e.get("text") != null) {
                        evidence.add(new Evidence(text(e.get("text")), text(e.get("source"))));
                    }
                }
            }
            world = new World(text(wm.get("prevalence")), text(wm.get("where")), evidence);
        }
        var built = new ArrayList<Built>();
        if (w.get("builtExperiences") instanceof List<?> items) {
            for (var item : items) {
                if (item instanceof Map<?, ?> b && b.get("name") != null) {
                    built.add(new Built(text(b.get("ref")), text(b.get("name")), text(b.get("who")),
                            text(b.get("where")), text(b.get("how")), text(b.get("transactionPattern")),
                            text(b.get("basis"))));
                }
            }
        }
        var alternatives = new ArrayList<HelixAlternative>();
        for (var o : items(w.get("alternatives"), "hypothesis")) {
            alternatives.add(new HelixAlternative(text(o.get("ref")), text(o.get("hypothesis")), text(o.get("why")),
                    sources(o.get("sources"))));
        }
        var challenges = new ArrayList<HelixChallenge>();
        for (var o : items(w.get("challenges"), "challenge")) {
            challenges.add(new HelixChallenge(text(o.get("ref")), text(o.get("challenge")), text(o.get("evidence")),
                    sources(o.get("sources"))));
        }
        var experiments = new ArrayList<HelixExperiment>();
        for (var o : items(w.get("experiments"), "experiment")) {
            experiments.add(new HelixExperiment(text(o.get("ref")), text(o.get("experiment")),
                    text(o.get("whatItWouldShow")), sources(o.get("sources"))));
        }
        return new Helix(level(w.get("importance")), bool(w.get("real")), bool(w.get("core")),
                bool(w.get("reportedWorldwide")), similar, seen, request, STANDING, level(w.get("severity")),
                level(w.get("frequency")), text(w.get("reasoning")), world, built, weighedRef, alternatives,
                challenges, experiments, reason(w.get("whyReal")), reason(w.get("whyCore")));
    }

    /** The objects of a weighing's list that carry {@code said}; anything else in it is passed over. */
    private static List<Map<?, ?>> items(Object list, String said) {
        var out = new ArrayList<Map<?, ?>>();
        if (list instanceof List<?> items) {
            for (var item : items) {
                if (item instanceof Map<?, ?> m && m.get(said) != null) {
                    out.add(m);
                }
            }
        }
        return out;
    }

    /** {@code {"basis", "why", "sources"}} as the weighing keeps it (P3); null when it was not said. */
    private static HelixReason reason(Object value) {
        if (!(value instanceof Map<?, ?> m) || (m.get("why") == null && m.get("basis") == null)) {
            return null;
        }
        return new HelixReason(text(m.get("why")), text(m.get("basis")), sources(m.get("sources")));
    }

    private static List<HelixSource> sources(Object list) {
        var out = new ArrayList<HelixSource>();
        if (list instanceof List<?> items) {
            for (var item : items) {
                if (item instanceof Map<?, ?> m && (m.get("title") != null || m.get("url") != null)) {
                    out.add(new HelixSource(text(m.get("title")), text(m.get("url"))));
                }
            }
        }
        return out;
    }

    private static String level(Object value) {
        return value == null ? null : String.valueOf(value).strip().toUpperCase(Locale.ROOT);
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static Boolean bool(Object value) {
        return value instanceof Boolean b ? b : null;
    }
}
