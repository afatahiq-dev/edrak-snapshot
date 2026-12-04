package com.isc.edrak.provenance;

import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * How much of what is confirmed rests on evidence anyone can follow (ADR-036
 * amendment 2): the measure behind Architecture's acceptance test of 2
 * November 2026, "at least 90% of CONFIRMED knowledge versions have a resolved
 * citation or an audited override with a reason".
 *
 * <p>Every confirmed version of a type that cites falls in exactly one bucket,
 * in this order: it has at least one citation bound to a statement or fragment
 * (resolved); its confirmation was audited as crossing unresolved evidence with
 * a reason (override with reason); the same without a reason (override without
 * reason — the component, solution, service and transaction-pattern routes
 * stored a missing reason as {@code "null"} before the override needed one);
 * it cites only unresolved quotes and its confirmation records no override
 * (confirmed before the evidence gate existed, on 4 October 2026, or cited
 * after it was confirmed); or it cites nothing. Covered is the first two.
 *
 * <p>Counts only: no quote, no name, no reason text leaves this read.
 */
@Service
public class ProvenanceCoverage {

    /** The share Architecture's acceptance test asks of confirmed knowledge. */
    public static final double TARGET = 0.9;

    /** One governed type: where its citations live, where its versions live, how its confirmation is audited. */
    private record Kind(String citationType, String table, String auditType, String confirmAction) {
    }

    /**
     * The types whose confirmation the citation gate guards, and pains, which
     * cite but have no gate. Table names are constants, never input.
     */
    private static final List<Kind> KINDS = List.of(
            new Kind("KNOWLEDGE_VERSION", "knowledge_version", "KNOWLEDGE_VERSION", "KNOWLEDGE_CONFIRMED"),
            new Kind("EXPERIENCE_VERSION", "experience_version", "EXPERIENCE_VERSION", "EXPERIENCE_CONFIRMED"),
            new Kind("DECISION", "decision_record", "DECISION_RECORD", "DECISION_CONFIRMED"),
            new Kind("PAIN_VERSION", "pain_version", "PAIN_VERSION", "PAIN_CONFIRMED"),
            new Kind("TRANSACTION_PATTERN_VERSION", "transaction_pattern_version", "TRANSACTION_PATTERN_VERSION",
                    "TRANSACTION_PATTERN_CONFIRMED"),
            new Kind("SERVICE_VERSION", "business_service_version", "SERVICE_VERSION", "SERVICE_CONFIRMED"),
            new Kind("SOLUTION_VERSION", "solution_version", "SOLUTION_VERSION", "SOLUTION_CONFIRMED"),
            new Kind("COMPONENT_VERSION", "component_version", "COMPONENT_VERSION", "COMPONENT_CONFIRMED"));

    /** Confirmed versions of one type, by what their provenance rests on. */
    public record Confirmed(int confirmed, int resolved, int overrideWithReason, int overrideWithoutReason,
                            int unresolvedNoOverride, int none, double coverage) {
    }

    /** Citations of one type, by state. {@code judged} is by reason code. */
    public record Citations(int total, int resolved, int waiting, Map<String, Integer> judged) {
    }

    public record TypeCoverage(String objectType, Confirmed confirmed, Citations citations) {
    }

    public record Coverage(Instant asOf, double target, List<TypeCoverage> types) {
    }

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public ProvenanceCoverage(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** A validator's read; never an agent's, as the decision records are not. */
    @Transactional(readOnly = true)
    public Coverage coverage(CallerIdentity caller) {
        if (caller.isAgent() || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            throw new NotAuthorizedException("Provenance coverage is a validator's read: a person holding "
                    + CallerIdentity.SCOPE_VALIDATE + ".");
        }
        var types = new ArrayList<TypeCoverage>();
        for (var kind : KINDS) {
            types.add(new TypeCoverage(kind.citationType(), confirmed(kind), citations(kind)));
        }
        return new Coverage(clock.instant(), TARGET, List.copyOf(types));
    }

    private Confirmed confirmed(Kind kind) {
        // The latest allowed confirmation of each version is the one that made
        // it confirmed; its detail says whether it crossed unresolved evidence
        // and why. A reason stored as the text "null" is no reason.
        var sql = """
                with v as (select id from %s where state = 'CONFIRMED'),
                c as (select object_id, count(source_fragment_id) as bound, count(*) as cited
                        from object_source_ref where object_type = ? group by object_id),
                a as (select distinct on (object_id) object_id,
                             (detail ->> 'acceptedUnresolvedEvidence') is not null as crossed,
                             coalesce(nullif(btrim(detail ->> 'reason'), 'null'), '') <> '' as reasoned
                        from audit_event
                       where object_type = ? and action = ? and outcome = 'ALLOWED'
                       order by object_id, occurred_at desc)
                select count(*),
                       count(*) filter (where c.bound > 0),
                       count(*) filter (where coalesce(c.bound, 0) = 0 and c.cited > 0 and a.crossed and a.reasoned),
                       count(*) filter (where coalesce(c.bound, 0) = 0 and c.cited > 0 and a.crossed
                                          and not a.reasoned),
                       count(*) filter (where coalesce(c.bound, 0) = 0 and c.cited > 0
                                          and coalesce(a.crossed, false) = false),
                       count(*) filter (where c.cited is null)
                  from v left join c on c.object_id = v.id left join a on a.object_id = v.id
                """.formatted(kind.table());
        return jdbc.queryForObject(sql, (rs, n) -> {
            var confirmed = rs.getInt(1);
            var resolved = rs.getInt(2);
            var withReason = rs.getInt(3);
            return new Confirmed(confirmed, resolved, withReason, rs.getInt(4), rs.getInt(5), rs.getInt(6),
                    confirmed == 0 ? 1.0 : (resolved + withReason) / (double) confirmed);
        }, kind.citationType(), kind.auditType(), kind.confirmAction());
    }

    private Citations citations(Kind kind) {
        var judged = new TreeMap<String, Integer>();
        var totals = new int[3];
        jdbc.query("""
                        select case when source_fragment_id is not null then 'RESOLVED'
                                    when unresolved_reason is null then 'WAITING'
                                    else unresolved_reason end, count(*)
                          from object_source_ref where object_type = ? group by 1""",
                rs -> {
                    var state = rs.getString(1);
                    var count = rs.getInt(2);
                    totals[0] += count;
                    switch (state) {
                        case "RESOLVED" -> totals[1] += count;
                        case "WAITING" -> totals[2] += count;
                        default -> judged.put(state, count);
                    }
                }, kind.citationType());
        return new Citations(totals[0], totals[1], totals[2], judged);
    }
}
