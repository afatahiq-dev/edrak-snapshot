package com.isc.edrak.pain;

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
 * A contest follows its version (ADR-103 part A; audit B-11): when a person confirms a pain version, every standing
 * contest of an older version of that pain is closed as SUPERSEDED ({@link PainContests#closeSuperseded}). Heard
 * after the confirmation commits, in a transaction of its own: failing to close a contest never undoes the
 * confirmation, and the next confirmation closes it.
 */
@Component
public class SupersededContests {

    private static final Logger log = LoggerFactory.getLogger(SupersededContests.class);

    private final PainContests contests;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public SupersededContests(PainContests contests, JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        this.contests = contests;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(transactions);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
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
                    .forEach(contests::closeSuperseded));
        } catch (RuntimeException failure) {
            log.warn("The contests superseded by the confirmation of {} were not closed: {}", decision.objectId(),
                    failure.getMessage());
        }
    }
}
