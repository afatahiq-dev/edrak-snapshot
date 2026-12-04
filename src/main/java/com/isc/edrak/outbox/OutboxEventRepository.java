package com.isc.edrak.outbox;

import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OutboxEventRepository extends JpaRepository<OutboxEvent, UUID> {

    /** The unpublished tail, oldest first, so projections apply in order. */
    List<OutboxEvent> findByPublishedAtIsNullOrderBySequenceNoAsc(Limit limit);

    /**
     * What the scheduled drain should try now, oldest first: unpublished, not
     * parked, and not waiting out the backoff of an earlier failure. Waiting and
     * parked events no longer hold the head of the window, so a run of failures
     * cannot stop the events behind them.
     */
    @Query("select e from OutboxEvent e where e.publishedAt is null and e.parkedAt is null "
            + "and (e.nextAttemptAt is null or e.nextAttemptAt <= :now) order by e.sequenceNo asc")
    List<OutboxEvent> findReady(@Param("now") Instant now, Pageable page);

    /**
     * The next pending events after a sequence number — a cursor, so a drain
     * can page past an event that is not making progress.
     *
     * <p>{@link #findByPublishedAtIsNullOrderBySequenceNoAsc} always returns
     * the oldest window, which is right for a retrying scheduler and wrong for
     * anything that wants to reach the end of the queue: a permanently failing
     * event sits at the head and every pass re-reads the same batch, so the
     * tail is never touched. The suite creates exactly that on purpose
     * (a projector stubbed to throw), and once such rows fill a batch the
     * projection stops moving entirely.
     */
    List<OutboxEvent> findByPublishedAtIsNullAndParkedAtIsNullAndSequenceNoGreaterThanOrderBySequenceNoAsc(
            long sequenceNo, Limit limit);

    long countByPublishedAtIsNull();

    long countByPublishedAtIsNullAndParkedAtIsNotNull();

    /** Events set aside after too many failures, oldest first. */
    List<OutboxEvent> findByPublishedAtIsNullAndParkedAtIsNotNullOrderBySequenceNoAsc(Limit limit);

    /**
     * Puts every parked event back in the queue with a fresh count of attempts.
     * The last error is kept, so what went wrong stays readable until the
     * event succeeds.
     */
    @Modifying
    @Query("update OutboxEvent e set e.parkedAt = null, e.nextAttemptAt = null, e.attempts = 0 "
            + "where e.publishedAt is null and e.parkedAt is not null")
    int unparkAll();

    /**
     * Age of the oldest unpublished event: projection lag as section 25
     * defines it, exposed as a metric with a p95 target of 10 seconds.
     */
    @Query("select min(e.occurredAt) from OutboxEvent e where e.publishedAt is null")
    Optional<Instant> oldestPendingOccurredAt();

    /**
     * The events emitted for one aggregate, of one kind (ADR-028).
     *
     * <p>{@code aggregate_id} spans every aggregate Edrak emits for, and
     * {@code aggregate_type} is what says which. Reading the id alone returns
     * another aggregate's event stream in id order, which is a plausible-looking
     * stream of the wrong thing.
     */
    List<OutboxEvent> findByAggregateIdAndAggregateTypeOrderBySequenceNoAsc(
            UUID aggregateId, String aggregateType);
}
