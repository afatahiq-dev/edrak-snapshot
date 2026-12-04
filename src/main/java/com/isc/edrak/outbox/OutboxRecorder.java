package com.isc.edrak.outbox;

import com.isc.edrak.observability.CorrelationId;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.Map;
import java.util.UUID;

/**
 * Appends events to the outbox (specification section 18).
 *
 * <p>{@code Propagation.MANDATORY} is the whole point: an event may only be
 * written inside the caller's transaction, alongside the canonical change it
 * describes. If the canonical write rolls back, so does its event; if it
 * commits, the event is already committed with it. There is no window in which
 * one exists without the other.
 */
@Service
public class OutboxRecorder {

    public static final String AGGREGATE_KNOWLEDGE = "KNOWLEDGE";
    public static final String AGGREGATE_SOURCE = "SOURCE_ARTIFACT";
    public static final String AGGREGATE_INGESTION = "INGESTION_JOB";
    public static final String AGGREGATE_PROJECTION = "PROJECTION";
    public static final String AGGREGATE_CAPABILITY = "CAPABILITY";
    public static final String AGGREGATE_RELATIONSHIP = "RELATIONSHIP";
    public static final String AGGREGATE_EXPERIENCE = "EXPERIENCE";
    public static final String AGGREGATE_PATTERN = "EXPERIENCE_PATTERN";
    public static final String AGGREGATE_PERSONA = "PERSONA";
    public static final String AGGREGATE_OUTCOME = "OUTCOME_DEFINITION";
    public static final String AGGREGATE_PRINCIPLE = "CONSTITUTION_PRINCIPLE";
    public static final String AGGREGATE_DECISION = "DECISION";
    public static final String AGGREGATE_ASSEMBLY = "ASSEMBLY";
    public static final String AGGREGATE_EPISODE = "EPISODE";
    public static final String AGGREGATE_LEARNING = "LEARNING";
    public static final String AGGREGATE_PAIN = "PAIN";
    public static final String AGGREGATE_PAIN_RELATIONSHIP = "PAIN_RELATIONSHIP";
    public static final String AGGREGATE_COMPONENT = "COMPONENT";
    public static final String AGGREGATE_OPPORTUNITY = "OPPORTUNITY";
    public static final String AGGREGATE_TRANSACTION_PATTERN = "TRANSACTION_PATTERN";
    public static final String AGGREGATE_SERVICE = "SERVICE";
    public static final String AGGREGATE_SOLUTION = "SOLUTION";
    /** A standing rule (ADR-075): its life is on the outbox like every governed record's, and projects nothing. */
    public static final String AGGREGATE_STANDING_RULE = "STANDING_RULE";

    private final OutboxEventRepository repository;
    private final Clock clock;
    private final org.springframework.context.ApplicationEventPublisher publisher;

    public OutboxRecorder(OutboxEventRepository repository, Clock clock,
                          org.springframework.context.ApplicationEventPublisher publisher) {
        this.repository = repository;
        this.clock = clock;
        this.publisher = publisher;
    }

    /**
     * The payload key carrying the session a governed act was performed in
     * (ruling R-C, 2026-10-01). Written here rather than passed by every
     * caller: this is the one place every governed change goes through, and
     * the event must carry the origin across the commit boundary — the
     * ambient holder is a thread-local, and the routes that read it run later,
     * after the outbox publishes, on another thread.
     */
    public static final String ORIGIN_SESSION = "originSession";

    @Transactional(propagation = Propagation.MANDATORY)
    public OutboxEvent record(EventType eventType, String aggregateType, UUID aggregateId,
                              String aggregatePublicId, Long aggregateVersion,
                              Map<String, Object> payload) {
        var saved = repository.save(new OutboxEvent(
                eventType, aggregateType, aggregateId, aggregatePublicId, aggregateVersion,
                withOrigin(payload), CorrelationId.current(), clock.instant()));
        // Heard after this transaction commits, by listeners that act on the
        // canonical fact rather than on its projection (OutboxEventRecorded).
        var origin = com.isc.edrak.session.OriginSession.current();
        publisher.publishEvent(new OutboxEventRecorded(eventType, aggregateType, aggregateId,
                aggregatePublicId, aggregateVersion, origin == null || origin.isBlank() ? null : origin));
        return saved;
    }

    /**
     * Adds the origin session to an event's payload when one is bound, and
     * leaves the payload untouched when none is. An absent key means "this act
     * was not performed in any conversation we can name", which is a different
     * statement from naming the wrong one.
     */
    private static Map<String, Object> withOrigin(Map<String, Object> payload) {
        var origin = com.isc.edrak.session.OriginSession.current();
        if (origin == null || origin.isBlank()) {
            return payload;
        }
        var merged = new java.util.LinkedHashMap<String, Object>();
        if (payload != null) {
            merged.putAll(payload);
        }
        merged.put(ORIGIN_SESSION, origin);
        return merged;
    }

    /**
     * Used by the rebuild command, which has no canonical write to attach to
     * and therefore opens its own transaction.
     */
    @Transactional
    public OutboxEvent recordStandalone(EventType eventType, String aggregateType,
                                        UUID aggregateId, Map<String, Object> payload) {
        return repository.save(new OutboxEvent(
                eventType, aggregateType, aggregateId, null, null,
                payload, CorrelationId.current(), clock.instant()));
    }
}
