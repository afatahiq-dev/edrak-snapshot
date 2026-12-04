package com.isc.edrak.standingrule;

import com.isc.edrak.outbox.EventType;
import com.isc.edrak.outbox.OutboxEventRecorded;
import org.apache.pekko.actor.typed.ActorSystem;
import org.apache.pekko.actor.typed.Behavior;
import org.apache.pekko.actor.typed.javadsl.Behaviors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * When the standing rules weigh knowledge (owner, 18 October 2026), modelled on the constitutional gate's trigger:
 * on an actor of its own ({@code edrak-standing-rules}), after the change that matters is committed, so nothing a
 * person or an agent waits on runs here.
 *
 * <ul>
 *   <li>knowledge is proposed: that version (its quotes are cited in the proposal's own transaction, so they are
 *       there when this runs);</li>
 *   <li>a conversation is sealed: every proposed version citing one of its statements, since the seal is what
 *       turns a pending quote into a person's words;</li>
 *   <li>and a scheduled sweep every {@code sweepInterval} over proposed knowledge (origin null) in an area a
 *       confirmed rule covers, at most {@code sweepCap} per run, the least recently weighed first: a rule
 *       confirmed today reaches what was proposed before it.</li>
 * </ul>
 *
 * <p>Inert while the rules are off. Requests are coalesced: what arrives while a run is going is answered by the
 * next one.
 */
@Component
public class StandingRuleTrigger implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(StandingRuleTrigger.class);

    static final Set<EventType> EVENTS = Set.of(EventType.KNOWLEDGE_PROPOSED, EventType.CONVERSATION_SEALED);

    private record Run(String because) {
    }

    /** One knowledge version to weigh. */
    record Target(String ref, long version) {
    }

    private final StandingRuleEvaluator gate;
    private final StandingRuleVerdicts record;
    private final StandingRuleProperties properties;
    private final Set<OutboxEventRecorded> pending = new LinkedHashSet<>();
    private final AtomicBoolean sweep = new AtomicBoolean();
    private final AtomicInteger completed = new AtomicInteger();
    private volatile ActorSystem<Run> system;

    public StandingRuleTrigger(StandingRuleEvaluator gate, StandingRuleVerdicts record,
                               StandingRuleProperties properties) {
        this.gate = gate;
        this.record = record;
        this.properties = properties;
    }

    /** Runs finished since start: what a test waits on. */
    public int completed() {
        return completed.get();
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onRecorded(OutboxEventRecorded changed) {
        if (!properties.enabled() || !EVENTS.contains(changed.eventType())) {
            return;
        }
        synchronized (pending) {
            pending.add(changed);
        }
        system().tell(new Run(changed.eventType().name().toLowerCase()));
    }

    @Scheduled(fixedDelayString = "${edrak.standing-rules.sweep-interval:PT1H}",
            initialDelayString = "${edrak.standing-rules.sweep-initial-delay:PT5M}")
    public void scheduledSweep() {
        if (properties.enabled()) {
            requestSweep("scheduled sweep");
        }
    }

    /** Ask for a sweep; returns at once. Does nothing while the rules are off. */
    public void requestSweep(String because) {
        if (!properties.enabled()) {
            return;
        }
        sweep.set(true);
        system().tell(new Run(because));
    }

    private Behavior<Run> behaviour() {
        return Behaviors.receive(Run.class).onMessage(Run.class, m -> {
            try {
                run(m.because());
            } catch (RuntimeException failed) {
                log.warn("Standing rules run failed ({}): {}", m.because(), failed.getMessage());
            } finally {
                completed.incrementAndGet();
            }
            return Behaviors.same();
        }).build();
    }

    /** One run: the targeted versions first, then a sweep if one was asked for. */
    void run(String because) {
        List<OutboxEventRecorded> events;
        synchronized (pending) {
            events = List.copyOf(pending);
            pending.clear();
        }
        var targets = new LinkedHashSet<Target>();
        for (var e : events) {
            targets.addAll(targetsOf(e));
        }
        if (sweep.getAndSet(false)) {
            for (var row : record.sweepCandidates(properties.sweepCap())) {
                targets.add(new Target(row[0], Long.parseLong(row[1])));
            }
        }
        for (var t : targets) {
            try {
                gate.evaluate(t.ref(), t.version(), because).ifPresent(v ->
                        log.debug("Standing rule {} on {} v{}: {}", v.ruleRef(), t.ref(), t.version(), v.verdict()));
            } catch (RuntimeException failed) {
                log.warn("Standing rules could not weigh {} v{} ({}): {}", t.ref(), t.version(), because,
                        failed.getMessage());
            }
        }
    }

    /** The versions one committed change bears on. */
    List<Target> targetsOf(OutboxEventRecorded e) {
        if (e.aggregatePublicId() == null) {
            return List.of();
        }
        return switch (e.eventType()) {
            case KNOWLEDGE_PROPOSED -> e.aggregateVersion() == null ? List.of()
                    : List.of(new Target(e.aggregatePublicId(), e.aggregateVersion()));
            case CONVERSATION_SEALED -> record.proposedCiting(e.aggregatePublicId()).stream()
                    .map(row -> new Target(row[0], Long.parseLong(row[1]))).toList();
            default -> List.of();
        };
    }

    private ActorSystem<Run> system() {
        var s = system;
        if (s == null) {
            synchronized (this) {
                s = system;
                if (s == null) {
                    s = ActorSystem.create(behaviour(), "edrak-standing-rules");
                    system = s;
                }
            }
        }
        return s;
    }

    @Override
    public void destroy() {
        var s = system;
        if (s != null) {
            s.terminate();
        }
    }
}
