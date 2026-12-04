package com.isc.edrak.outbox;

import com.isc.edrak.governance.AuditService;
import com.isc.edrak.governance.NotAuthorizedException;
import com.isc.edrak.security.CallerIdentity;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The events EdrakQi stopped retrying, and putting them back.
 *
 * <p>A parked event is a projection that failed {@code max-attempts} times in
 * a row. The usual causes are a store that was down longer than the backoff
 * covers, or a projector that cannot handle one particular object. Both need a
 * person: the first to say the store is back, the second to fix the code.
 * Retrying puts every parked event back in the queue with its attempts reset;
 * the scheduled drain picks them up on its next pass.
 */
@Service
public class ParkedOutboxService {

    static final String ACTION_RETRIED = "OUTBOX_PARKED_RETRIED";
    private static final int LIST_LIMIT = 200;

    private final OutboxEventRepository repository;
    private final AuditService auditService;

    public ParkedOutboxService(OutboxEventRepository repository, AuditService auditService) {
        this.repository = repository;
        this.auditService = auditService;
    }

    @Transactional(readOnly = true)
    public List<ParkedEvent> list(CallerIdentity caller) {
        requireOperator(caller, "list");
        return repository.findByPublishedAtIsNullAndParkedAtIsNotNullOrderBySequenceNoAsc(Limit.of(LIST_LIMIT))
                .stream()
                .map(e -> new ParkedEvent(e.getId(), e.getEventType().name(), e.getAggregateType(),
                        e.getAggregatePublicId(), e.getAggregateVersion(), e.getAttempts(), e.getLastError(),
                        e.getOccurredAt(), e.getParkedAt()))
                .toList();
    }

    /** @return how many events were put back in the queue */
    @Transactional
    public int retryAll(CallerIdentity caller) {
        requireOperator(caller, "retry");
        var count = repository.unparkAll();
        auditService.recordAllowed(caller, ACTION_RETRIED, OutboxEventHandler.OBJECT_OUTBOX_EVENT,
                null, null, null, Map.of("events", count));
        return count;
    }

    private void requireOperator(CallerIdentity caller, String what) {
        if (caller.isAgent() || !caller.hasScope(CallerIdentity.SCOPE_VALIDATE)) {
            auditService.recordDenied(caller, ACTION_RETRIED, OutboxEventHandler.OBJECT_OUTBOX_EVENT,
                    null, null, null, Map.of("reason", what + " parked events requires validation authority"));
            throw new NotAuthorizedException(
                    "Parked projection events are handled by a human identity holding the edrak.validate scope.");
        }
    }

    public record ParkedEvent(UUID id, String eventType, String aggregateType, String aggregatePublicId,
                              Long aggregateVersion, int attempts, String lastError,
                              Instant occurredAt, Instant parkedAt) {
    }
}
