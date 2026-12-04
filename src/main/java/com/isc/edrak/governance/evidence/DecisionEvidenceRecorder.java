package com.isc.edrak.governance.evidence;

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
import tools.jackson.databind.ObjectMapper;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.UUID;

/**
 * Records each confirm and reject with its evidence (ADR-095 §2, Phase 1; ADR-004 amendment 2).
 *
 * <p>Heard after the deciding transaction commits and written in a transaction of its own, so it can never undo or
 * refuse the decision: a failure to record is said in the log and the decision stands. Every governed object's
 * decision passes through {@code validation_record}, so this hears them all — knowledge one by one and in a batch,
 * experiences, pains, transaction patterns, services, solutions, personas, decisions, principles and the rest —
 * without any of them having to ask.
 *
 * <p>Whether the contradictions were answered is recorded, not enforced: a reason given in the face of contradicting
 * evidence is taken as its answer, and its absence is counted. Nothing reads this to allow or refuse anything.
 */
@Component
public class DecisionEvidenceRecorder {

    private static final Logger log = LoggerFactory.getLogger(DecisionEvidenceRecorder.class);

    private final DecisionEvidenceGatherer gatherer;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Clock clock;
    private final TransactionTemplate tx;

    public DecisionEvidenceRecorder(DecisionEvidenceGatherer gatherer, JdbcTemplate jdbc, ObjectMapper json,
                                    Clock clock, PlatformTransactionManager transactions) {
        this.gatherer = gatherer;
        this.jdbc = jdbc;
        this.json = json;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactions);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onDecision(DecisionTaken decision) {
        try {
            tx.executeWithoutResult(status -> record(decision));
        } catch (RuntimeException failed) {
            log.warn("The evidence of the {} of {} {} (validation record {}) was not recorded; the decision stands: {}",
                    decision.decision(), decision.objectType(), decision.objectId(), decision.validationRecordId(),
                    failed.toString());
        }
    }

    private void record(DecisionTaken d) {
        var gathered = gatherer.gather(d);
        jdbc.update("""
                        insert into decision_evidence (id, validation_record_id, object_type, object_id, object_public_id,
                            object_version, action, decided_by, actor_type, under_rule_ref, reasoning,
                            supporting_evidence, contradicting_evidence, confidence, confidence_source,
                            contradictions_answered, decided_at, recorded_at, correlation_id)
                        values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?, ?, ?, ?)
                        on conflict (validation_record_id) do nothing""",
                UUID.randomUUID(), d.validationRecordId(), d.objectType(), d.objectId(), gathered.objectPublicId(),
                gathered.objectVersion(), action(d.decision()), d.decidedBy(), gathered.actorType(), d.underRuleRef(),
                d.reason(), json.writeValueAsString(gathered.supporting()),
                json.writeValueAsString(gathered.contradicting()), gathered.confidence(), gathered.confidenceSource(),
                answered(!gathered.contradicting().isEmpty(), d.reason()), Timestamp.from(d.decidedAt()),
                Timestamp.from(clock.instant()), d.correlationId());
    }

    static String action(ValidationDecision decision) {
        return decision == ValidationDecision.APPROVE ? "CONFIRMED" : "REJECTED";
    }

    /** Null when nothing contradicted the decision; otherwise whether the decider gave a reason. */
    static Boolean answered(boolean contradicted, String reasoning) {
        if (!contradicted) {
            return null;
        }
        return reasoning != null && !reasoning.isBlank();
    }
}
