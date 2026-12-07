package com.isc.edrak.manufacturing;

import com.isc.edrak.common.Classification;
import com.isc.edrak.common.ContentHash;
import com.isc.edrak.directed.DirectiveModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Ruling A6 (Architecture, 1 November 2026): before a Helix draft becomes institutional knowledge, it is checked
 * against what the experience already holds as confirmed. On EXP-00000059 a one-click accept filed "charity first"
 * word for word against TXP-00000329's "a charity or a willing customer claims it"; nothing surfaced the conflict.
 *
 * <p>The candidates are found by explicit relationship to the experience, never by similarity: the confirmed
 * transaction patterns that name it (summary, money flow, settlement, each trust and dispute rule), its own confirmed
 * version (intent, outcomes), the confirmed pains linked to it, knowledge confirmed for it, its confirmed decisions,
 * and the principles it names. The server's model judges, for the words against each candidate, whether they
 * contradict, and must quote both; a quote not found where it says is discarded. The outcome is
 * <ul>
 *   <li>CLEAR: every candidate judged, no conflict;</li>
 *   <li>CONFLICT: at least one, with the record, its version and both statements;</li>
 *   <li>UNRESOLVED: no model, a timeout, an answer out of shape, or a candidate left unjudged. Never shown or stored
 *       as CLEAR.</li>
 * </ul>
 * The check explains; it never edits, supersedes or ranks a confirmed record (A6: not a new authority).
 */
@Service
public class ConsistencyCheck {

    private static final Logger log = LoggerFactory.getLogger(ConsistencyCheck.class);

    public static final String CLEAR = "CLEAR";
    public static final String CONFLICT = "CONFLICT";
    public static final String UNRESOLVED = "UNRESOLVED";

    /** C-10: why a check is left to a person when the model answering runs outside ISC. */
    static final String WORDS_ABOVE_CEILING = "the words carry a confidentiality marker and the model runs outside ISC: "
            + "not sent";
    static final String RECORDS_ABOVE_CEILING = "some confirmed records are above the ceiling for the model outside "
            + "ISC and were not shown to it";

    static final Duration TIMEOUT = Duration.ofSeconds(60);
    static final Duration REMEMBERED = Duration.ofMinutes(15);
    static final int MAX_TOKENS = 1500;

    static final String SYSTEM = """
            You check whether a proposed statement contradicts statements an organisation has already confirmed. \
            A contradiction is when both cannot hold at once (an order where the record says there is none, a party \
            or a rule the record excludes, a different responsible party, a different amount or condition). A \
            statement that adds detail the record does not mention is not a contradiction. Judge every candidate. \
            Answer with JSON only, no prose: {"judged": ["<ref of every candidate you judged>"], "conflicts": \
            [{"ref": "<the candidate's ref>", "record": "<exact words from the candidate>", "draft": "<exact words \
            from the proposed statement>", "why": "<one sentence>"}]}. Quote exactly; never paraphrase.""";

    /** One confirmed statement the words are checked against. */
    public record ConsistencyCandidate(String ref, String kind, String statement,
                                       @com.fasterxml.jackson.annotation.JsonIgnore Classification classification) {

        public ConsistencyCandidate(String ref, String kind, String statement) {
            this(ref, kind, statement, null);
        }
    }

    /** One conflict, as the model named it and the record bears out. */
    public record ConsistencyConflict(String ref, String kind, String record, String draft, String why) {
    }

    /**
     * The check's answer.
     *
     * @param outcome    CLEAR, CONFLICT or UNRESOLVED
     * @param conflicts  each conflict found, with both statements
     * @param candidates every record it was checked against
     * @param model      who judged, provider/model; null when none did
     * @param reason     for UNRESOLVED, why
     * @param checkedAt  when
     */
    public record ConsistencyResult(String outcome, List<ConsistencyConflict> conflicts, List<ConsistencyCandidate> candidates, String model,
                         String reason, String checkedAt) {

        public boolean clear() {
            return CLEAR.equals(outcome);
        }

        public Map<String, Object> asDetail() {
            var out = new LinkedHashMap<String, Object>();
            out.put("outcome", outcome);
            out.put("conflicts", conflicts.stream().map(c -> Map.of("ref", c.ref(), "record", c.record(),
                    "draft", c.draft(), "why", c.why() == null ? "" : c.why())).toList());
            out.put("candidates", candidates.stream().map(ConsistencyCandidate::ref).distinct().toList());
            out.put("model", model == null ? "" : model);
            out.put("reason", reason == null ? "" : reason);
            out.put("checkedAt", checkedAt);
            return out;
        }
    }

    private record Remembered(ConsistencyResult result, Instant at) {
    }

    private final JdbcTemplate jdbc;
    private final ObjectProvider<DirectiveModel> models;
    private final ObjectMapper json;
    private final Clock clock;
    private final Map<String, Remembered> remembered = new ConcurrentHashMap<>();
    private final ExecutorService pool = Executors.newCachedThreadPool(r -> {
        var t = new Thread(r, "edrak-consistency-check");
        t.setDaemon(true);
        return t;
    });

    public ConsistencyCheck(JdbcTemplate jdbc, ObjectProvider<DirectiveModel> models, ObjectMapper json, Clock clock) {
        this.jdbc = jdbc;
        this.models = models;
        this.json = json;
        this.clock = clock;
    }

    /** C-10: the ceiling the conversation model is held to; absent in a context without the console. */
    private com.isc.edrak.common.ModelCeiling ceiling;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setCeiling(com.isc.edrak.common.ModelCeiling ceiling) {
        this.ceiling = ceiling;
    }

    /** The principles in force (ADR-095 ruling 2): during an enactment's notice, the version it supersedes. */
    private com.isc.edrak.constitution.ConstitutionInForce inForce;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setInForce(com.isc.edrak.constitution.ConstitutionInForce inForce) {
        this.inForce = inForce;
    }

    /**
     * Checks {@code words} against what {@code experienceRef} holds as confirmed. The same words against the same
     * candidates within {@link #REMEMBERED} answer from memory, so the desk's preview and the ruling cost one call.
     *
     * @param exclude a knowledge entry the words would replace (its own earlier version is not a contradiction)
     */
    public ConsistencyResult check(String experienceRef, String words, String exclude) {
        var now = clock.instant();
        var candidates = candidates(experienceRef, exclude);
        if (words == null || words.isBlank()) {
            return new ConsistencyResult(UNRESOLVED, List.of(), candidates, null, "there are no words to check", now.toString());
        }
        if (candidates.isEmpty()) {
            return new ConsistencyResult(CLEAR, List.of(), candidates, null, null, now.toString());
        }
        var key = ContentHash.sha256Hex(words + "\n" + candidates);
        var known = remembered.get(key);
        if (known != null && known.at().plus(REMEMBERED).isAfter(now)) {
            return known.result();
        }
        var result = judge(words, candidates, now);
        if (!UNRESOLVED.equals(result.outcome())) {
            remembered.put(key, new Remembered(result, now));
        }
        return result;
    }

    private ConsistencyResult judge(String words, List<ConsistencyCandidate> candidates, Instant now) {
        var model = models.getIfAvailable();
        if (model == null || !model.configured()) {
            return new ConsistencyResult(UNRESOLVED, List.of(), candidates, null, "no model is configured to judge it", now.toString());
        }
        // C-10: under a model outside ISC, only what is within its ceiling is shown to it; what is held back leaves the
        // check unresolved rather than clear, so a person judges it.
        if (ceiling != null && !ceiling.admitsWords(words)) {
            return new ConsistencyResult(UNRESOLVED, List.of(), candidates, null, WORDS_ABOVE_CEILING, now.toString());
        }
        var sent = ceiling == null ? candidates : candidates.stream().filter(c -> ceiling.admits(c.classification())).toList();
        if (sent.isEmpty()) {
            return new ConsistencyResult(UNRESOLVED, List.of(), candidates, null, RECORDS_ABOVE_CEILING, now.toString());
        }
        var user = new StringBuilder("The proposed statement:\n").append(words.strip()).append("\n\nThe confirmed candidates:\n");
        for (var c : sent) {
            user.append("- ref ").append(c.ref()).append(" (").append(c.kind()).append("): ").append(c.statement().strip())
                    .append('\n');
        }
        var call = pool.submit(() -> model.write(SYSTEM, user.toString(), MAX_TOKENS, piece -> { }));
        var who = model.provider() + "/" + model.modelName();
        String text;
        try {
            text = call.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException slow) {
            call.cancel(true);
            return new ConsistencyResult(UNRESOLVED, List.of(), candidates, who, "the model did not answer within " + TIMEOUT, now.toString());
        } catch (ExecutionException failed) {
            var cause = failed.getCause() == null ? failed : failed.getCause();
            log.warn("Consistency check failed: {}", cause.getMessage());
            return new ConsistencyResult(UNRESOLVED, List.of(), candidates, who, cause.getClass().getSimpleName(), now.toString());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            call.cancel(true);
            return new ConsistencyResult(UNRESOLVED, List.of(), candidates, who, "interrupted", now.toString());
        }
        var result = read(text, words, sent, who, now, json);
        if (sent.size() < candidates.size()) {
            return CLEAR.equals(result.outcome())
                    ? new ConsistencyResult(UNRESOLVED, List.of(), candidates, who, RECORDS_ABOVE_CEILING, now.toString())
                    : new ConsistencyResult(result.outcome(), result.conflicts(), candidates, who, result.reason(),
                            result.checkedAt());
        }
        return result;
    }

    /** The model's answer as a result; out of shape, or a candidate left unjudged, is UNRESOLVED, never CLEAR. */
    static ConsistencyResult read(String text, String words, List<ConsistencyCandidate> candidates, String who, Instant now, ObjectMapper json) {
        if (text == null) {
            return new ConsistencyResult(UNRESOLVED, List.of(), candidates, who, "the model answered nothing", now.toString());
        }
        var start = text.indexOf('{');
        var end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return new ConsistencyResult(UNRESOLVED, List.of(), candidates, who, "the answer was not JSON", now.toString());
        }
        JsonNode root;
        try {
            root = json.readTree(text.substring(start, end + 1));
        } catch (RuntimeException unreadable) {
            return new ConsistencyResult(UNRESOLVED, List.of(), candidates, who, "the answer was not JSON", now.toString());
        }
        var byRef = new LinkedHashMap<String, List<ConsistencyCandidate>>();
        candidates.forEach(c -> byRef.computeIfAbsent(c.ref(), k -> new ArrayList<>()).add(c));
        var conflicts = new ArrayList<ConsistencyConflict>();
        for (var c : root.path("conflicts")) {
            var ref = c.path("ref").asString("");
            var record = c.path("record").asString("");
            var draft = c.path("draft").asString("");
            var said = byRef.getOrDefault(ref, List.of()).stream()
                    .filter(k -> !record.isBlank() && contains(k.statement(), record)).findFirst().orElse(null);
            // A conflict the record does not bear out (a quote it does not hold) is discarded, not believed.
            if (said != null && !draft.isBlank() && contains(words, draft)) {
                conflicts.add(new ConsistencyConflict(ref, said.kind(), record, draft, c.path("why").asString("")));
            }
        }
        if (!conflicts.isEmpty()) {
            return new ConsistencyResult(CONFLICT, List.copyOf(conflicts), candidates, who, null, now.toString());
        }
        var judged = new LinkedHashSet<String>();
        root.path("judged").forEach(j -> judged.add(j.asString("")));
        if (!judged.containsAll(byRef.keySet())) {
            return new ConsistencyResult(UNRESOLVED, List.of(), candidates, who, "the model did not judge every candidate",
                    now.toString());
        }
        return new ConsistencyResult(CLEAR, List.of(), candidates, who, null, now.toString());
    }

    private static boolean contains(String haystack, String needle) {
        return squash(haystack).contains(squash(needle));
    }

    private static String squash(String s) {
        return s == null ? "" : s.replaceAll("\\s+", " ").strip().toLowerCase(java.util.Locale.ROOT);
    }

    /** What the experience holds as confirmed, by explicit relationship to it. */
    List<ConsistencyCandidate> candidates(String experienceRef, String exclude) {
        var out = new ArrayList<ConsistencyCandidate>();
        // Its own confirmed version.
        for (var row : jdbc.queryForList("SELECT v.version, v.classification, v.intent, v.desired_human_outcome, v.desired_business_outcome, "
                + "v.principle_codes FROM experience_version v JOIN experience e ON e.id = v.experience_id "
                + "WHERE e.public_id = ? AND v.state = 'CONFIRMED'", experienceRef)) {
            var ref = experienceRef + "@" + row.get("version");
            var c = row.get("classification");
            add(out, ref, "experience intent", row.get("intent"), c);
            add(out, ref, "desired human outcome", row.get("desired_human_outcome"), c);
            add(out, ref, "desired business outcome", row.get("desired_business_outcome"), c);
        }
        // The confirmed transaction patterns that name it: their statements, rule by rule.
        for (var row : jdbc.queryForList("SELECT tp.public_id, v.version, v.classification, v.summary, v.money_flow, v.settlement, "
                + "array_to_string(v.trust_rules, E'\\n') AS trust, array_to_string(v.dispute_rules, E'\\n') AS dispute "
                + "FROM transaction_pattern_version v JOIN transaction_pattern tp ON tp.id = v.pattern_id "
                + "WHERE v.state = 'CONFIRMED' AND ? = ANY(v.experience_refs)", experienceRef)) {
            var ref = row.get("public_id") + "@" + row.get("version");
            var c = row.get("classification");
            add(out, ref, "transaction pattern summary", row.get("summary"), c);
            add(out, ref, "money flow", row.get("money_flow"), c);
            add(out, ref, "settlement", row.get("settlement"), c);
            for (var rule : String.valueOf(row.get("trust") == null ? "" : row.get("trust")).split("\n")) {
                add(out, ref, "trust rule", rule, c);
            }
            for (var rule : String.valueOf(row.get("dispute") == null ? "" : row.get("dispute")).split("\n")) {
                add(out, ref, "dispute rule", rule, c);
            }
        }
        // The confirmed pains linked to it.
        for (var row : jdbc.queryForList("SELECT p.public_id, pv.version, pv.classification, pv.statement FROM pain_relationship r "
                + "JOIN experience e ON e.id = r.experience_id JOIN pain p ON p.id = r.pain_id "
                + "JOIN pain_version pv ON pv.pain_id = p.id AND pv.state = 'CONFIRMED' "
                + "WHERE e.public_id = ? AND r.state = 'CONFIRMED'", experienceRef)) {
            add(out, row.get("public_id") + "@" + row.get("version"), "pain", row.get("statement"),
                    row.get("classification"));
        }
        // Knowledge confirmed for it, except the entry these words would replace.
        for (var row : jdbc.queryForList("SELECT ke.public_id, kv.version, kv.classification, kv.title, kv.content FROM knowledge_version kv "
                + "JOIN knowledge_entry ke ON ke.id = kv.knowledge_id WHERE kv.state = 'CONFIRMED' "
                + "AND ? = ANY(kv.concept_codes)", "experience:" + experienceRef)) {
            if (exclude != null && exclude.equals(row.get("public_id"))) {
                continue;
            }
            add(out, row.get("public_id") + "@" + row.get("version"), "knowledge: " + row.get("title"), row.get("content"),
                    row.get("classification"));
        }
        // The principles it names, as the Constitution states them.
        var named = jdbc.queryForList("SELECT DISTINCT unnest(v.principle_codes) FROM experience_version v "
                + "JOIN experience e ON e.id = v.experience_id WHERE e.public_id = ? AND v.state = 'CONFIRMED'",
                String.class, experienceRef);
        if (inForce != null) {
            for (var p : inForce.experienceByCodes(named)) {
                add(out, "principle:" + p.getPrinciple().getCode() + "@" + p.getVersion(), "principle: " + p.getTitle(),
                        p.getInterpretation(), p.getClassification());
            }
        }
        // Its confirmed decisions.
        for (var row : jdbc.queryForList("SELECT d.public_id, d.classification, d.title, d.decision FROM decision_record d "
                + "JOIN experience e ON e.id = d.experience_id WHERE e.public_id = ? AND d.state = 'CONFIRMED'", experienceRef)) {
            add(out, String.valueOf(row.get("public_id")), "decision: " + row.get("title"), row.get("decision"),
                    row.get("classification"));
        }
        return out;
    }

    private static void add(List<ConsistencyCandidate> out, String ref, String kind, Object statement,
                            Object classification) {
        if (statement != null && !String.valueOf(statement).isBlank()) {
            out.add(new ConsistencyCandidate(ref, kind, String.valueOf(statement).strip(), classificationOf(classification)));
        }
    }

    private static Classification classificationOf(Object value) {
        if (value instanceof Classification c) {
            return c;
        }
        try {
            return value == null ? null : Classification.valueOf(String.valueOf(value));
        } catch (IllegalArgumentException unknown) {
            return null;
        }
    }
}
