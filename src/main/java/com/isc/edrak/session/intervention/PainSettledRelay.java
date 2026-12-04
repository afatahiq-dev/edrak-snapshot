package com.isc.edrak.session.intervention;

import com.isc.edrak.common.QuotedData;
import com.isc.edrak.governance.LifecycleState;
import com.isc.edrak.outbox.EventType;
import com.isc.edrak.outbox.OutboxEventRecorded;
import com.isc.edrak.outbox.OutboxRecorder;
import com.isc.edrak.pain.ConfirmationBasis;
import com.isc.edrak.pain.PainConfirmations;
import com.isc.edrak.pain.PainContests;
import com.isc.edrak.pain.PainRepository;
import com.isc.edrak.pain.PainRuledCore;
import com.isc.edrak.pain.PainVersion;
import com.isc.edrak.pain.PainVersionRepository;
import com.isc.edrak.pain.PersistentPainRegister;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * EdrakQi tells the agent whenever its pain is confirmed or ruled core (the owner, 30 November 2026: "tell labeeb
 * whenever its pain is confirmed or core").
 *
 * <p>Before this, the agent heard only through {@link PainWeighedRelay}'s {@code PAIN_WEIGHED}, and only when a fresh
 * Helix weighing confirmed the pain. It heard nothing when a person confirmed it, when Helix's weighing confirmed it
 * later (a persona released, the hourly catch-up), when a confirmed pain was ruled core afterwards, or when the pain
 * it brought matched one already on the list.
 *
 * <p><strong>When.</strong> After a pain version is confirmed ({@code PAIN_CONFIRMED} on the outbox), by whomever, and
 * after a pain is ruled core ({@link PainRuledCore}), by a person, a named domain actor or Helix's weighing. A ruling
 * of "not core" tells nobody.
 *
 * <p><strong>Whom.</strong> Every agent conversation that brought the pain or heard it: the session a version was
 * brought from ({@code AGENT_CONVERSATION}), the session a revealed pain's request came from ({@code AGENT_REPORT},
 * ADR-106), and every session that recorded an observation of it (a matched report, a customer heard with it). The
 * newest {@value #MOST_SESSIONS} at most. Written to each session's log whatever its state
 * ({@link InterventionService#raiseOnRecord}): pushed while it is open, read with {@code edrak.session_events} once it
 * has closed. A discarded conversation is told nothing.
 *
 * <p><strong>Once.</strong> One {@code PAIN_CONFIRMED} per pain version per session, and one more when it is then
 * ruled core: the notice's standing is "CONFIRMED vN", or "CONFIRMED vN CORE". A confirmation and a core ruling made
 * together (Helix's weighing does both) arrive as one notice, read after both committed.
 *
 * <p>Acted on on a thread of its own, after the act commits: never in the committing thread's after-commit callback,
 * which still holds that transaction's connection (see {@link com.isc.edrak.pain.HelixConfirmsPains}). Failing to tell
 * never undoes the confirmation or the ruling.
 */
@Component
public class PainSettledRelay {

    private static final Logger log = LoggerFactory.getLogger(PainSettledRelay.class);

    public static final String TYPE = "PAIN_CONFIRMED";
    static final int MOST_SESSIONS = 20;

    private final InterventionService interventions;
    private final PainRepository pains;
    private final PainVersionRepository painVersions;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final ObjectProvider<PainContests> contests;
    private final ObjectProvider<PainConfirmations> confirmations;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        var t = new Thread(r, "pain-settled-relay");
        t.setDaemon(true);
        return t;
    });

    public PainSettledRelay(InterventionService interventions, PainRepository pains, PainVersionRepository painVersions,
                            JdbcTemplate jdbc, Clock clock, ObjectProvider<PainContests> contests,
                            ObjectProvider<PainConfirmations> confirmations) {
        this.interventions = interventions;
        this.pains = pains;
        this.painVersions = painVersions;
        this.jdbc = jdbc;
        this.clock = clock;
        this.contests = contests;
        this.confirmations = confirmations;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onRecorded(OutboxEventRecorded changed) {
        if (changed == null || changed.eventType() != EventType.PAIN_CONFIRMED
                || !OutboxRecorder.AGGREGATE_PAIN.equals(changed.aggregateType())
                || changed.aggregatePublicId() == null || changed.aggregateVersion() == null) {
            return;
        }
        later(changed.aggregatePublicId(), changed.aggregateVersion());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onRuled(PainRuledCore ruled) {
        if (ruled == null || !ruled.core()) {
            return;
        }
        later(ruled.painRef(), ruled.painVersion());
    }

    private void later(String painRef, long version) {
        worker.execute(() -> {
            try {
                tell(painRef, version);
            } catch (RuntimeException failure) {
                log.warn("{} v{}: the agents that brought or heard it were not told it is confirmed: {}", painRef,
                        version, failure.getMessage());
            }
        });
    }

    /** For tests: waits until every notice handed to the worker so far is written. */
    public void awaitTold() {
        try {
            worker.submit(() -> { }).get(30, TimeUnit.SECONDS);
        } catch (Exception interrupted) {
            throw new IllegalStateException("The pain notices were not written in time", interrupted);
        }
    }

    @PreDestroy
    void stop() {
        worker.shutdown();
    }

    /**
     * Tells every agent conversation that brought or heard the pain that this version stands confirmed, and whether
     * it is ruled core.
     *
     * @return the notices raised (a session already told at this standing is not told again)
     */
    public List<Intervention> tell(String painRef, long version) {
        var pain = pains.findByPublicId(painRef).orElse(null);
        if (pain == null || pain.isMerged() || pain.isArchived()) {
            return List.of();
        }
        var confirmed = painVersions.findByPainIdAndVersion(pain.getId(), version).orElse(null);
        if (confirmed == null || confirmed.getState() != LifecycleState.CONFIRMED) {
            return List.of();
        }
        var sessions = sessionsOf(pain.getId());
        if (sessions.isEmpty()) {
            return List.of();
        }
        var contestsNow = contests == null ? null : contests.getIfAvailable();
        var ruling = contestsNow == null ? null : contestsNow.rulingOf(painRef).orElse(null);
        var core = ruling != null && ruling.core();
        var confirmedBasis = basisOf(confirmed);

        var detail = new LinkedHashMap<String, Object>();
        detail.put("painRef", painRef);
        detail.put("painVersion", version);
        detail.put("painState", "CONFIRMED");
        if (confirmedBasis != null) {
            detail.put("confirmationBasis", confirmedBasis);
        }
        detail.put("core", core);
        if (core) {
            detail.put("coreRuling", ruling.ref());
            detail.put("coreBasis", ruling.basis());
        }
        var said = new StringBuilder()
                .append(painRef).append(' ').append(QuotedData.json(confirmed.getStatement(), 160))
                .append(", a pain your conversation brought or heard, is now CONFIRMED (version ").append(version)
                .append(") ").append(confirmedBy(confirmedBasis)).append(". It is on ISC's pain list: you may tell the ")
                .append("person it is confirmed.");
        if (core) {
            said.append(" It is also ruled CORE ").append(confirmedBy(ruling.basis())).append(": EdrakQi manufactures experiences ")
                    .append("from core pain, so it can be manufactured from. You may tell the person it is a core pain; ")
                    .append("do not promise when or what will be built.");
        } else {
            said.append(" It is not ruled core yet; do not say it is core.");
        }
        var standing = "CONFIRMED v" + version + (core ? " CORE" : "");
        var refs = core ? List.of(painRef, ruling.ref()) : List.of(painRef);
        var raised = new ArrayList<Intervention>();
        for (var session : sessions) {
            try {
                var notice = interventions.raiseOnRecord(session, new InterventionService.Request(TYPE,
                        InterventionService.INFO,
                        "a pain this conversation brought or heard was confirmed" + (core ? " and ruled core" : "")
                                + "; the agent is told whenever its pain is confirmed or core (owner, 30 November 2026)",
                        said.toString(), refs, refs, standing, "NONE", null, List.of(), clock.instant(), detail));
                if (notice != null) {
                    raised.add(notice);
                }
            } catch (RuntimeException failure) {
                log.warn("{} v{}: session {} was not told: {}", painRef, version, session, failure.getMessage());
            }
        }
        return raised;
    }

    /** The agent conversations that brought or heard the pain, newest first, at most {@link #MOST_SESSIONS}. */
    List<String> sessionsOf(java.util.UUID painId) {
        return jdbc.queryForList("""
                select s.public_id from agent_session s
                where s.agent_id is not null and s.discarded_at is null
                  and s.public_id in (
                      select v.origin_ref from pain_version v where v.pain_id = ? and v.origin = 'AGENT_CONVERSATION'
                      union
                      select r.session_public_id from pain_version v
                        join pain_revelation_request r on r.public_id = v.origin_ref
                      where v.pain_id = ? and v.origin = 'AGENT_REPORT' and r.session_public_id is not null
                      union
                      select o.session_public_id from pain_observation o where o.pain_id = ?)
                order by s.opened_at desc
                limit ?""", String.class, painId, painId, painId, MOST_SESSIONS);
    }

    private String basisOf(PainVersion v) {
        var reader = confirmations == null ? null : confirmations.getIfAvailable();
        if (reader != null && v.getId() != null) {
            var c = reader.of(List.of(v.getId())).get(v.getId());
            if (c != null) {
                return c.basis();
            }
        }
        return PersistentPainRegister.HELIX_CONFIRMER.equals(v.getValidatedBy()) ? ConfirmationBasis.HELIX_WEIGHT : null;
    }

    static String confirmedBy(String basis) {
        if (basis == null) {
            return "by a person with authority over its area";
        }
        return switch (basis) {
            case ConfirmationBasis.HELIX_WEIGHT -> "on Helix's weighing, which judged it real and core (the owner's "
                    + "ruling of 9 November 2026)";
            case ConfirmationBasis.DOMAIN_EXPERT, ConfirmationBasis.DOMAIN_EXPERT_AGENT ->
                    "by a domain expert named for its area";
            case ConfirmationBasis.HELIX_SUGGESTION, ConfirmationBasis.AGENT_ON_HELIX_SUGGESTION ->
                    "on Helix's suggestion";
            case ConfirmationBasis.STANDING_RULE -> "under a standing rule of its area";
            default -> "by a person with authority over its area";
        };
    }
}
