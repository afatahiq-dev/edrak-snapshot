package com.isc.edrak.helixfeedback;

import com.isc.edrak.outbox.EventType;
import com.isc.edrak.outbox.OutboxEventRecorded;
import com.isc.edrak.outbox.OutboxRecorder;
import com.isc.edrak.suggestion.HelixSuggestionOutcomeRecorded;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * What the feedback queue hears, and nothing else:
 *
 * <ul>
 *   <li>a pain, an experience or a transaction pattern confirmed: the outbox event the confirming transaction
 *       wrote, once that transaction committed (as automatic enrichment hears it), so a confirmation that rolled
 *       back is never queued;</li>
 *   <li>an outcome on a Helix suggestion: {@link HelixSuggestionOutcomeRecorded}, which the register publishes after
 *       its own commit, so it is heard as it arrives.</li>
 * </ul>
 *
 * <p>A failure to queue is said, never thrown: the confirmation is the person's either way.
 */
@Component
public class HelixFeedbackListeners {

    private static final Logger log = LoggerFactory.getLogger(HelixFeedbackListeners.class);

    private final HelixFeedbackQueue queue;

    public HelixFeedbackListeners(HelixFeedbackQueue queue) {
        this.queue = queue;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onRecorded(OutboxEventRecorded changed) {
        if (changed.aggregateId() == null || changed.aggregateVersion() == null) {
            return;
        }
        try {
            if (changed.eventType() == EventType.PAIN_CONFIRMED
                    && OutboxRecorder.AGGREGATE_PAIN.equals(changed.aggregateType())) {
                queue.confirmedPain(changed.aggregateId(), changed.aggregateVersion());
            } else if (changed.eventType() == EventType.EXPERIENCE_CONFIRMED
                    && OutboxRecorder.AGGREGATE_EXPERIENCE.equals(changed.aggregateType())) {
                queue.confirmedExperience(changed.aggregateId(), changed.aggregateVersion());
            } else if (changed.eventType() == EventType.TRANSACTION_PATTERN_CONFIRMED
                    && OutboxRecorder.AGGREGATE_TRANSACTION_PATTERN.equals(changed.aggregateType())) {
                queue.confirmedTransactionPattern(changed.aggregateId(), changed.aggregateVersion());
            }
        } catch (RuntimeException failure) {
            log.warn("{} {} v{} was not queued for Helix: {}", changed.eventType(), changed.aggregatePublicId(),
                    changed.aggregateVersion(), failure.getMessage());
        }
    }

    /** A person confirmed whether a live build relieved a pain (ADR-089), heard after that commit. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOutcomeConfirmed(com.isc.edrak.review.BuildOutcomeService.Confirmed confirmed) {
        try {
            queue.experienceOutcome(confirmed.ref());
        } catch (RuntimeException failure) {
            log.warn("The confirmed outcome {} was not queued for Helix: {}", confirmed.ref(), failure.getMessage());
        }
    }

    /** After the register's commit, so the counts read are the committed ones; it may publish with no transaction open. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onOutcome(HelixSuggestionOutcomeRecorded recorded) {
        try {
            queue.suggestionOutcome(recorded);
        } catch (RuntimeException failure) {
            log.warn("The outcome on {} was not queued for Helix: {}", recorded.ref(), failure.getMessage());
        }
    }
}
