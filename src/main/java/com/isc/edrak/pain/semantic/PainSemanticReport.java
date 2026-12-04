package com.isc.edrak.pain.semantic;

import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.RefusedException;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;

/**
 * What the pain index's shadow has seen (ADR-046 amendment 4), for a person: how often it would have recognised a pain
 * intake proposed as new, how many Helix weighings that would have spared, and the pairs it finds already held twice.
 * Agents are refused. A pain above the caller's clearance is left out.
 */
@Service
public class PainSemanticReport {

    public static final String SCOPE = "PAIN_SEMANTIC_INDEX_IS_FOR_PEOPLE";

    /** The shadow at a glance. */
    public record PainShadowSummary(boolean enabled, boolean available, String profile, long indexed, double match,
                                    double resembles, long heard, long proposedNew, long wouldMatch,
                                    long wouldResemble, long weighingsSpared, long lexicalMatchesNotSemantic,
                                    long unavailable, Instant since, List<PainShadowIntake> recent) {
    }

    /** One intake, and what the index would have done. */
    public record PainShadowIntake(Instant at, String session, String pain, String statement, String area,
                                   String verdict, Double lexicalBest, boolean weighed, String semanticPain,
                                   String semanticStatement, Double semanticCosine, String wouldBe) {
    }

    /** Two live pains of one area the index holds as the same. */
    public record PainTwin(String pain, String statement, String state, String twin, String twinStatement,
                           String twinState, String area, double cosine) {
    }

    public record PainTwinPage(List<PainTwin> items, long total, int page, int size) {
    }

    private final PainSemanticIndex index;
    private final PainSemanticProperties properties;
    private final JdbcTemplate jdbc;

    public PainSemanticReport(PainSemanticIndex index, PainSemanticProperties properties, JdbcTemplate jdbc) {
        this.index = index;
        this.properties = properties;
        this.jdbc = jdbc;
    }

    public PainShadowSummary summary(int recent, CallerIdentity caller) {
        refuseAgents(caller);
        var readable = readable(caller);
        var counts = jdbc.queryForMap("""
                select count(*) as heard,
                       count(*) filter (where verdict = 'NOT_ON_LIST') as proposed_new,
                       count(*) filter (where verdict = 'NOT_ON_LIST' and would_be = 'MATCHED') as would_match,
                       count(*) filter (where verdict = 'NOT_ON_LIST' and would_be = 'RESEMBLES') as would_resemble,
                       count(*) filter (where weighed and would_be = 'MATCHED') as spared,
                       count(*) filter (where verdict = 'MATCHED' and would_be in ('NOT_ON_LIST', 'RESEMBLES'))
                           as lexical_only,
                       count(*) filter (where would_be = 'UNAVAILABLE') as unavailable,
                       min(heard_at) as since
                from pain_semantic_shadow""");
        var rows = jdbc.query("""
                select s.*, pv.statement as statement, sv.statement as semantic_statement
                from pain_semantic_shadow s
                join pain p on p.public_id = s.pain_public_id
                join pain_version pv on pv.pain_id = p.id and pv.version = s.pain_version
                left join pain sp on sp.public_id = s.semantic_pain_public_id
                left join lateral (select x.statement, x.classification from pain_version x where x.pain_id = sp.id
                                   order by x.version desc limit 1) sv on true
                where pv.classification in (%1$s) and (sv.classification is null or sv.classification in (%1$s))
                order by s.heard_at desc
                limit ?""".formatted(readable), (rs, n) -> new PainShadowIntake(rs.getTimestamp("heard_at").toInstant(),
                rs.getString("session_ref"),
                rs.getString("pain_public_id"), rs.getString("statement"), rs.getString("area_code"),
                rs.getString("verdict"), number(rs.getBigDecimal("lexical_best")), rs.getBoolean("weighed"),
                rs.getString("semantic_pain_public_id"), rs.getString("semantic_statement"),
                number(rs.getBigDecimal("semantic_cosine")), rs.getString("would_be")),
                Math.max(1, Math.min(200, recent)));
        var since = (java.sql.Timestamp) counts.get("since");
        return new PainShadowSummary(index.enabled(), index.available(), index.profile(), index.indexed(), properties.match(),
                properties.resembles(), count(counts.get("heard")), count(counts.get("proposed_new")),
                count(counts.get("would_match")), count(counts.get("would_resemble")), count(counts.get("spared")),
                count(counts.get("lexical_only")), count(counts.get("unavailable")),
                since == null ? null : since.toInstant(), rows);
    }

    /** Live pains the index holds as twins (cosine at or above the match line), closest first. Nothing is merged. */
    public PainTwinPage twins(String area, int page, int size, CallerIdentity caller) {
        refuseAgents(caller);
        var readable = readable(caller);
        var p = Math.max(0, page);
        var s = Math.max(1, Math.min(100, size));
        var a = area == null || area.isBlank() ? null : area.strip().toLowerCase(java.util.Locale.ROOT);
        var from = """
                from pain_semantic_point sp
                join pain p on p.id = sp.pain_id
                join lateral (select * from pain_version x where x.pain_id = p.id order by x.version desc limit 1) v
                    on true
                join pain tp on tp.public_id = sp.twin_pain_public_id
                join lateral (select * from pain_version x where x.pain_id = tp.id order by x.version desc limit 1) tv
                    on true
                where sp.twin_cosine >= ? and (cast(? as varchar) is null or sp.area_code = ?)
                  and p.archived_at is null and p.merged_into is null and v.state in ('PROPOSED', 'CONFIRMED')
                  and tp.archived_at is null and tp.merged_into is null and tv.state in ('PROPOSED', 'CONFIRMED')
                  and v.classification in (%1$s) and tv.classification in (%1$s)""".formatted(readable);
        var total = jdbc.queryForObject("select count(*) " + from, Long.class, properties.match(), a, a);
        var items = jdbc.query("""
                select p.public_id as pain, v.statement, v.state, tp.public_id as twin, tv.statement as twin_statement,
                       tv.state as twin_state, sp.area_code, sp.twin_cosine
                """ + from + " order by sp.twin_cosine desc, p.public_id limit ? offset ?",
                (rs, n) -> new PainTwin(rs.getString("pain"), rs.getString("statement"), rs.getString("state"),
                        rs.getString("twin"), rs.getString("twin_statement"), rs.getString("twin_state"),
                        rs.getString("area_code"), rs.getBigDecimal("twin_cosine").doubleValue()),
                properties.match(), a, a, s, p * s);
        return new PainTwinPage(items, total == null ? 0L : total, p, s);
    }

    private static void refuseAgents(CallerIdentity caller) {
        if (caller.isAgent()) {
            throw new RefusedException(SCOPE, 403, "The pain index's shadow is for a person reviewing pains, not for "
                    + "an agent.", "Bring the pain with edrak.propose_pain; intake answers what is on the list.");
        }
    }

    /** The classifications the caller may read, as a SQL list of the enum's own names (never caller input). */
    private static String readable(CallerIdentity caller) {
        var clearance = caller.clearance() == null ? Classification.PUBLIC : caller.clearance();
        return Arrays.stream(Classification.values()).filter(clearance::isAtLeastAsSensitiveAs)
                .map(c -> "'" + c.name() + "'").collect(java.util.stream.Collectors.joining(", "));
    }

    private static Double number(java.math.BigDecimal value) {
        return value == null ? null : value.doubleValue();
    }

    private static long count(Object value) {
        return value == null ? 0L : ((Number) value).longValue();
    }
}
