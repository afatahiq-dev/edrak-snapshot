package com.isc.edrak.attention;

import com.isc.edrak.common.Classification;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.temporal.ChronoUnit;

/**
 * What the standing rules did today (owner, 18 October 2026): how many knowledge versions EdrakQi confirmed under a
 * rule, and how many a rule would have confirmed while dry run is on. Read from {@code standing_rule_verdict}, the
 * verdict table the rules write; counted per knowledge version, so a verdict reaffirmed by the hourly sweep is not
 * counted twice. The day is the UTC day, as the digest's.
 *
 * <p>Attention stands without the rules: where the verdict table does not exist there is nothing to count, and the
 * question is asked of the catalogue first, because a failed statement would end the board's read-only transaction.
 * Only what the caller is cleared to read is counted, so a count cannot give away what the board would not show.
 */
@Component
public class StandingRulesToday {

    /**
     * @param confirmed    confirmed under a standing rule today
     * @param wouldConfirm a rule would have confirmed today, in dry run
     */
    public record Tally(int confirmed, int wouldConfirm) {

        static final Tally NONE = new Tally(0, 0);

        public boolean none() {
            return confirmed == 0 && wouldConfirm == 0;
        }
    }

    private final JdbcTemplate jdbc;
    private final Clock clock;

    public StandingRulesToday(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public Tally today(CallerIdentity caller) {
        if (!Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT to_regclass('standing_rule_verdict') IS NOT NULL", Boolean.class))) {
            return Tally.NONE;
        }
        var start = clock.instant().truncatedTo(ChronoUnit.DAYS);
        var end = start.plus(1, ChronoUnit.DAYS);
        int[] counted = {0, 0};
        jdbc.query("SELECT v.verdict, kv.classification, count(DISTINCT v.knowledge_version_id) AS n "
                        + "FROM standing_rule_verdict v JOIN knowledge_version kv ON kv.id = v.knowledge_version_id "
                        + "WHERE v.verdict IN ('CONFIRMED', 'WOULD_CONFIRM') "
                        + "AND greatest(v.evaluated_at, coalesce(v.reaffirmed_at, v.evaluated_at)) >= ? "
                        + "AND greatest(v.evaluated_at, coalesce(v.reaffirmed_at, v.evaluated_at)) < ? "
                        + "GROUP BY v.verdict, kv.classification",
                rs -> {
                    if (!readable(caller, rs.getString("classification"))) {
                        return;
                    }
                    counted["CONFIRMED".equals(rs.getString("verdict")) ? 0 : 1] += rs.getInt("n");
                },
                Timestamp.from(start), Timestamp.from(end));
        return new Tally(counted[0], counted[1]);
    }

    private static boolean readable(CallerIdentity caller, String classification) {
        try {
            return caller.mayRead(Classification.valueOf(classification));
        } catch (IllegalArgumentException | NullPointerException unknown) {
            return false;
        }
    }
}
