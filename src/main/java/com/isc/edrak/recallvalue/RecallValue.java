package com.isc.edrak.recallvalue;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What recall did, over a period (ADR-099; docs/evaluation/recall-value.md): the five measures the backlog's
 * "measure cognitive value" step names, read from the record.
 *
 * <p>Reading and measuring only. Nothing here is consulted by recall, ranking or comprehension, and nothing is
 * written: the SQL is SELECTs in a read-only transaction, the same files {@code bin/recall-value.sh} runs over ssh,
 * so the console's numbers and the evidence snapshot's are one computation.
 *
 * <p>"Followed by", never "caused": a recall whose item was later cited, named or decided is counted as followed by
 * that, and nothing on the record says the recall is why.
 */
@Service
public class RecallValue {

    /** The SQL every measure starts from, then each measure's body (src/main/resources/recallvalue). */
    static final String HEAD = "recalls";
    static final List<String> BODIES = List.of("use", "followed", "interventions", "suggestions", "proposals",
            "contradictions");

    static final int MAX_EXAMPLES = 20;
    static final List<String> OUTCOMES = List.of("AFFIRMED", "DECLINED", "NOT_HEARD", "none");

    private final NamedParameterJdbcTemplate jdbc;
    private final Duration defaultWindow;
    private final Map<String, String> sql = new LinkedHashMap<>();

    public RecallValue(NamedParameterJdbcTemplate jdbc,
                       @Value("${edrak.recall-value.window:PT24H}") Duration defaultWindow) {
        this.jdbc = jdbc;
        this.defaultWindow = defaultWindow;
        var head = read(HEAD);
        for (var body : BODIES) {
            sql.put(body, head + "\n" + read(body));
        }
    }

    public Duration defaultWindow() {
        return defaultWindow;
    }

    /**
     * @param from   the first day, inclusive (UTC midnight)
     * @param to     the day after the last, exclusive
     * @param area   one area code, or null for every area
     * @param window how long after a recall (or an intervention) what follows still counts
     */
    @Transactional(readOnly = true)
    public RecallValueReport measure(LocalDate from, LocalDate to, String area, Duration window) {
        var t0 = from.atStartOfDay(ZoneOffset.UTC).toInstant();
        var t1 = to.atStartOfDay(ZoneOffset.UTC).toInstant();
        var params = new MapSqlParameterSource()
                .addValue("p_from", t0.toString(), Types.VARCHAR)
                .addValue("p_to", t1.toString(), Types.VARCHAR)
                .addValue("p_area", area, Types.VARCHAR)
                .addValue("p_window", (int) window.toSeconds(), Types.INTEGER);

        var use = use(params);
        var followed = followed(params, use.answered());
        var interventions = new RecallInterventions(interventionKinds(params), suggestionOutcomes(params));
        var proposals = new RecallProposals(jdbc.query(sql.get("proposals"), params, (rs, n) -> new AgentProposals(
                rs.getString("agent"), rs.getString("area"), rs.getLong("proposed"), rs.getLong("confirmed"),
                rs.getLong("rejected"), rs.getLong("withdrawn"), rs.getLong("open"),
                duration(rs, "median_seconds"))));
        var contradictions = jdbc.queryForObject(sql.get("contradictions"), params,
                (rs, n) -> contradictions(rs, t0, t1));
        return new RecallValueReport(from.toString(), to.toString(), window.toString(), use.allAreas(), use.use(),
                followed,
                interventions, proposals, contradictions.value(), limits(area, contradictions));
    }

    // ── M1 ──────────────────────────────────────────────────────────────

    private record UseRead(RecallUse use, List<String> allAreas, long answered) {
    }

    private UseRead use(MapSqlParameterSource params) {
        long recalls = 0;
        long answered = 0;
        long refused = 0;
        var callers = new ArrayList<RecallCaller>();
        var areas = new ArrayList<RecallAreaUse>();
        var days = new ArrayList<RecallDayUse>();
        var all = new ArrayList<String>();
        for (var row : jdbc.queryForList(sql.get("use"), params)) {
            var dim = (String) row.get("dim");
            var key = (String) row.get("key");
            var n = ((Number) row.get("recalls")).longValue();
            var a = ((Number) row.get("answered")).longValue();
            switch (dim) {
                case "total" -> {
                    recalls = n;
                    answered = a;
                }
                case "refused" -> refused = n;
                case "caller" -> callers.add(new RecallCaller(key, n, a));
                case "area" -> areas.add(new RecallAreaUse(key, n, a));
                case "day" -> days.add(new RecallDayUse(key, n, a));
                case "allAreas" -> all.add(key);
                default -> throw new IllegalStateException("Unknown use row " + dim);
            }
        }
        callers.sort(Comparator.comparingLong(RecallCaller::recalls).reversed().thenComparing(RecallCaller::kind));
        areas.sort(Comparator.comparingLong(RecallAreaUse::recalls).reversed().thenComparing(RecallAreaUse::area));
        days.sort(Comparator.comparing(RecallDayUse::day));
        all.sort(Comparator.naturalOrder());
        return new UseRead(new RecallUse(recalls, answered, recalls - answered, refused, callers, areas, days),
                List.copyOf(all), answered);
    }

    // ── M2 ──────────────────────────────────────────────────────────────

    private record Follow(String recallId, Instant at, String queryRef, String session, String item, String how,
                          String ref, long afterSeconds) {
    }

    private RecallFollowedBy followed(MapSqlParameterSource params, long answered) {
        var rows = jdbc.query(sql.get("followed"), params, (rs, n) -> new Follow(
                rs.getString("recall_id"), rs.getTimestamp("occurred_at").toInstant(), rs.getString("query_ref"),
                rs.getString("session_ref"), rs.getString("item"), rs.getString("how"), rs.getString("ref"),
                rs.getLong("after_seconds")));
        Set<String> any = new HashSet<>();
        Map<String, Set<String>> byHow = new LinkedHashMap<>();
        for (var f : rows) {
            any.add(f.recallId());
            byHow.computeIfAbsent(f.how(), k -> new HashSet<>()).add(f.recallId());
        }
        // The most recent first: the console shows what the memory did lately.
        var examples = rows.stream()
                .sorted(Comparator.comparing(Follow::at).reversed().thenComparing(Follow::how))
                .limit(MAX_EXAMPLES)
                .map(f -> new RecallFollowExample(f.queryRef(), f.session(), f.item(), f.how(), f.ref(),
                        Duration.ofSeconds(f.afterSeconds()).toString()))
                .toList();
        return new RecallFollowedBy(answered, any.size(), answered == 0 ? null : (double) any.size() / answered,
                byHow.getOrDefault("CITED", Set.of()).size(), byHow.getOrDefault("MOVE", Set.of()).size(),
                byHow.getOrDefault("DECIDED", Set.of()).size(), examples);
    }

    // ── M3 ──────────────────────────────────────────────────────────────

    private List<InterventionKindCount> interventionKinds(MapSqlParameterSource params) {
        return jdbc.query(sql.get("interventions"), params, (rs, n) -> new InterventionKindCount(rs.getString("kind"),
                rs.getLong("sent"), rs.getLong("acknowledged"), rs.getLong("acted"), rs.getLong("unanswered")));
    }

    private Map<String, Long> suggestionOutcomes(MapSqlParameterSource params) {
        var out = new LinkedHashMap<String, Long>();
        OUTCOMES.forEach(o -> out.put(o, 0L));
        jdbc.query(sql.get("suggestions"), params, rs -> {
            var outcome = rs.getString("outcome");
            out.merge(OUTCOMES.contains(outcome) ? outcome : "none", rs.getLong("suggestions"), Long::sum);
        });
        return out;
    }

    // ── M5 ──────────────────────────────────────────────────────────────

    private record ContradictionsRead(RecallContradictions value, Instant conflictsSince, Instant refsSince) {
    }

    private static ContradictionsRead contradictions(ResultSet rs, Instant t0, Instant t1) throws SQLException {
        var since = instant(rs.getTimestamp("conflicts_since"));
        var refsSince = instant(rs.getTimestamp("refs_since"));
        // Null only when nothing in the range could have been recorded; the date only when recording began inside it.
        Long withConflicts = since == null || !since.isBefore(t1) ? null : rs.getLong("with_conflicts");
        String recordedSince = since != null && since.isAfter(t0) ? since.atOffset(ZoneOffset.UTC).toLocalDate()
                .toString() : null;
        return new ContradictionsRead(new RecallContradictions(withConflicts, recordedSince, rs.getLong("surfaced"),
                rs.getLong("resolved_after")), since, refsSince);
    }

    // ── limits ──────────────────────────────────────────────────────────

    private List<String> limits(String area, ContradictionsRead contradictions) {
        var out = new ArrayList<String>();
        out.add("Followed by is not caused by: a recall counts as followed when one of the items it returned was "
                + "later cited, named in a move or decided within the window, and nothing on the record says the "
                + "recall is why.");
        out.add("One recall can be followed in several ways, so cited, namedInMove and decided can add up to more "
                + "than followed; share is followed divided by answeredRecalls.");
        out.add("A recall belongs to a session only when another audit row of the same request names one (a "
                + "session sync that recalled); a recall made outside a sync has no session, so it can be followed "
                + "only by a citation from the same actor or request, or by a decision.");
        out.add("Decided counts any person's confirmation or rejection of a recalled item within the window, in "
                + "any session or none: the person who decided need not have seen the recall.");
        out.add("Cited reads decision evidence (recorded only since 2 November 2026), the refs of proposed "
                + "experiences and the experience a proposed pain relationship names; knowledge and pain proposals "
                + "carry no refs to what was recalled, so they cannot count as citing it.");
        out.add("One question to edrak.recall writes two rows, its knowledge recall and the experience recall "
                + "beside it, and each is counted as a recall; session syncs recall experiences on their own.");
        out.add("Refused counts rate-limited recalls and recalls refused for clearance; what a served recall "
                + "withheld for clearance is never recorded, so it is not counted anywhere.");
        out.add("RecallInterventions are acknowledged when the agent acknowledged them (ACK or a resume), not when "
                + "EdrakQi closed them; acted means an object they named was decided, delivered or answered within "
                + "the window, which kinds such as UNRECORDED_WORDS and KNOWLEDGE_GAP can never show.");
        out.add("RecallProposals are counted by the version an agent proposed, where that version stands now, not who "
                + "decided it: whether the decider was the area's authority is not read here.");
        out.add("Contradictions surfaced are knowledge CONTRADICTS relationships (ADR-038) named to an agent or in "
                + "a recall; conflicts a recall found by similarity are counted in recallsWithConflicts only, and "
                + "contradictions between statements in a conversation are not counted.");
        out.add(contradictions.refsSince() == null
                ? "Which recorded contradictions a recall carried (their REL- refs) is recorded from this release "
                + "on; no recall has recorded them yet, so surfaced reads session events alone."
                : "Which recorded contradictions a recall carried (their REL- refs) is recorded since "
                + contradictions.refsSince().atOffset(ZoneOffset.UTC).toLocalDate()
                + "; before that, surfaced reads session events alone.");
        if (area == null) {
            out.add("No area is asked, so every area is counted; byArea counts a recall in each of its areas, so "
                    + "its rows can add up to more than recalls.");
        } else {
            out.add("The area narrows every section: a recall by its own domains or else its session's scope, "
                    + "interventions by their session's scope, suggestions by their area, proposals by their area or "
                    + "domains, contradictions by the relationship's domains, and refusals only where the refused "
                    + "row names the area (most name none).");
        }
        out.add("A recall's area is the domains asked about, else its session's scope; knowledge recalls recorded "
                + "their domains only from this release on, and recalls naming neither count under (none).");
        out.add("RecallCaller kinds are read from the agent's class as assigned when it recalled; SYSTEM is EdrakQi's "
                + "own recall, and AGENT:UNCLASSIFIED an agent no one has classified.");
        return List.copyOf(out);
    }

    // ── helpers ─────────────────────────────────────────────────────────

    private static String duration(ResultSet rs, String column) throws SQLException {
        var seconds = rs.getObject(column);
        return seconds == null ? null : Duration.ofSeconds(((Number) seconds).longValue()).toString();
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    private static String read(String name) {
        try (var in = new ClassPathResource("recallvalue/" + name + ".sql").getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("recallvalue/" + name + ".sql could not be read", e);
        }
    }

    // ── the contract (docs/evaluation/recall-value.md) ─────────────────

    /**
     * @param areas every area with recalls in the period, whatever {@code area} narrows the rest to
     */
    public record RecallValueReport(String from, String to, String window, List<String> areas, RecallUse use,
                                    RecallFollowedBy followedBy, RecallInterventions interventions,
                                    RecallProposals proposals, RecallContradictions contradictions,
                                    List<String> limits) {
    }

    public record RecallUse(long recalls, long answered, long empty, long refused, List<RecallCaller> byCaller,
                            List<RecallAreaUse> byArea, List<RecallDayUse> byDay) {
    }

    public record RecallCaller(String kind, long recalls, long answered) {
    }

    public record RecallAreaUse(String area, long recalls, long answered) {
    }

    public record RecallDayUse(String day, long recalls, long answered) {
    }

    /** @param share followed / answeredRecalls; null when nothing was answered */
    public record RecallFollowedBy(long answeredRecalls, long followed, Double share, long cited, long namedInMove,
                                   long decided, List<RecallFollowExample> examples) {
    }

    /** Refs only: never the question, never anyone's words. */
    public record RecallFollowExample(String queryRef, String session, String item, String by, String ref,
                                      String after) {
    }

    public record RecallInterventions(List<InterventionKindCount> byKind, Map<String, Long> suggestionOutcomes) {
    }

    public record InterventionKindCount(String kind, long sent, long acknowledged, long acted, long unanswered) {
    }

    public record RecallProposals(List<AgentProposals> byAgent) {
    }

    public record AgentProposals(String agent, String area, long proposed, long confirmed, long rejected,
                                 long withdrawn, long open, String medianToDecision) {
    }

    /**
     * @param recallsWithConflicts knowledge recalls whose response carried a conflict; null when nothing in the
     *                             range could have been recorded
     * @param recordedSince        when recording began, only when that is inside the range
     */
    public record RecallContradictions(Long recallsWithConflicts, String recordedSince, long surfaced,
                                       long resolvedAfter) {
    }
}
