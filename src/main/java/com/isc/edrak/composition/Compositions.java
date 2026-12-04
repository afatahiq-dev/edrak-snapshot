package com.isc.edrak.composition;

import com.isc.edrak.common.Classification;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Reading what EdrakQi composed (ADR-107): newest first, paged and counted as the console's other lists are, filtered
 * by state and by area, and each read only by a caller cleared for what it is made of.
 */
@Service
public class Compositions {

    public static final int MAX_LIMIT = 200;
    public static final List<String> STATES = List.of("COMPOSED", "OPEN", "FAILED");

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public Compositions(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** One composition. The JSON parts are as written: the cluster, ingredients, open facets, checks, material. */
    public record Composition(String ref, String state, String corePain, long corePainVersion, String areaCode,
                              String classification, String experience, Long experienceVersion, String assembly,
                              Long assemblyVersion, String occasion, String failure, Instant composedAt,
                              JsonNode cluster, JsonNode ingredients, JsonNode open, JsonNode checks,
                              JsonNode material, String corePainStatement, String experienceName) {
    }

    private record Where(String sql, List<Object> args) {
    }

    public List<Composition> list(String state, String area, int limit, long offset, CallerIdentity caller) {
        var where = where(state, area, caller);
        var args = new ArrayList<>(where.args());
        args.add(limit);
        args.add(offset);
        return jdbc.query(SELECT + where.sql() + " order by c.composed_at desc, c.public_id desc limit ? offset ?",
                (rs, i) -> row(rs), args.toArray());
    }

    public long count(String state, String area, CallerIdentity caller) {
        var where = where(state, area, caller);
        var n = jdbc.queryForObject("select count(*) from experience_composition c" + where.sql(), Long.class,
                where.args().toArray());
        return n == null ? 0 : n;
    }

    public Optional<Composition> read(String ref, CallerIdentity caller) {
        if (ref == null || ref.isBlank()) {
            return Optional.empty();
        }
        var rows = jdbc.query(SELECT + " where c.public_id = ?", (rs, i) -> row(rs),
                ref.strip().toUpperCase(Locale.ROOT));
        return rows.stream().filter(c -> caller.mayRead(Classification.valueOf(c.classification()))).findFirst();
    }

    private Where where(String state, String area, CallerIdentity caller) {
        var sql = new StringBuilder(" where c.classification = any(?)");
        var args = new ArrayList<Object>();
        args.add(readable(caller));
        if (state != null && !state.isBlank()) {
            var s = state.strip().toUpperCase(Locale.ROOT);
            if (!STATES.contains(s)) {
                throw new IllegalArgumentException("state is COMPOSED, OPEN or FAILED, not " + state + ".");
            }
            sql.append(" and c.state = ?");
            args.add(s);
        }
        if (area != null && !area.isBlank()) {
            sql.append(" and c.area_code = ?");
            args.add(area.strip());
        }
        return new Where(sql.toString(), args);
    }

    private static String[] readable(CallerIdentity caller) {
        return Arrays.stream(Classification.values()).filter(caller::mayRead).map(Enum::name).toArray(String[]::new);
    }

    private Composition row(java.sql.ResultSet rs) throws java.sql.SQLException {
        var at = rs.getTimestamp("composed_at");
        return new Composition(rs.getString("public_id"), rs.getString("state"), rs.getString("core_pain_ref"),
                rs.getLong("core_pain_version"), rs.getString("area_code"), rs.getString("classification"),
                rs.getString("experience_ref"), (Long) rs.getObject("experience_version"),
                rs.getString("assembly_ref"), (Long) rs.getObject("assembly_version"), rs.getString("occasion"),
                rs.getString("failure"), at == null ? null : at.toInstant(), tree(rs.getString("cluster")),
                tree(rs.getString("ingredients")), tree(rs.getString("open_facets")), tree(rs.getString("checks")),
                tree(rs.getString("material")), rs.getString("core_statement"), rs.getString("experience_name"));
    }

    private JsonNode tree(String text) {
        return text == null ? null : json.readTree(text);
    }

    private static final String SELECT = """
            select c.public_id, c.state, c.core_pain_ref, c.core_pain_version, c.area_code, c.classification,
                   c.experience_ref, c.experience_version, c.assembly_ref, c.assembly_version, c.occasion, c.failure,
                   c.composed_at, c.cluster::text as cluster, c.ingredients::text as ingredients,
                   c.open_facets::text as open_facets, c.checks::text as checks, c.material::text as material,
                   (select v.statement from pain_version v where v.pain_id = c.core_pain_id
                     and v.version = c.core_pain_version) as core_statement,
                   (select v.name from experience e join experience_version v on v.experience_id = e.id
                     where e.public_id = c.experience_ref and v.version = c.experience_version) as experience_name
            from experience_composition c""";
}
