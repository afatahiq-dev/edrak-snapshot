package com.isc.edrak.outbox;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.UUID;

/**
 * Applies one outbox event to the projections (specification section 18).
 *
 * <p>A separate bean from the runner deliberately. {@code REQUIRES_NEW} is
 * applied by a proxy, and a proxy does not intercept a call an object makes to
 * itself — putting this method on the runner would have silently given every
 * event the runner's transaction, so one failing projection would roll back
 * every event already applied in that pass. The guarantee this class exists to
 * provide would have been quietly absent.
 */
@Service
public class OutboxEventHandler {

    private static final Logger log = LoggerFactory.getLogger(OutboxEventHandler.class);

    static final String SYSTEM_ACTOR = "edrakqi";
    public static final String ACTION_PARKED = "OUTBOX_EVENT_PARKED";
    public static final String OBJECT_OUTBOX_EVENT = "OUTBOX_EVENT";

    private final OutboxEventRepository outboxRepository;
    private final ProjectionApplier projectionApplier;
    private final org.springframework.context.ApplicationEventPublisher publisher;
    private final Clock clock;
    private final OutboxRetryProperties retry;
    private final com.isc.edrak.governance.AuditService auditService;

    public OutboxEventHandler(OutboxEventRepository outboxRepository,
                              ProjectionApplier projectionApplier,
                              org.springframework.context.ApplicationEventPublisher publisher,
                              Clock clock,
                              OutboxRetryProperties retry,
                              com.isc.edrak.governance.AuditService auditService) {
        this.outboxRepository = outboxRepository;
        this.projectionApplier = projectionApplier;
        this.publisher = publisher;
        this.clock = clock;
        this.retry = retry;
        this.auditService = auditService;
    }

    /**
     * @return whether the event was published; false means it stays pending for
     *         the next pass
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean handle(UUID eventId) {
        var event = outboxRepository.findById(eventId).orElse(null);
        if (event == null || event.getPublishedAt() != null || event.getParkedAt() != null) {
            return false;
        }
        try {
            if (event.getEventType().affectsProjections()) {
                // In its own transaction, so that a projection failure leaves
                // this one clean enough to record why (see ProjectionApplier).
                projectionApplier.apply(event.getAggregateType(), event.getAggregateId());
            }
            event.markPublished(clock.instant());
            // Every published change is also what live sessions learn about
            // (ARP-001 §8.2); the listener fires only once this commits.
            publisher.publishEvent(new com.isc.edrak.session.context.CanonicalChanged(event.getEventType(),
                    event.getAggregateType(), event.getAggregateId(), event.getAggregatePublicId(),
                    event.getAggregateVersion(), originSessionOf(event)));
            return true;
        } catch (RuntimeException exception) {
            // The index falls behind; canonical truth is untouched (section 19).
            var parked = event.markFailed(exception.getMessage(), clock.instant(), retry);
            if (parked) {
                // Set aside, not forgotten: still unpublished and still lag, and
                // on the record so a validator sees what to put back.
                log.error("Parked event {} for {} after {} failed attempts; last error: {}",
                        event.getEventType(), event.getAggregatePublicId(), event.getAttempts(),
                        exception.getMessage());
                auditService.recordFailed(com.isc.edrak.security.CallerIdentity.system(SYSTEM_ACTOR),
                        ACTION_PARKED, OBJECT_OUTBOX_EVENT, event.getId(), event.getAggregatePublicId(),
                        event.getAggregateVersion(),
                        java.util.Map.of("eventType", event.getEventType().name(),
                                "aggregateType", event.getAggregateType(),
                                "attempts", event.getAttempts(),
                                "lastError", String.valueOf(exception.getMessage())));
            } else {
                log.warn("Could not project event {} for {} (attempt {}, next at {}): {}",
                        event.getEventType(), event.getAggregatePublicId(), event.getAttempts(),
                        event.getNextAttemptAt(), exception.getMessage());
            }
            return false;
        }
    }

    /**
     * The session the act was performed in, as the recorder stamped it
     * (ruling R-C, 2026-10-01). Null when the act belonged to no conversation.
     */
    private static String originSessionOf(OutboxEvent event) {
        var payload = event.getPayload();
        if (payload == null) {
            return null;
        }
        var origin = payload.get(OutboxRecorder.ORIGIN_SESSION);
        return origin == null ? null : String.valueOf(origin);
    }
}
