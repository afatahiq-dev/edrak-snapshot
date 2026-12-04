package com.isc.edrak.pain;

import com.isc.edrak.enrichment.PainWeighed;
import com.isc.edrak.governance.DecisionTaken;
import com.isc.edrak.governance.ValidationDecision;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Helix's weighing contradicts a confirmed pain: the contest is opened on the record (ADR-090 amendment 2; ADR-095
 * §3, "Helix contradicts an expert: the expert decides and must answer the contradiction").
 *
 * <p>Heard after two commits: a weighing recorded ({@link PainWeighed}), for a pain already confirmed; and a pain
 * confirmed ({@link DecisionTaken}), for a pain Helix weighed while it was proposed. Each opens through
 * {@link PainContests#openFromHelix}, which is idempotent and opens nothing unless the pain stands CONFIRMED and
 * Helix's latest weighing says it is not real or not core. In a transaction of its own: failing to open a contest never
 * undoes the weighing or the confirmation.
 *
 * <p>ADR-103 part A (audit A-1; goal §5.2): only while {@code edrak.pain.contest-from-helix-weight} is on, default off.
 * Off, {@link PainContests#openFromHelix} opens nothing and Helix's view stays on the pain as advice.
 */
@Component
public class HelixContests {

    private static final Logger log = LoggerFactory.getLogger(HelixContests.class);

    private final PainContests contests;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public HelixContests(PainContests contests, JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        this.contests = contests;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(transactions);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onWeighed(PainWeighed weighed) {
        open(weighed.painRef(), weighed.request());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onDecision(DecisionTaken decision) {
        if (decision.decision() != ValidationDecision.APPROVE
                || !PainRegister.OBJECT_PAIN_VERSION.equals(decision.objectType()) || decision.objectId() == null) {
            return;
        }
        try {
            tx.executeWithoutResult(status -> jdbc.queryForList("select p.public_id from pain_version v "
                            + "join pain p on p.id = v.pain_id where v.id = ?", String.class, decision.objectId())
                    .forEach(contests::openFromHelix));
        } catch (RuntimeException failure) {
            log.warn("Helix's contest was not opened after the confirmation of {}: {}", decision.objectId(),
                    failure.getMessage());
        }
    }

    private void open(String painRef, String after) {
        if (painRef == null) {
            return;
        }
        try {
            tx.executeWithoutResult(status -> contests.openFromHelix(painRef));
        } catch (RuntimeException failure) {
            log.warn("{}: Helix's contest was not opened after {}: {}", painRef, after, failure.getMessage());
        }
    }
}
