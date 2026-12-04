package com.isc.edrak.pain;

import com.isc.edrak.outbox.EventType;
import com.isc.edrak.outbox.OutboxEventRecorded;
import com.isc.edrak.outbox.OutboxRecorder;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Pain links confirm automatically (the owner, 3 December 2026: "go with A and B, I want everything to be automatic,
 * with a capability granted to the authorised, e.g. the Knowledge Office, to unlink on demand").
 *
 * <p>A link says a pain is felt in an experience ({@code pain_relationship}). Until now only a person confirmed one,
 * area by area: one was ever confirmed, and 875 waited.
 * <ul>
 *   <li><b>A.</b> A PROPOSED link whose pain's newest version is CONFIRMED and ruled core, and whose experience has a
 *       CONFIRMED version, is confirmed in EdrakQi's name, basis {@value #BASIS_CORE}. Tried whenever a link is
 *       proposed, a pain confirmed or ruled core, or an experience confirmed, and in an hourly sweep.</li>
 *   <li><b>B.</b> Any other live link ({@link #awaitingHelix}) is put to Helix ({@code PAIN_LINK}); a yes confirms it,
 *       basis {@value #BASIS_HELIX}, the ENR- kept ({@link #confirmOnHelix}). A no leaves it PROPOSED.</li>
 *   <li><b>Unlink.</b> A pair a person unlinked ({@link PainRegister#unlinkRelationship}) is never confirmed
 *       automatically again, nor put to Helix.</li>
 * </ul>
 * Each act on a thread of its own, after the act that set it off commits; failing to confirm never undoes that act.
 */
@Component
public class PainLinkConfirmations {

    private static final Logger log = LoggerFactory.getLogger(PainLinkConfirmations.class);

    public static final String BASIS_CORE = "CORE_PAIN_CONFIRMED_EXPERIENCE";
    public static final String BASIS_HELIX = "HELIX_LINK";
    /** How many links one sweep confirms at most; the rest wait for the next. */
    static final int SWEEP_MOST = 500;

    private final PainRegister register;
    private final JdbcTemplate jdbc;
    private final boolean enabled;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        var t = new Thread(r, "pain-links");
        t.setDaemon(true);
        return t;
    });

    public PainLinkConfirmations(PainRegister register, JdbcTemplate jdbc,
                                 @Value("${edrak.pain.links.auto-confirm:true}") boolean enabled) {
        this.register = register;
        this.jdbc = jdbc;
        this.enabled = enabled;
    }

    /** Whether A is on ({@code edrak.pain.links.auto-confirm}). */
    public boolean enabled() {
        return enabled;
    }

    // ---- what qualifies -------------------------------------------------------------------------------------------

    /** The link is PROPOSED, both ends live, and nobody unlinked the pair. */
    private static final String LIVE = """
            r.state = 'PROPOSED'
            and p.merged_into is null and p.archived_at is null
            and not exists (select 1 from pain_relationship u where u.pain_id = r.pain_id
                            and u.experience_id = r.experience_id and u.unlinked_at is not null)""";

    /** A's test: the pain's newest version CONFIRMED and ruled core, the experience with a CONFIRMED version. */
    private static final String CORE_AND_CONFIRMED = """
            (select v.state from pain_version v where v.pain_id = r.pain_id order by v.version desc limit 1) = 'CONFIRMED'
            and exists (select 1 from pain_core_ruling c where c.pain_id = r.pain_id and c.core
                        and c.superseded_at is null)
            and exists (select 1 from experience_version ev where ev.experience_id = r.experience_id
                        and ev.state = 'CONFIRMED')""";

    /** B's test besides LIVE: the pain's newest version still stands, the experience's newest is not given up. */
    private static final String ENDS_STAND = """
            (select v.state from pain_version v where v.pain_id = r.pain_id order by v.version desc limit 1)
                in ('PROPOSED', 'CONFIRMED')
            and (select ev.state from experience_version ev where ev.experience_id = r.experience_id
                 order by ev.version desc limit 1) not in ('REJECTED', 'WITHDRAWN', 'ARCHIVED')""";

    /** Whether A confirms this link now. */
    public boolean coreQualifies(String linkRef) {
        var n = jdbc.queryForObject("select count(*) from pain_relationship r join pain p on p.id = r.pain_id "
                + "where r.public_id = ? and " + LIVE + " and " + CORE_AND_CONFIRMED, Long.class, linkRef);
        return n != null && n > 0;
    }

    /** Whether Helix may be asked about this link (B): live, its ends standing, and A does not settle it. */
    public boolean helixMayConfirm(String linkRef) {
        var n = jdbc.queryForObject("select count(*) from pain_relationship r join pain p on p.id = r.pain_id "
                + "where r.public_id = ? and " + LIVE + " and " + ENDS_STAND + " and not (" + CORE_AND_CONFIRMED + ")",
                Long.class, linkRef);
        return n != null && n > 0;
    }

    /**
     * The links waiting for Helix (B): core pains first, then confirmed pains, then the oldest proposal.
     *
     * @param limit at most this many
     */
    public List<String> awaitingHelix(int limit) {
        return jdbc.queryForList("""
                select r.public_id from pain_relationship r join pain p on p.id = r.pain_id
                where %s and %s and not (%s)
                  and not exists (select 1 from enrichment_request q where q.kind = 'PAIN_LINK'
                                  and q.input->>'linkRef' = r.public_id
                                  and q.status in ('PENDING', 'RUNNING', 'ANSWERED', 'REFUSED'))
                  and (select count(*) from enrichment_request q where q.kind = 'PAIN_LINK'
                       and q.input->>'linkRef' = r.public_id and q.status = 'FAILED'
                       and q.failure is distinct from 'Helix is still answering in this thread.'
                       and q.failure is distinct from 'Helix account has no credits.') < 3
                order by exists (select 1 from enrichment_request q where q.kind = 'PAIN_LINK'
                                 and q.input->>'linkRef' = r.public_id),
                         exists (select 1 from pain_core_ruling c where c.pain_id = r.pain_id and c.core
                                 and c.superseded_at is null) desc,
                         (select v.state from pain_version v where v.pain_id = r.pain_id
                          order by v.version desc limit 1) = 'CONFIRMED' desc,
                         r.proposed_at
                limit ?""".formatted(LIVE, ENDS_STAND, CORE_AND_CONFIRMED), String.class, limit);
    }

    // ---- A ------------------------------------------------------------------------------------------------------

    /** Confirms the link on A when it qualifies. */
    public Optional<PainRelationship> confirmIfCore(String linkRef) {
        if (!enabled || !coreQualifies(linkRef)) {
            return Optional.empty();
        }
        try {
            var done = register.confirmRelationshipOn(linkRef, BASIS_CORE, null, "Its pain is confirmed and ruled "
                    + "core, and its experience is confirmed: confirmed in EdrakQi's name (" + PersistentPainRegister
                    .LINKS_OWNER_RULING + ").");
            done.ifPresent(l -> log.info("{}: confirmed, a confirmed core pain in a confirmed experience.", linkRef));
            return done;
        } catch (RuntimeException failure) {
            log.warn("{}: not confirmed on its core pain: {}", linkRef, failure.getMessage());
            return Optional.empty();
        }
    }

    // ---- B ------------------------------------------------------------------------------------------------------

    /** Confirms the link on Helix's yes ({@code enrichmentRef}), when Helix may still confirm it. */
    public Optional<PainRelationship> confirmOnHelix(String linkRef, String enrichmentRef) {
        if (!helixMayConfirm(linkRef)) {
            // A settles it, or it changed while Helix was answering.
            return confirmIfCore(linkRef);
        }
        try {
            var done = register.confirmRelationshipOn(linkRef, BASIS_HELIX, enrichmentRef, "Helix judged the pain "
                    + "felt in this experience (" + enrichmentRef + "): confirmed in EdrakQi's name ("
                    + PersistentPainRegister.LINKS_OWNER_RULING + ").");
            done.ifPresent(l -> log.info("{}: confirmed on Helix's judgement {}.", linkRef, enrichmentRef));
            return done;
        } catch (RuntimeException failure) {
            log.warn("{}: not confirmed on Helix's judgement {}: {}", linkRef, enrichmentRef, failure.getMessage());
            return Optional.empty();
        }
    }

    // ---- when -----------------------------------------------------------------------------------------------------

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onRecorded(OutboxEventRecorded changed) {
        if (!enabled || changed == null || changed.aggregatePublicId() == null) {
            return;
        }
        var type = changed.eventType();
        if (type == EventType.PAIN_RELATIONSHIP_PROPOSED
                && OutboxRecorder.AGGREGATE_PAIN_RELATIONSHIP.equals(changed.aggregateType())) {
            later(List.of(changed.aggregatePublicId()));
        } else if (type == EventType.PAIN_CONFIRMED && OutboxRecorder.AGGREGATE_PAIN.equals(changed.aggregateType())) {
            later(linksOfPain(changed.aggregatePublicId()));
        } else if (type == EventType.EXPERIENCE_CONFIRMED && changed.aggregateId() != null
                && OutboxRecorder.AGGREGATE_EXPERIENCE.equals(changed.aggregateType())) {
            later(jdbc.queryForList("select public_id from pain_relationship where experience_id = ? "
                    + "and state = 'PROPOSED'", String.class, changed.aggregateId()));
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onRuled(PainRuledCore ruled) {
        if (enabled && ruled != null && ruled.core()) {
            later(linksOfPain(ruled.painRef()));
        }
    }

    private List<String> linksOfPain(String painRef) {
        return jdbc.queryForList("select r.public_id from pain_relationship r join pain p on p.id = r.pain_id "
                + "where p.public_id = ? and r.state = 'PROPOSED'", String.class, painRef);
    }

    private void later(List<String> links) {
        if (links.isEmpty()) {
            return;
        }
        worker.execute(() -> links.forEach(this::confirmIfCore));
    }

    /**
     * The hourly sweep: every link A confirms now, at most {@value #SWEEP_MOST} a run — the links proposed before the
     * ruling, and any a missed event left behind.
     *
     * @return how many were confirmed
     */
    @Scheduled(fixedDelayString = "${edrak.pain.links.sweep-every:PT1H}",
            initialDelayString = "${edrak.pain.links.sweep-initial-delay:PT6M}")
    public int sweep() {
        if (!enabled) {
            return 0;
        }
        var done = 0;
        try {
            var links = jdbc.queryForList("select r.public_id from pain_relationship r join pain p on p.id = r.pain_id "
                    + "where " + LIVE + " and " + CORE_AND_CONFIRMED + " order by r.proposed_at limit ?",
                    String.class, SWEEP_MOST);
            for (var link : links) {
                if (confirmIfCore(link).isPresent()) {
                    done++;
                }
            }
        } catch (RuntimeException failure) {
            log.warn("The pain links were not swept: {}", failure.getMessage());
        }
        if (done > 0) {
            log.info("{} pain link(s) confirmed: confirmed core pains in confirmed experiences.", done);
        }
        return done;
    }

    /** For tests: waits until every link handed to the worker so far is tried. */
    public void awaitSettled() {
        try {
            worker.submit(() -> { }).get(30, TimeUnit.SECONDS);
        } catch (Exception interrupted) {
            throw new IllegalStateException("The pain links were not settled in time", interrupted);
        }
    }

    @PreDestroy
    void stop() {
        worker.shutdown();
    }
}
