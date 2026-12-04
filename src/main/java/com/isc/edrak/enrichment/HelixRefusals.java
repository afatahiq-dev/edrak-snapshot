package com.isc.edrak.enrichment;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Whether Helix is refusing EdrakQi's asks, and which pains it did not weigh (owner, 23 November 2026: "make EdrakQi
 * say when Helix refuses").
 *
 * <p>SES-00001313, 22 November 2026: the person brought a new pain, the chat proposed PAIN-00002016 and told them it
 * was "offered to Helix to weigh". Helix had answered nothing since 12 November — every run ended with its product's
 * setup instead of an answer — and the weighing failed three seconds later. The chat never said so: the person was
 * left waiting for a weighing that could not come.
 *
 * <p>Read from {@code enrichment_request}, counting only asks that reached Helix ({@code started_at} set): one kept
 * waiting for the hour's allowance ({@link EnrichmentWorker#LIMIT_REACHED}) or refused by EdrakQi before it left
 * (status {@code REFUSED}, a confidential experience) is not Helix refusing.
 */
@Component
public class HelixRefusals {

    private final JdbcTemplate jdbc;

    public HelixRefusals(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Helix's last ask failed: why, when, and when Helix last answered (null when never). */
    public record Refusing(String why, Instant at, Instant lastAnswered) {
    }

    /** A pain whose latest weighing reached Helix and failed. */
    public record Unweighed(String painRef, String enrichmentRef, String why, Instant at) {
    }

    /** Present when the last ask that reached Helix ended without an answer. */
    public Optional<Refusing> now() {
        var last = jdbc.query("""
                select status, failure, finished_at from enrichment_request
                 where started_at is not null and finished_at is not null and status in ('ANSWERED', 'FAILED')
                 order by finished_at desc limit 1
                """, (rs, n) -> new Object[]{rs.getString(1), rs.getString(2), rs.getTimestamp(3)});
        if (last.isEmpty() || !"FAILED".equals(last.get(0)[0])) {
            return Optional.empty();
        }
        var answered = jdbc.queryForObject(
                "select max(finished_at) from enrichment_request where status = 'ANSWERED'", Timestamp.class);
        return Optional.of(new Refusing((String) last.get(0)[1], ((Timestamp) last.get(0)[2]).toInstant(),
                answered == null ? null : answered.toInstant()));
    }

    /** When Helix last answered any ask, up to {@code asOf}; null when it never has. */
    public Instant lastAnswered(Instant asOf) {
        var answered = jdbc.queryForObject(
                "select max(finished_at) from enrichment_request where status = 'ANSWERED' and finished_at <= ?",
                Timestamp.class, Timestamp.from(asOf));
        return answered == null ? null : answered.toInstant();
    }

    /**
     * The pains among {@code painRefs} whose latest weighing reached Helix and failed. A pain still waiting, being
     * asked, asked again or answered is not one.
     */
    public List<Unweighed> unweighed(Collection<String> painRefs) {
        if (painRefs == null || painRefs.isEmpty()) {
            return List.of();
        }
        return jdbc.query("""
                select pain, public_id, failure, finished_at from (
                  select distinct on (input->>'painRef') input->>'painRef' as pain, public_id, status, failure,
                         started_at, finished_at
                    from enrichment_request
                   where kind = 'PAIN_WEIGHT' and input->>'painRef' = any(?)
                   order by input->>'painRef', requested_at desc) latest
                 where status = 'FAILED' and started_at is not null
                 order by finished_at
                """, (rs, n) -> new Unweighed(rs.getString(1), rs.getString(2), rs.getString(3),
                rs.getTimestamp(4).toInstant()), (Object) painRefs.toArray(String[]::new));
    }
}
