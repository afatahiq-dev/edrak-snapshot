package com.isc.edrak.outbox;

import java.util.UUID;

/**
 * An event was written to the outbox inside a canonical change's transaction.
 *
 * <p>Published in that transaction, so a listener bound to
 * {@code AFTER_COMMIT} hears it exactly when the change is committed — and
 * never if it rolls back. Unlike {@code CanonicalChanged}, which the outbox
 * handler publishes only once the projections have been applied, this does
 * not wait on the semantic index: a listener that acts on the canonical fact
 * (automatic enrichment, ADR-053 amendment 1) is not stopped by Qdrant being
 * down, nor by an event that is parked.
 *
 * <p>{@code originSession}: the conversation the act was performed in, as the event's payload names it
 * ({@link OutboxRecorder#ORIGIN_SESSION}); null when none was bound (ADR-097: a business agent's first proposal is
 * where an unattributed session is recorded).
 */
public record OutboxEventRecorded(EventType eventType, String aggregateType, UUID aggregateId,
                                  String aggregatePublicId, Long aggregateVersion, String originSession) {

    public OutboxEventRecorded(EventType eventType, String aggregateType, UUID aggregateId,
                               String aggregatePublicId, Long aggregateVersion) {
        this(eventType, aggregateType, aggregateId, aggregatePublicId, aggregateVersion, null);
    }
}
