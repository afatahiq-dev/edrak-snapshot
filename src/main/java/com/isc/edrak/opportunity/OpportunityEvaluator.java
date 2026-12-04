package com.isc.edrak.opportunity;

import com.isc.edrak.directed.DirectedSessionSealed;
import com.isc.edrak.outbox.EventType;
import com.isc.edrak.outbox.OutboxEventRecorded;
import com.isc.edrak.review.BuildRequestStore;
import com.isc.edrak.session.intervention.InterventionAcknowledged;
import org.apache.pekko.actor.typed.ActorSystem;
import org.apache.pekko.actor.typed.Behavior;
import org.apache.pekko.actor.typed.javadsl.Behaviors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * When the candidate rule is applied again, and where (ADR-057, ADR-076): after
 * anything the rule counts changed — a directed session sealed (or a sealed one
 * withdrawn), a pain confirmed, a pain's relation to an experience proposed or
 * confirmed, Labeeb observed a person with a pain (ADR-072), a challenge
 * (knowledge tagged to an ECD-001 challenge facet) proposed or confirmed, a
 * solution, a transaction pattern or a service confirmed — and on the sweep's
 * timer ({@link ScheduledOpportunitySweep}), asynchronously, on an actor of its
 * own ({@code edrak-opportunities}). Nothing a person, an agent or a directive
 * waits on runs here.
 *
 * <p>Each run applies the rule to every demanded experience and then carries
 * forward the confirmed pains with demand that no experience is related to
 * ({@link PainCarriedForward}, ADR-076).
 *
 * <p>Requests are coalesced: one evaluation counts everything, so requests
 * that arrive while one runs are answered by a single next run.
 *
 * <p>Also where the opportunity hears the record it does not own, in the
 * transaction that changed it: a build request issued for its experience
 * (BUILD_REQUESTED), and Labeeb's acknowledgement of the intervention that
 * offered it.
 */
@Component
public class OpportunityEvaluator implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(OpportunityEvaluator.class);

    /**
     * What makes the rule worth applying again: a pain confirmed or its relation to an experience proposed or
     * confirmed (the rule counts both), and what is composed against the pain confirmed (ADR-076).
     */
    static final Set<EventType> WAKING_EVENTS = Set.of(EventType.PAIN_CONFIRMED,
            EventType.PAIN_RELATIONSHIP_PROPOSED, EventType.PAIN_RELATIONSHIP_CONFIRMED, EventType.SOLUTION_CONFIRMED,
            EventType.TRANSACTION_PATTERN_CONFIRMED, EventType.SERVICE_CONFIRMED);

    /** Knowledge wakes the rule only when it is a challenge (ADR-076): every other proposal would be noise. */
    static final Set<EventType> KNOWLEDGE_EVENTS = Set.of(EventType.KNOWLEDGE_PROPOSED, EventType.KNOWLEDGE_CONFIRMED);

    private record Evaluate(String because) {
    }

    private final OpportunityService service;
    private final OpportunityEvidence evidence;
    private final ObjectProvider<PainCarriedForward> forward;
    private final AtomicInteger requested = new AtomicInteger();
    private final AtomicInteger completed = new AtomicInteger();
    private volatile ActorSystem<Evaluate> system;

    private final io.micrometer.core.instrument.Timer evaluations;
    private final io.micrometer.core.instrument.MeterRegistry meters;

    public OpportunityEvaluator(OpportunityService service, OpportunityEvidence evidence,
                                ObjectProvider<PainCarriedForward> forward,
                                io.micrometer.core.instrument.MeterRegistry meters) {
        this.service = service;
        this.evidence = evidence;
        this.forward = forward;
        this.meters = meters;
        // BAIP-001 §18 (ADR-058): how long the candidate rule takes over everything, off every request's path.
        this.evaluations = io.micrometer.core.instrument.Timer.builder("edrak.opportunity.evaluation")
                .description("One evaluation of the candidate rule over every demanded experience (ADR-057)")
                .register(meters);
    }

    /** Ask for an evaluation; returns at once. */
    public void request(String because) {
        requested.incrementAndGet();
        system().tell(new Evaluate(because));
    }

    /** Evaluations finished since start: what a test waits on. */
    public int completed() {
        return completed.get();
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onSealed(DirectedSessionSealed sealed) {
        request("directed session " + sealed.sessionPublicId() + " " + sealed.state().toLowerCase());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onRecorded(OutboxEventRecorded changed) {
        if (WAKING_EVENTS.contains(changed.eventType())) {
            request(changed.eventType().name().toLowerCase() + " " + changed.aggregatePublicId());
        } else if (KNOWLEDGE_EVENTS.contains(changed.eventType()) && changed.aggregatePublicId() != null
                && evidence.isChallenge(changed.aggregatePublicId())) {
            request("challenge " + changed.aggregatePublicId() + " "
                    + (changed.eventType() == EventType.KNOWLEDGE_PROPOSED ? "proposed" : "confirmed"));
        }
    }

    /** Labeeb observed a person with a pain (ADR-072): customer demand may have grown. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onObserved(com.isc.edrak.pain.PainObservations.Observed observed) {
        request("pain " + observed.painRef() + " observed");
    }

    /** A person handed an experience to the builder: an opportunity resting on it links to the BLD, in that act. */
    @EventListener
    public void onBuildRequest(BuildRequestStore.Issued issued) {
        service.buildRequested(issued);
    }

    /** The builder delivered the build with its evidence (ADR-089): the opportunity is BUILT, in that act. */
    @EventListener
    public void onBuilt(com.isc.edrak.review.BuildDeliveryService.Built built) {
        service.delivered(built);
    }

    /** Labeeb acknowledged the intervention that offered it: ACKNOWLEDGED by Labeeb, in that act. */
    @EventListener
    public void onAcknowledged(InterventionAcknowledged acknowledged) {
        if (OpportunityService.TYPE.equals(acknowledged.type()) && !acknowledged.knowledgeRefs().isEmpty()) {
            service.acknowledged(acknowledged.knowledgeRefs().getFirst(), acknowledged.agentId());
        }
    }

    private Behavior<Evaluate> behaviour() {
        return Behaviors.receive(Evaluate.class).onMessage(Evaluate.class, m -> {
            // Coalesce: whatever was asked for before this run starts is answered by it.
            if (requested.getAndSet(0) == 0) {
                return Behaviors.same();
            }
            var started = System.nanoTime();
            try {
                var done = service.evaluate();
                evaluations.record(java.time.Duration.ofNanos(System.nanoTime() - started));
                meters.counter("edrak.opportunity.candidates.new").increment(done.candidates());
                if (done.candidates() > 0 || done.folded() > 0) {
                    log.info("Opportunities evaluated ({}): {} demanded, {} new candidate(s), {} folded.", m.because(),
                            done.demanded(), done.candidates(), done.folded());
                }
                // ADR-076: a confirmed pain with demand and no experience becomes a new candidate experience.
                var carrier = forward.getIfAvailable();
                if (carrier != null) {
                    var carried = carrier.carry();
                    meters.counter("edrak.opportunity.pains.carried").increment(carried.size());
                    if (!carried.isEmpty()) {
                        log.info("Pains carried forward ({}): {}.", m.because(), carried);
                    }
                }
            } catch (RuntimeException failed) {
                log.warn("Opportunities could not be evaluated ({}): {}", m.because(), failed.getMessage());
            } finally {
                completed.incrementAndGet();
            }
            return Behaviors.same();
        }).build();
    }

    private ActorSystem<Evaluate> system() {
        var s = system;
        if (s == null) {
            synchronized (this) {
                s = system;
                if (s == null) {
                    s = ActorSystem.create(behaviour(), "edrak-opportunities");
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
