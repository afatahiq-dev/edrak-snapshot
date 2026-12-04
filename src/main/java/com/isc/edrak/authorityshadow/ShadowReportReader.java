package com.isc.edrak.authorityshadow;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.isc.edrak.common.Classification;
import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What the shadow found (ADR-095 §5, Phase 2): over a window, how often the person who decided was the one map v2
 * names, by area and by perspective; where capabilities stand toward qualification (§6.2); what the two proposed
 * rulings would have touched; and the latest mismatches.
 *
 * <p>Read as the decision records are: by a person holding {@code edrak.validate} and RESTRICTED clearance, never an
 * agent. A comparison names who decided what, across every classification. The read is itself recorded. Nothing here
 * allows or refuses anything.
 */
@Service
public class ShadowReportReader {

    public static final String ACTION_READ = "AUTHORITY_SHADOW_READ";
    public static final String OBJECT_TYPE = "AUTHORITY_SHADOW";
    public static final String RULING_7_REF = "ADR-095 ruling 7";

    static final int DEFAULT_DAYS = 14;
    static final int MISMATCHES = 50;
    static final int DEFAULT_LIMIT = 100;
    static final int MOST = 500;
    static final Set<String> OUTCOMES = Set.of("MATCH", "MISMATCH", "NOT_COVERED", "NO_MAP");

    private static final Pattern MAP_REF = Pattern.compile("^(AMAP-[0-9]{8})(?: v|@)([0-9]+)$");

    /**
     * @param mapConfirmedAt  when the map version read was confirmed: the shadow's two weeks start there
     * @param readsProposed   the map read is a PROPOSED version ({@code edrak.authority-shadow.read-proposed},
     *                        EdrakDev only)
     * @param shadowStartedAt {@code mapConfirmedAt}, else when the first comparison against a map was recorded
     */
    public record Report(String mapRef, String mapState, Instant mapConfirmedAt, boolean readsProposed,
                         Instant shadowStartedAt, String from, String to,
                         Totals totals, List<AreaRow> byArea, List<PerspectiveRow> byPerspective,
                         List<CapabilityRow> capabilities, List<ProposedRuling> proposedRulings,
                         List<Comparison> mismatches) {
    }

    public record Totals(long decisions, long match, long mismatch, long notCovered, long noMap, long fellBack,
                         long mandatory) {
    }

    /**
     * One area; {@code area} is null for decisions on items that carry no area. {@code expertNamed}: a person is named
     * expert for the area today ({@code area_expert}, not removed).
     */
    public record AreaRow(String area, long decisions, long match, long mismatch, long fellBack, Double agreement,
                          boolean mandatory, boolean expertNamed) {
    }

    public record PerspectiveRow(String perspective, String form, long decisions, long match, long mismatch,
                                 Double agreement, String rulingStatus, String rulingRef) {
    }

    public record CapabilityRow(String capabilityClass, String registryId, String facet, boolean mandatory,
                                long decisions, long agreed, Double agreement, @JsonProperty("void") long voided,
                                long mandatoryDisagreements, String status,
                                ShadowCapabilityVerdicts.Threshold threshold) {
    }

    public record ProposedRuling(String ref, String title, String status, long wouldApply) {
    }

    /** One decision as compared. */
    public record Comparison(String objectType, String objectPublicId, Long objectVersion, List<String> areas,
                             String perspective, String form, String mapRef, String expectedHolderKind,
                             List<String> expectedHolders, List<String> fallbackHolders, Boolean fellBack,
                             boolean mandatory, String rulingStatus, String rulingRef, String decidedBy,
                             String decidedByFunction, String actorType, String decision, String outcome,
                             String mismatchReason, Instant decidedAt) {
    }

    private record MapVersion(String state, Instant confirmedAt) {
    }

    private final JdbcTemplate jdbc;
    private final ObjectProvider<ShadowAuthority> shadows;
    private final ShadowCapabilityVerdicts capabilities;
    private final AuditService audit;
    private final Clock clock;

    public ShadowReportReader(JdbcTemplate jdbc, ObjectProvider<ShadowAuthority> shadows,
                              ShadowCapabilityVerdicts capabilities, AuditService audit, Clock clock) {
        this.jdbc = jdbc;
        this.shadows = shadows;
        this.capabilities = capabilities;
        this.audit = audit;
        this.clock = clock;
    }

    /**
     * The report over {@code [from, to]}, both whole days in UTC. Without {@code to}, today; without {@code from},
     * the day map v2 was confirmed, or the last 14 days when it has not been.
     */
    public Report report(LocalDate from, LocalDate to, CallerIdentity caller) {
        var mapRef = shadows.getIfAvailable() == null ? null : shadows.getObject().mapRef().orElse(null);
        var map = mapVersion(mapRef);
        var mapConfirmedAt = map == null ? null : map.confirmedAt();
        var shadowStartedAt = mapConfirmedAt != null ? mapConfirmedAt : firstCompared();
        var last = to != null ? to : LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC);
        var first = from != null ? from
                : mapConfirmedAt != null ? LocalDate.ofInstant(mapConfirmedAt, ZoneOffset.UTC)
                : last.minusDays(DEFAULT_DAYS);
        if (first.isAfter(last)) {
            throw new IllegalArgumentException("from (" + first + ") is after to (" + last + ").");
        }
        var detail = new LinkedHashMap<String, Object>();
        detail.put("view", "report");
        detail.put("from", first.toString());
        detail.put("to", last.toString());
        require(caller, detail);
        audit.recordRead(caller, ACTION_READ, OBJECT_TYPE, null, null, null, detail);

        var start = Timestamp.from(first.atStartOfDay(ZoneOffset.UTC).toInstant());
        var end = Timestamp.from(last.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant());
        var totals = jdbc.queryForObject("""
                select count(*) as decisions,
                       count(*) filter (where outcome = 'MATCH') as match,
                       count(*) filter (where outcome = 'MISMATCH') as mismatch,
                       count(*) filter (where outcome = 'NOT_COVERED') as not_covered,
                       count(*) filter (where outcome = 'NO_MAP') as no_map,
                       count(*) filter (where fell_back) as fell_back,
                       count(*) filter (where mandatory) as mandatory
                from authority_shadow_comparison where decided_at >= ? and decided_at < ?""",
                (rs, n) -> new Totals(rs.getLong("decisions"), rs.getLong("match"), rs.getLong("mismatch"),
                        rs.getLong("not_covered"), rs.getLong("no_map"), rs.getLong("fell_back"),
                        rs.getLong("mandatory")), start, end);
        var byArea = jdbc.query("""
                select a.area, count(*) as decisions,
                       count(*) filter (where c.outcome = 'MATCH') as match,
                       count(*) filter (where c.outcome = 'MISMATCH') as mismatch,
                       count(*) filter (where c.fell_back) as fell_back,
                       bool_or(c.mandatory) as mandatory,
                       exists (select 1 from area_expert x where x.domain_code = a.area and x.removed_at is null)
                           as expert_named
                from authority_shadow_comparison c
                left join lateral unnest(c.area_codes) as a(area) on true
                where c.decided_at >= ? and c.decided_at < ?
                group by a.area
                order by count(*) desc, a.area nulls last""",
                (rs, n) -> new AreaRow(rs.getString("area"), rs.getLong("decisions"), rs.getLong("match"),
                        rs.getLong("mismatch"), rs.getLong("fell_back"),
                        agreement(rs.getLong("match"), rs.getLong("mismatch")), rs.getBoolean("mandatory"),
                        rs.getBoolean("expert_named")),
                start, end);
        var byPerspective = jdbc.query("""
                select perspective, form, coalesce(ruling_status, 'APPROVED') as ruling_status, ruling_ref,
                       count(*) as decisions,
                       count(*) filter (where outcome = 'MATCH') as match,
                       count(*) filter (where outcome = 'MISMATCH') as mismatch
                from authority_shadow_comparison
                where perspective is not null and decided_at >= ? and decided_at < ?
                group by perspective, form, coalesce(ruling_status, 'APPROVED'), ruling_ref
                order by count(*) desc, perspective""",
                (rs, n) -> new PerspectiveRow(rs.getString("perspective"), rs.getString("form"),
                        rs.getLong("decisions"), rs.getLong("match"), rs.getLong("mismatch"),
                        agreement(rs.getLong("match"), rs.getLong("mismatch")), rs.getString("ruling_status"),
                        rs.getString("ruling_ref")), start, end);
        var capabilityRows = capabilities.qualification(start.toInstant(), end.toInstant()).stream()
                .map(q -> new CapabilityRow(q.capabilityClass(), q.registryId(), q.facet(), q.mandatory(),
                        q.decisions(), q.agreed(), q.agreement(), q.voided(), q.mandatoryDisagreements(), q.status(),
                        q.threshold()))
                .toList();
        var ruling7 = jdbc.queryForObject("""
                select count(*) from authority_shadow_comparison
                where (ruling_ref = ? or perspective = 'CUSTOMER_VALUE') and decided_at >= ? and decided_at < ?""",
                Long.class, RULING_7_REF, start, end);
        var rulings = List.of(
                new ProposedRuling(ShadowCapabilityVerdicts.RULING_5_REF, "A capability's refusal blocks; one appeal",
                        ShadowCapabilityVerdicts.PROPOSED_RULING,
                        capabilities.refusalsRuling5WouldApplyTo(start.toInstant(), end.toInstant())),
                new ProposedRuling(RULING_7_REF, "Customer value is held by the domain expert",
                        ShadowCapabilityVerdicts.PROPOSED_RULING, ruling7 == null ? 0 : ruling7));
        var mismatches = jdbc.query("""
                select * from authority_shadow_comparison
                where outcome = 'MISMATCH' and decided_at >= ? and decided_at < ?
                order by decided_at desc, id limit ?""", this::comparison, start, end, MISMATCHES);
        var mapState = map == null ? null : map.state();
        return new Report(mapRef, mapState, mapConfirmedAt, "PROPOSED".equals(mapState), shadowStartedAt,
                first.toString(),
                last.toString(), totals, byArea, byPerspective, capabilityRows, rulings, mismatches);
    }

    /** Compared decisions, newest first, narrowed by outcome, area, perspective and days (UTC, both inclusive). */
    public List<Comparison> comparisons(String outcome, String area, String perspective, LocalDate from,
                                        LocalDate to, Integer limit, CallerIdentity caller) {
        if (from != null && to != null && from.isAfter(to)) {
            throw new IllegalArgumentException("from (" + from + ") is after to (" + to + ").");
        }
        var wanted = outcome == null || outcome.isBlank() ? null : outcome.trim().toUpperCase(Locale.ROOT);
        if (wanted != null && !OUTCOMES.contains(wanted)) {
            throw new IllegalArgumentException("outcome is one of MATCH, MISMATCH, NOT_COVERED, NO_MAP.");
        }
        var most = limit == null ? DEFAULT_LIMIT : Math.max(1, Math.min(MOST, limit));
        var detail = new LinkedHashMap<String, Object>();
        detail.put("view", "comparisons");
        put(detail, "outcome", wanted);
        put(detail, "area", area);
        put(detail, "perspective", perspective);
        if (from != null) {
            detail.put("from", from.toString());
        }
        if (to != null) {
            detail.put("to", to.toString());
        }
        detail.put("limit", most);
        require(caller, detail);
        audit.recordRead(caller, ACTION_READ, OBJECT_TYPE, null, null, null, detail);

        var sql = new StringBuilder("select * from authority_shadow_comparison where true");
        var args = new ArrayList<Object>();
        if (wanted != null) {
            sql.append(" and outcome = ?");
            args.add(wanted);
        }
        if (area != null && !area.isBlank()) {
            sql.append(" and ? = any(area_codes)");
            args.add(area.trim());
        }
        if (perspective != null && !perspective.isBlank()) {
            sql.append(" and perspective = ?");
            args.add(perspective.trim());
        }
        if (from != null) {
            sql.append(" and decided_at >= ?");
            args.add(Timestamp.from(from.atStartOfDay(ZoneOffset.UTC).toInstant()));
        }
        if (to != null) {
            sql.append(" and decided_at < ?");
            args.add(Timestamp.from(to.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant()));
        }
        sql.append(" order by decided_at desc, id limit ?");
        args.add(most);
        return jdbc.query(sql.toString(), this::comparison, args.toArray());
    }

    private void require(CallerIdentity caller, Map<String, Object> detail) {
        String why = null;
        if (caller.isAgent()) {
            why = "The authority shadow is read by a person: it names who decided what, across every classification.";
        } else if (!caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            why = "Reading the authority shadow is a validator's reading, as the decision records are.";
        } else if (!caller.mayRead(Classification.RESTRICTED)) {
            why = "Reading the authority shadow needs RESTRICTED clearance, as the decision records do.";
        }
        if (why != null) {
            audit.recordDenied(caller, ACTION_READ, OBJECT_TYPE, null, null, null, detail);
            throw new NotAuthorizedException(why);
        }
    }

    /** When the first decision was compared against a readable map; null before any was. */
    private Instant firstCompared() {
        var first = jdbc.queryForObject(
                "select min(recorded_at) from authority_shadow_comparison where map_ref is not null", Timestamp.class);
        return first == null ? null : first.toInstant();
    }

    /** The map version {@code mapRef} names: its state and when it was confirmed; null when it names none. */
    private MapVersion mapVersion(String mapRef) {
        if (mapRef == null) {
            return null;
        }
        var m = MAP_REF.matcher(mapRef.trim());
        if (!m.matches()) {
            return null;
        }
        var rows = jdbc.query("""
                select v.state, v.confirmed_at from aspect_authority_map_version v
                join aspect_authority_map m on m.id = v.map_id
                where m.public_id = ? and v.version = ?""", (rs, n) -> new MapVersion(rs.getString(1),
                rs.getTimestamp(2) == null ? null : rs.getTimestamp(2).toInstant()), m.group(1),
                Long.parseLong(m.group(2)));
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private Comparison comparison(ResultSet rs, int n) throws SQLException {
        return new Comparison(rs.getString("object_type"), rs.getString("object_public_id"),
                (Long) rs.getObject("object_version"), ShadowItems.strings(rs.getArray("area_codes")),
                rs.getString("perspective"), rs.getString("form"), rs.getString("map_ref"),
                rs.getString("expected_holder_kind"), nullableStrings(rs, "expected_holders"),
                nullableStrings(rs, "fallback_holders"), (Boolean) rs.getObject("fell_back"),
                rs.getBoolean("mandatory"), rs.getString("ruling_status"), rs.getString("ruling_ref"),
                rs.getString("decided_by"), rs.getString("decided_by_function"), rs.getString("actor_type"),
                rs.getString("decision"), rs.getString("outcome"), rs.getString("mismatch_reason"),
                rs.getTimestamp("decided_at").toInstant());
    }

    private static List<String> nullableStrings(ResultSet rs, String column) throws SQLException {
        var array = rs.getArray(column);
        return array == null ? null : ShadowItems.strings(array);
    }

    /** Matches over the decisions map v2 covered; null when it covered none. */
    static Double agreement(long match, long mismatch) {
        return match + mismatch == 0 ? null : (double) match / (match + mismatch);
    }

    private static void put(Map<String, Object> detail, String key, String value) {
        if (value != null && !value.isBlank()) {
            detail.put(key, value.trim());
        }
    }
}
