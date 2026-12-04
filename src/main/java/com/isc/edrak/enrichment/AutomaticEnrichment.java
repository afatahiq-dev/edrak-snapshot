package com.isc.edrak.enrichment;

import com.isc.edrak.outbox.EventType;
import com.isc.edrak.outbox.OutboxRecorder;
import com.isc.edrak.outbox.OutboxEventRecorded;
import com.isc.edrak.pain.PainNotOnList;
import com.isc.edrak.session.delivery.TurnsRecorded;
import com.isc.edrak.session.topic.ConversationTopicShifted;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * EdrakQi asks Helix on its own after an experience is proposed or confirmed
 * (ADR-053 amendment 1), and after a pain is brought that is not on the pain
 * list (amendment 2) — strictly after the fact, and at no one's expense.
 *
 * <p>The hook is the outbox event the proposing or confirming transaction
 * wrote, heard only once that transaction has committed — so nothing here runs
 * inside anyone's write. It is deliberately not the outbox's <em>published</em>
 * change: that waits on the semantic projection, so Qdrant being down, or an
 * event being parked, would silently stop enrichment of a fact that is already
 * canonical. And it only {@code tell}s: whether to ask (the version is not an external agent's,
 * it was not asked about before, it is under the ceiling, the hour's
 * allowance is not spent) is decided by the actors, on their own threads.
 *
 * <p>A pain not on the list is heard the same way: {@link PainNotOnList},
 * published inside the proposing transaction, heard after it commits, so a
 * proposal that rolled back is never weighed. The weighing has an hourly
 * allowance of its own ({@code painWeightPerHour}), so pains filed in bulk
 * cannot spend what conversations and proposals need.
 *
 * <p>And while a conversation goes on (ADR-053 amendment 3; the owner, 20
 * October 2026: Helix "should be always there in the background"): turns
 * recorded, heard after the sync commits, tell the actors to look at the
 * conversation — at most once per {@code backgroundEvery} for each — and they
 * decide what to ask about the experience in focus and its missing facets, or
 * about the conversation's area and purpose when nothing is in focus. The
 * turns themselves are not read here, and never sent.
 *
 * <p>Never for a test run (ADR-082; the manufacturing audit of 25 October
 * 2026): 725 automatic asks were refused "limit reached" while Nawaar's
 * integration tests spent the hour's allowance on synthetic pains.
 */
@Component
public class AutomaticEnrichment {

    /** ADR-106 stage 1: an agent whose conversation EdrakQi does not read. Null in a unit test: every one is read. */
    private com.isc.edrak.session.ConversationReading reading;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setReading(com.isc.edrak.session.ConversationReading reading) {
        this.reading = reading;
    }

    private final EnrichmentDispatcher dispatcher;
    private final EnrichmentProperties properties;
    private final java.time.Clock clock;
    /** When each conversation was last told to the actors; forgotten an hour after. */
    private final java.util.Map<String, java.time.Instant> looked = new java.util.concurrent.ConcurrentHashMap<>();

    /** Whether a session is a test run; asked only once a tell is due. */
    private final java.util.function.Predicate<String> testRun;

    @org.springframework.beans.factory.annotation.Autowired
    public AutomaticEnrichment(EnrichmentDispatcher dispatcher, EnrichmentProperties properties,
                               java.time.Clock clock, org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this(dispatcher, properties, clock, session -> Boolean.TRUE.equals(jdbc.queryForObject(
                "select exists (select 1 from agent_session where public_id = ? and test_run_at is not null)",
                Boolean.class, session)));
    }

    public AutomaticEnrichment(EnrichmentDispatcher dispatcher, EnrichmentProperties properties,
                               java.time.Clock clock) {
        this(dispatcher, properties, clock, session -> false);
    }

    AutomaticEnrichment(EnrichmentDispatcher dispatcher, EnrichmentProperties properties, java.time.Clock clock,
                        java.util.function.Predicate<String> testRun) {
        this.dispatcher = dispatcher;
        this.properties = properties;
        this.clock = clock;
        this.testRun = testRun;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onRecorded(OutboxEventRecorded changed) {
        if (changed.eventType() == EventType.PAIN_CONFIRMED) {
            // ADR-090: every confirmed pain is weighed, with what the world says of it and what was built to solve it.
            // Whether an expert's pain may go is decided by the actors (EOC-001 art. 11, as amended).
            if (OutboxRecorder.AGGREGATE_PAIN.equals(changed.aggregateType()) && changed.aggregatePublicId() != null
                    && changed.aggregateVersion() != null) {
                dispatcher.painWeight(changed.aggregatePublicId(), changed.aggregateVersion(), WeighBasis.CONFIRMED);
            }
            return;
        }
        if (changed.eventType() != EventType.EXPERIENCE_PROPOSED && changed.eventType() != EventType.EXPERIENCE_CONFIRMED) {
            return;
        }
        if (!OutboxRecorder.AGGREGATE_EXPERIENCE.equals(changed.aggregateType()) || changed.aggregateId() == null
                || changed.aggregateVersion() == null) {
            return;
        }
        dispatcher.automatic(changed.aggregateId(), changed.aggregateVersion());
    }

    /** A pain brought that is not on the list: ask Helix to weigh it (PAIN_WEIGHT), if automatic mode is on. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onPainNotOnList(PainNotOnList brought) {
        if (brought.painRef() == null || brought.sessionRef() != null && testRun.test(brought.sessionRef())) {
            return;
        }
        dispatcher.painWeight(brought.painRef(), brought.version());
    }

    /**
     * A pending pain was reworded on the person's words (23 November 2026): the new wording is weighed, as REVISED,
     * once that has committed. Whether it may go (an expert's pain, the ceiling, the allowance) is decided by the actors.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onPainReworded(com.isc.edrak.pain.PainReworded reworded) {
        if (reworded.painRef() == null || reworded.sessionRef() != null && testRun.test(reworded.sessionRef())) {
            return;
        }
        dispatcher.painWeight(reworded.painRef(), reworded.version(), WeighBasis.REVISED);
    }

    /** A pain was weighed (ADR-090): the confirmed pains competing with it may now be ranked against each other. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onPainWeighed(PainWeighed weighed) {
        if (weighed.painRef() != null) {
            dispatcher.rankPains(weighed.painRef());
        }
    }

    /**
     * Turns were recorded in a conversation and that is committed: the actors look at it, unless they did within
     * {@code backgroundEvery}. Only a tell; nothing is read or written on the sync's thread.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onTurns(TurnsRecorded recorded) {
        if (recorded.sessionPublicId() == null || !dispatcher.backgroundOn()
                || com.isc.edrak.session.ConversationReading.off(reading, recorded.sessionPublicId())) {
            return;
        }
        var now = clock.instant();
        var every = properties.backgroundEvery();
        if (looked.size() > 10_000) {
            looked.values().removeIf(at -> at.plus(java.time.Duration.ofHours(1)).isBefore(now));
        }
        var told = new boolean[1];
        looked.compute(recorded.sessionPublicId(), (k, last) -> {
            if (last != null && last.plus(every).isAfter(now)) {
                return last;
            }
            told[0] = true;
            return now;
        });
        if (told[0] && !testRun.test(recorded.sessionPublicId())) {
            dispatcher.background(recorded.sessionPublicId());
        }
    }

    /**
     * The conversation moved to another topic (ADR-079 part 4): the actors look at it now, whenever they last did, so
     * what it asks is decided on the new topic, not on what the look before the shift read. The turns that follow are
     * looked at as ever, and the first look after the person's {@code backgroundTopicTurns}th turn on it asks.
     * Published after the shift has committed, outside any transaction, so a plain listener. Only a tell.
     */
    @EventListener
    public void onTopicShifted(ConversationTopicShifted shifted) {
        if (shifted.sessionPublicId() == null || !dispatcher.backgroundOn() || testRun.test(shifted.sessionPublicId())) {
            return;
        }
        // Not marked as looked at: the next sync's turns are not held back by this look.
        dispatcher.background(shifted.sessionPublicId());
    }
}
