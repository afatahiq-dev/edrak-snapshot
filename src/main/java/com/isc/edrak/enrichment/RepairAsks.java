package com.isc.edrak.enrichment;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * The evidence chain past "experiences built to solve it" (ADR-103 amendment 2, P3, H5; the owner's memo of 10
 * November 2026: expressed pain → core-pain assessment → … → comparable broken experiences → experiences that removed
 * them → proposed experience). Two asks, both a {@code tell} to the enrichment actors, which decide under the switch,
 * the ceiling, Article 11 and the repairs' own hourly allowance ({@code edrak.enrichment.repairs-per-hour}):
 * <ul>
 *   <li>REPAIRED_EXPERIENCES, once per pain version, when Helix weighed the pain real and core ({@link PainWeighed},
 *       and every hour the live pains so weighed that were not asked about yet);</li>
 *   <li>ADAPTATION, once per such answer, about its strongest case ({@link RepairsFiled}, and every hour the answers
 *       with a case that were not followed yet).</li>
 * </ul>
 * Off with {@code edrak.enrichment.repairs.enabled=false}.
 *
 * <p>Only live pain versions (PROPOSED or CONFIRMED) are asked about, never withdrawn, rejected or superseded ones.
 * A bounded rollout ({@code edrak.enrichment.repairs.only-experiences}, a comma-separated list of EXP- refs) asks only
 * about pains tied to those experiences, by a weighing, an answer or the catch-up alike; empty, every live pain. The
 * catch-up tells at most {@code edrak.enrichment.repairs.catch-up-most} of each per round (architects' directive of
 * 11 November 2026, priority 0: EXP-97 first, then the backlog).
 */
@Component
public class RepairAsks {

    private static final Logger log = LoggerFactory.getLogger(RepairAsks.class);

    /** At most this many of each are told to the actors per catch-up by default; each still under the allowance. */
    static final int CATCH_UP_MOST = 50;

    /** A live pain version, tied (proposed or confirmed) to one of the scope's experiences when a scope is set. */
    private static final String LIVE_IN_SCOPE = " " + """
            exists (select 1 from pain lp join pain_version lv on lv.pain_id = lp.id
                    where lp.public_id = %1$s and lv.version::text = %2$s
                      and lp.archived_at is null and lp.merged_into is null
                      and lv.state in ('PROPOSED', 'CONFIRMED')
                      and (cardinality(?::text[]) = 0 or exists (
                          select 1 from pain_relationship lr join experience le on le.id = lr.experience_id
                          where lr.pain_id = lp.id and lr.state in ('PROPOSED', 'CONFIRMED')
                            and le.public_id = any(?::text[]))))""";

    /**
     * Nothing asked of this kind is done or under way: no ask at all, or only failed automatic ones, the last more
     * than a day ago and fewer than the worker's attempts (EnrichmentWorker#retryOf decides the same way). Production,
     * 11 November 2026: an ask Helix refused (limit-reached) was otherwise never asked again.
     */
    private static final String NOT_DONE = " " + """
            not exists (select 1 from enrichment_request a where a.kind = %1$s and %2$s
                        and (a.status <> 'FAILED' or a.requested_at > ?))
                  and (select count(*) from enrichment_request a where a.kind = %1$s and %2$s
                       and a.trigger = 'AUTOMATIC') < ?\s""";

    private final EnrichmentDispatcher dispatcher;
    private final JdbcTemplate jdbc;
    private final boolean enabled;
    private final String[] onlyExperiences;
    private final int catchUpMost;

    public RepairAsks(EnrichmentDispatcher dispatcher, JdbcTemplate jdbc,
                      @Value("${edrak.enrichment.repairs.enabled:true}") boolean enabled,
                      @Value("${edrak.enrichment.repairs.only-experiences:}") String onlyExperiences,
                      @Value("${edrak.enrichment.repairs.catch-up-most:" + CATCH_UP_MOST + "}") int catchUpMost) {
        this.dispatcher = dispatcher;
        this.jdbc = jdbc;
        this.enabled = enabled;
        this.onlyExperiences = onlyExperiences == null ? new String[0] : Arrays.stream(onlyExperiences.split(","))
                .map(String::strip).filter(x -> !x.isEmpty()).map(x -> x.toUpperCase(Locale.ROOT))
                .toArray(String[]::new);
        this.catchUpMost = Math.max(0, catchUpMost);
    }

    /** The experiences a bounded rollout is limited to; empty, none (every live pain). */
    List<String> onlyExperiences() {
        return List.of(onlyExperiences);
    }

    /** Whether this pain version may be asked about now: live, and within the rollout's scope. */
    boolean eligible(String painRef, long painVersion) {
        return Boolean.TRUE.equals(jdbc.queryForObject("select " + LIVE_IN_SCOPE.formatted("?", "?"), Boolean.class,
                painRef, String.valueOf(painVersion), onlyExperiences, onlyExperiences));
    }

    /** A weighing committed: real and core, the actors decide whether to ask how it was repaired elsewhere. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onWeighed(PainWeighed weighed) {
        if (!enabled || weighed == null || weighed.painRef() == null || weighed.weight() == null) {
            return;
        }
        if (Boolean.TRUE.equals(weighed.weight().get("real")) && Boolean.TRUE.equals(weighed.weight().get("core"))
                && eligible(weighed.painRef(), weighed.painVersion())) {
            dispatcher.repairs(weighed.painRef(), weighed.painVersion());
        }
    }

    /** Repaired cases filed: the actors decide whether to ask how the strongest adapts here. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onRepairsFiled(RepairsFiled filed) {
        if (!enabled || filed == null) {
            return;
        }
        var live = jdbc.queryForObject("select " + LIVE_IN_SCOPE.formatted("r.input->>'painRef'",
                "r.input->>'painVersion'") + " from enrichment_request r where r.public_id = ?", Boolean.class,
                onlyExperiences, onlyExperiences, filed.repairsRef());
        if (Boolean.TRUE.equals(live)) {
            dispatcher.adaptation(filed.repairsRef());
        }
    }

    /** One pain version to ask about. */
    record Weighed(String painRef, long painVersion) {
    }

    /**
     * The live pain versions (PROPOSED or CONFIRMED, never withdrawn, rejected or superseded) whose latest weighing
     * judged them real and core, with no REPAIRED_EXPERIENCES ask yet; the oldest weighed first, at most
     * {@code limit}. Production, 11 November 2026: without the version's state, all 122 asks went to withdrawn
     * pains (911 withdrawn as integration-test output), oldest first, and no live pain was asked about.
     */
    List<Weighed> notAsked(int limit) {
        return jdbc.query("""
                with latest as (
                    select distinct on (s.object_ref, s.object_version) s.object_ref, s.object_version, s.weight,
                           s.created_at
                    from enrichment_suggestion s
                    where s.object_kind = 'PAIN_WEIGHT'
                    order by s.object_ref, s.object_version, s.created_at desc)
                select l.object_ref, l.object_version
                from latest l
                where (l.weight ->> 'real') = 'true' and (l.weight ->> 'core') = 'true'
                  and """ + LIVE_IN_SCOPE.formatted("l.object_ref", "l.object_version::text") + """
                  and """ + NOT_DONE.formatted("'REPAIRED_EXPERIENCES'",
                "a.input->>'painRef' = l.object_ref and a.input->>'painVersion' = l.object_version::text") + """
                order by l.created_at
                limit ?""", (rs, n) -> new Weighed(rs.getString(1), rs.getLong(2)), onlyExperiences,
                onlyExperiences, retryBefore(), EnrichmentWorker.REPAIR_ATTEMPTS, limit);
    }

    /**
     * The REPAIRED_EXPERIENCES answers with a case filed, about a live pain in scope, whose ADAPTATION was not asked
     * yet or failed long enough ago to be asked again; at most {@code limit}.
     */
    List<String> notFollowed(int limit) {
        return jdbc.queryForList("""
                select r.public_id from enrichment_request r
                where r.kind = 'REPAIRED_EXPERIENCES' and r.status = 'ANSWERED'
                  and exists (select 1 from helix_suggestion s where s.enrichment_ref = r.public_id
                              and s.kind = 'REPAIR')
                  and """ + NOT_DONE.formatted("'ADAPTATION'", "a.input->>'repairsRef' = r.public_id") + """
                  and """ + LIVE_IN_SCOPE.formatted("r.input->>'painRef'", "r.input->>'painVersion'") + """
                order by r.finished_at
                limit ?""", String.class, retryBefore(), EnrichmentWorker.REPAIR_ATTEMPTS, onlyExperiences,
                onlyExperiences, limit);
    }

    /** Failed asks older than this are told to the worker again, which decides the retry (a day, three in all). */
    private java.sql.Timestamp retryBefore() {
        return java.sql.Timestamp.from(java.time.Instant.now().minus(EnrichmentWorker.PAIN_WEIGHT_DAY));
    }

    /**
     * The hourly catch-up: answers not followed yet, then pains weighed real and core before this or whose ask the
     * hour had no room for, told to the actors in that order.
     *
     * @return how many were told
     */
    @Scheduled(fixedDelayString = "${edrak.enrichment.repairs.catch-up-every:PT1H}",
            initialDelayString = "${edrak.enrichment.repairs.catch-up-initial-delay:PT9M}")
    public int catchUp() {
        if (!enabled || !dispatcher.automaticOn()) {
            return 0;
        }
        try {
            // Answers first: the two asks share one allowance, and the actors take what they are told in order, so a
            // backlog of weighed pains would otherwise take every hour's room and no case would ever be adapted
            // (production, 10 November 2026: ten repairs asked in the first round, no adaptation).
            var answers = notFollowed(catchUpMost);
            answers.forEach(dispatcher::adaptation);
            var weighed = notAsked(catchUpMost);
            weighed.forEach(w -> dispatcher.repairs(w.painRef(), w.painVersion()));
            if (!weighed.isEmpty() || !answers.isEmpty()) {
                log.info("{} pain(s) weighed real and core and {} repaired-case answer(s) were told to the enrichment "
                        + "actors.", weighed.size(), answers.size());
            }
            return weighed.size() + answers.size();
        } catch (RuntimeException failure) {
            log.warn("The pains and answers awaiting repairs or adaptation could not be read: {}",
                    failure.getMessage());
            return 0;
        }
    }
}
