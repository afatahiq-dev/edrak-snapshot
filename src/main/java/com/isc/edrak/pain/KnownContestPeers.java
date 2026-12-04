package com.isc.edrak.pain;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Date;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

/**
 * The people EdrakQi knows, with the function they act under, whose function holds a live CONFIRM grant over the area
 * (grants are held by functions, ADR-011; ADR-095 §1).
 *
 * <p>EdrakQi cannot list the identity provider's people, so it knows a person in two ways: an active console account
 * holding {@code edrak.validate} (ADR-051: its function), or a person who has already decided something on the record
 * as themselves ({@code validation_record}, not under a standing rule, with an audit row of theirs as HUMAN: the
 * function of their latest such decision). A person named expert of the area ({@code area_expert}) is counted only
 * through one of those, because a naming gives no authority (ADR-093). Someone who signs in only through the identity
 * provider and has never decided anything is not known here until they do; they can still decide, since the decision
 * checks the caller itself.
 */
@Component
public class KnownContestPeers implements ContestPeers {

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public KnownContestPeers(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public List<Candidate> holding(String area) {
        if (area == null || area.isBlank()) {
            return List.of();
        }
        var today = Date.valueOf(LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC));
        return jdbc.query("""
                        with known as (
                            select username as subject, upper(btrim(function_code)) as function
                            from console_account where active and 'edrak.validate' = any(scopes)
                            union
                            (select distinct on (v.decided_by) v.decided_by, upper(btrim(v.decided_by_function))
                             from validation_record v
                             where v.under_rule_ref is null and v.decided_by_function is not null
                               and exists (select 1 from audit_event e
                                           where e.actor = v.decided_by and e.actor_type = 'HUMAN')
                             order by v.decided_by, v.decided_at desc)
                        )
                        select distinct k.subject, k.function from known k
                        where exists (select 1 from authority_assignment a
                                      where upper(a.function_code) = k.function and a.kind = 'CONFIRM'
                                        and a.revoked_at is null and a.effective_from <= ?
                                        and (a.effective_to is null or a.effective_to >= ?)
                                        and (a.domain_code = '*' or lower(a.domain_code) = lower(?)))
                        order by k.subject""",
                (rs, n) -> new Candidate(rs.getString(1), rs.getString(2)), today, today, area.strip());
    }
}
