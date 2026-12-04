package com.isc.edrak.pain;

import com.isc.edrak.enrichment.PainWeighed;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import jakarta.annotation.PreDestroy;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Helix's weighing confirms a pain an agent brought (the owner, 9 November 2026: "if the pain in a broken experience
 * is introduced by Nawaar or Labeeb and confirmed by Helix, it is enough for the time being to go with, no need for
 * other persons from ISC to confirm; it is only the capability from ISC to confirm its own presented capabilities
 * before going to assemble"; ADR-103 amendment 1).
 *
 * <p>Heard after a weighing commits ({@link PainWeighed}) and acted on <em>on a thread of its own</em>, one weighing
 * after another: never inside the committing thread's after-commit callback, which still holds that transaction's
 * connection — confirming there, with what a confirmation sets off, held several connections per weighing and drained
 * the pool under load. When it is done it publishes {@link HelixWeighingSettled}, which tells the agent (the notice
 * says what came of it). When Helix judged the version weighed both real and core:
 * <ul>
 *   <li>a PROPOSED version Labeeb or Nawaar brought from a conversation, the pain's newest, is confirmed
 *       ({@link PainRegister#confirmOnHelixWeight}) — unless a check a person's confirmation makes holds it back
 *       (personas no one has confirmed);</li>
 *   <li>and the confirmed version, if no ruling binds it, is ruled core on the weighing
 *       ({@link PainContests#ruleOnHelixWeight}).</li>
 * </ul>
 * A weighing that judges the pain not real or not core changes nothing: the pain stays PROPOSED, the agent is told,
 * and the next moves ask the person to say more ({@code STRENGTHEN_PAIN}). No contest is opened either way.
 *
 * <p>Each pain in a transaction of its own: failing to confirm never undoes the weighing. With
 * {@code edrak.pain.helix-confirms.catch-up} on, pains weighed real and core before the ruling are confirmed the same
 * way, a batch each hour. And when a persona is confirmed (amendment 1a: Helix suggests it, Labeeb, Nawaar or a person
 * confirms it), the pains it held back are tried again at once ({@link #onPersonaConfirmed}).
 */
@Component
public class HelixConfirmsPains {

    private static final Logger log = LoggerFactory.getLogger(HelixConfirmsPains.class);

    private final PainRegister register;
    private final PainContests contests;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final HelixConfirmationProperties properties;
    private final ApplicationEventPublisher events;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        var t = new Thread(r, "helix-confirms");
        t.setDaemon(true);
        return t;
    });

    public HelixConfirmsPains(PainRegister register, PainContests contests, JdbcTemplate jdbc,
                              PlatformTransactionManager transactions, HelixConfirmationProperties properties,
                              ApplicationEventPublisher events) {
        this.events = events;
        this.register = register;
        this.contests = contests;
        this.jdbc = jdbc;
        this.properties = properties == null ? new HelixConfirmationProperties(null, null, null) : properties;
        this.tx = new TransactionTemplate(transactions);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Whether a weighing, as the suggestion row keeps it, judges the pain both real and core. */
    public static boolean realAndCore(Map<String, Object> weight) {
        return weight != null && Boolean.TRUE.equals(weight.get("real")) && Boolean.TRUE.equals(weight.get("core"));
    }

    /** Whether the ruling is on ({@code edrak.pain.helix-confirms.enabled}). */
    public boolean enabled() {
        return properties.enabled();
    }

    /** Every weighing, after it commits: acted on in turn on this component's own thread. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onWeighed(PainWeighed weighed) {
        if (weighed == null) {
            return;
        }
        worker.execute(() -> settle(weighed));
    }

    /** Confirms and rules on the weighing when it judges the pain real and core, then says it is settled. */
    void settle(PainWeighed weighed) {
        var outcome = Outcome.NOTHING;
        if (properties.enabled() && realAndCore(weighed.weight())) {
            outcome = apply(weighed.painRef(), weighed.painVersion(), weighed.request());
        }
        try {
            if (events != null) {
                events.publishEvent(new HelixWeighingSettled(weighed, outcome));
            }
        } catch (RuntimeException failure) {
            log.warn("{}: the settled weighing of {} was not passed on: {}", weighed.request(), weighed.painRef(),
                    failure.getMessage());
        }
    }

    /**
     * A persona was confirmed — by a person, or by Labeeb or Nawaar on Helix's suggestion (the owner, 9 November 2026;
     * ADR-103 amendment 1a): after it commits, the pains held back for want of it are tried again, on this component's
     * own thread. Never in the committing thread's after-commit callback, which still holds that transaction's
     * connection (the pool drained that way before).
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onPersonaConfirmed(com.isc.edrak.persona.PersonaConfirmed confirmed) {
        if (confirmed == null || confirmed.code() == null) {
            return;
        }
        worker.execute(() -> {
            try {
                retryHeldBy(confirmed.code());
            } catch (RuntimeException failure) {
                log.warn("{}: the pains held back for it were not tried again: {}", confirmed.personaRef(),
                        failure.getMessage());
            }
        });
    }

    /**
     * Tries again every pain Helix's weighing would confirm (the {@link #waiting} criteria, the day's wait after a
     * refusal aside) whose newest version names this persona code, as the catch-up does. Whether the catch-up is on
     * does not matter: the pain was weighed real and core, and only the persona held it back.
     *
     * @return how many were confirmed
     */
    public int retryHeldBy(String personaCode) {
        if (!properties.enabled() || personaCode == null) {
            return 0;
        }
        var done = 0;
        for (var row : waiting(RETRY_MOST, personaCode)) {
            if (apply((String) row[0], (Long) row[1], (String) row[2]) == Outcome.CONFIRMED) {
                done++;
            }
        }
        if (done > 0) {
            log.info("Persona {} confirmed: {} pains held back for it were confirmed on Helix's weighing.",
                    personaCode, done);
        }
        return done;
    }

    /** How many pains one confirmed persona releases at most in one go; the catch-up takes the rest. */
    static final int RETRY_MOST = 200;

    /** For tests: waits until every weighing handed to the worker so far is settled. */
    public void awaitSettled() {
        try {
            worker.submit(() -> { }).get(30, TimeUnit.SECONDS);
        } catch (Exception interrupted) {
            throw new IllegalStateException("Helix's weighings were not settled in time", interrupted);
        }
    }

    /** ADR-103 amendment 2, Q3; absent in narrow wiring. */
    private com.isc.edrak.governance.ReviewPolicy reviewPolicy;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setReviewPolicy(com.isc.edrak.governance.ReviewPolicy reviewPolicy) {
        this.reviewPolicy = reviewPolicy;
    }

    @PreDestroy
    void stop() {
        worker.shutdown();
    }

    /**
     * Confirms and rules on one weighing, real and core, in a transaction of its own.
     *
     * @return what came of it: CONFIRMED (and ruled), RULED (already confirmed by a person), or NOTHING
     */
    public Outcome apply(String painRef, long version, String enrichmentRef) {
        try {
            var result = tx.execute(status -> {
                if (reviewPolicy != null) {
                    // ADR-103 amendment 2, Q3: where the area's policy requires a qualified review of a pain's
                    // confirmation, Helix's weighing is not that review (refused in ENFORCE; audited in WATCH).
                    // No area is seeded with one: by default Helix confirms an eligible pain in every area.
                    var area = register.require(painRef, com.isc.edrak.security.CallerIdentity.system("edrakqi"))
                            .getAreaCode();
                    reviewPolicy.require(com.isc.edrak.security.CallerIdentity.system("edrakqi"), true,
                            java.util.List.of(area), com.isc.edrak.governance.ReviewPolicy.Decision.CONFIRM_PAIN,
                            PainRegister.OBJECT_PAIN_VERSION, painRef, version);
                }
                var confirmed = register.confirmOnHelixWeight(painRef, version, enrichmentRef, null).isPresent();
                var ruled = contests.ruleOnHelixWeight(painRef, version, enrichmentRef).isPresent();
                return confirmed ? Outcome.CONFIRMED : ruled ? Outcome.RULED : Outcome.NOTHING;
            });
            if (result != Outcome.NOTHING) {
                log.info("{} v{}: {} on Helix's weighing {} (owner's ruling, 9 November 2026).", painRef, version,
                        result == Outcome.CONFIRMED ? "confirmed and ruled core" : "ruled core", enrichmentRef);
            }
            return result;
        } catch (RuntimeException failure) {
            log.warn("{} v{}: not confirmed on Helix's weighing {}: {}", painRef, version, enrichmentRef,
                    failure.getMessage());
            return Outcome.NOTHING;
        }
    }

    /** What a weighing came to. */
    public enum Outcome { CONFIRMED, RULED, NOTHING }

    /**
     * The pains weighed real and core before the ruling (or while it was off): the newest version of a live pain an
     * agent brought, PROPOSED, whose latest weighing judged it real and core; and such a pain already CONFIRMED that no
     * ruling binds. Oldest first, at most {@code limit}.
     */
    List<Object[]> waiting(int limit) {
        return waiting(limit, null);
    }

    /**
     * The same; with a persona code, only the pains whose newest version names it, and the day's wait after a refusal
     * does not apply (the persona that held them back has just been confirmed).
     */
    List<Object[]> waiting(int limit, String personaCode) {
        if (personaCode != null) {
            var held = WAITING.replace("$PERSONA", "and v.state = 'PROPOSED' and ? = any(v.persona_codes)")
                    .replace("$DENIED", "");
            return jdbc.query(held, (rs, n) -> new Object[]{rs.getString(1), rs.getLong(2), rs.getString(3)},
                    personaCode, limit);
        }
        return jdbc.query(WAITING.replace("$PERSONA", "").replace("$DENIED", DENIED_TODAY),
                (rs, n) -> new Object[]{rs.getString(1), rs.getLong(2), rs.getString(3)}, limit);
    }

    private static final String DENIED_TODAY = """
                  and not exists (
                      select 1 from audit_event a
                      where a.object_type = 'PAIN_VERSION' and a.object_id = v.id
                        and a.occurred_at > now() - interval '1 day'
                        and a.action = 'PAIN_CONFIRMED' and a.outcome = 'DENIED'
                        and a.detail ->> 'basis' = 'HELIX_WEIGHT')""";

    private static final String WAITING = """
                with latest as (
                    select distinct on (s.object_ref, s.object_version) s.object_ref, s.object_version, s.weight,
                           r.public_id as request
                    from enrichment_suggestion s join enrichment_request r on r.id = s.request_id
                    where s.object_kind = 'PAIN_WEIGHT'
                    order by s.object_ref, s.object_version, s.created_at desc)
                select p.public_id, v.version, l.request
                from pain p join pain_version v on v.pain_id = p.id
                join latest l on l.object_ref = p.public_id and l.object_version = v.version
                where p.archived_at is null and p.merged_into is null
                  and v.origin in ('AGENT_CONVERSATION', 'AGENT_REPORT')
                  and v.version = (select max(x.version) from pain_version x where x.pain_id = p.id)
                  and (l.weight ->> 'real') = 'true' and (l.weight ->> 'core') = 'true'
                  and (v.state = 'PROPOSED'
                       or (v.state = 'CONFIRMED' and not exists (
                              select 1 from pain_core_ruling c where c.pain_id = p.id and c.superseded_at is null)))
                  $PERSONA
                  $DENIED
                order by v.proposed_at
                limit ?""";

    /**
     * The hourly catch-up ({@code edrak.pain.helix-confirms.catch-up}, default off): pains weighed real and core
     * before the ruling are confirmed and ruled as a new weighing would be. A pain held back (unconfirmed personas)
     * is tried again a day after its refusal, which is on the audit.
     *
     * @return how many pains were confirmed or ruled
     */
    @Scheduled(fixedDelayString = "${edrak.pain.helix-confirms.catch-up-every:PT1H}",
            initialDelayString = "${edrak.pain.helix-confirms.catch-up-initial-delay:PT5M}")
    public int catchUp() {
        if (!properties.enabled() || !properties.catchUp() || properties.catchUpPerHour() == 0) {
            return 0;
        }
        var done = 0;
        for (var row : waiting(properties.catchUpPerHour())) {
            if (apply((String) row[0], (Long) row[1], (String) row[2]) != Outcome.NOTHING) {
                done++;
            }
        }
        if (done > 0) {
            log.info("Helix's weighings confirmed or ruled {} pains brought before the owner's ruling.", done);
        }
        return done;
    }
}
