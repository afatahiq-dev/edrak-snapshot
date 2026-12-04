package com.isc.edrak.session.delivery;

import org.apache.pekko.actor.typed.ActorRef;
import org.apache.pekko.actor.typed.ActorSystem;
import org.apache.pekko.actor.typed.javadsl.AskPattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.CompletionStage;

/**
 * Where the Camel routes hand over to the actors, and where the rest of the
 * service reaches a session's actor: attach a sink, acknowledge, close, ask
 * for status. Owns the actor system for the service's lifetime.
 */
@Component
public class SessionDeliveryDispatcher implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(SessionDeliveryDispatcher.class);

    private final ActorSystem<SessionDeliverySupervisor.Command> system;
    private final DeliveryMetrics metrics;

    public SessionDeliveryDispatcher(DeliverySinks sinks, DeliveryMetrics metrics) {
        this.metrics = metrics;
        this.system = ActorSystem.create(SessionDeliverySupervisor.create(sinks, metrics), "edrak-session-delivery");
    }

    /** Camel: {@code seda:edrak.session.deliver} → the session's actor, in arrival order. */
    public void dispatch(SessionEventCommitted committed) {
        route(committed.event().sessionId(), new SessionDeliveryActor.Deliver(committed.event()));
    }

    /** Camel dead-letter: the route itself failed. Counted; the log replays on resume. */
    public void undeliverable(SessionEventCommitted committed) {
        metrics.undeliverable();
        log.warn("Session {} event {} could not be routed for delivery; it stays on the record for replay.",
                committed == null ? "?" : committed.event().sessionId(), committed == null ? "?" : committed.event().sequence());
    }

    public void sinkAttached(String sessionId) {
        route(sessionId, new SessionDeliveryActor.SinkAttached());
    }

    public void acknowledged(String sessionId, long sequence) {
        route(sessionId, new SessionDeliveryActor.Acknowledged(sequence));
    }

    /**
     * A stream replayed the log up to {@code sequence} itself: the actor must
     * not send those again on this attach. Not an acknowledgement on the
     * record — the agent still acks — only the actor's pending set moves.
     */
    public void acknowledgedForReplay(String sessionId, long sequence) {
        route(sessionId, new SessionDeliveryActor.Replayed(sequence));
    }

    public void closed(String sessionId) {
        route(sessionId, new SessionDeliveryActor.Closed());
    }

    public CompletionStage<SessionDeliveryActor.Status> status(String sessionId) {
        return AskPattern.ask(system,
                (ActorRef<SessionDeliveryActor.Status> replyTo) -> new SessionDeliverySupervisor.Route(sessionId, new SessionDeliveryActor.Report(replyTo)),
                Duration.ofSeconds(2), system.scheduler());
    }

    private void route(String sessionId, SessionDeliveryActor.Command command) {
        system.tell(new SessionDeliverySupervisor.Route(sessionId, command));
    }

    @Override
    public void destroy() {
        system.terminate();
    }
}
