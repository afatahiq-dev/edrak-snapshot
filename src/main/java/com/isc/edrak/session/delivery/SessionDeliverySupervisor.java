package com.isc.edrak.session.delivery;

import org.apache.pekko.actor.typed.ActorRef;
import org.apache.pekko.actor.typed.Behavior;
import org.apache.pekko.actor.typed.SupervisorStrategy;
import org.apache.pekko.actor.typed.javadsl.AbstractBehavior;
import org.apache.pekko.actor.typed.javadsl.ActorContext;
import org.apache.pekko.actor.typed.javadsl.Behaviors;
import org.apache.pekko.actor.typed.javadsl.Receive;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/**
 * The guardian: one {@link SessionDeliveryActor} per session, spawned on
 * first use, restarted with backoff on failure, forgotten when it stops.
 */
public final class SessionDeliverySupervisor extends AbstractBehavior<SessionDeliverySupervisor.Command> {

    public sealed interface Command permits Route, Terminated {
    }

    /** A command for one session's actor. */
    public record Route(String sessionId, SessionDeliveryActor.Command command) implements Command {
    }

    private record Terminated(String sessionId) implements Command {
    }

    private final DeliverySinks sinks;
    private final DeliveryMetrics metrics;
    private final Map<String, ActorRef<SessionDeliveryActor.Command>> children = new HashMap<>();

    public static Behavior<Command> create(DeliverySinks sinks, DeliveryMetrics metrics) {
        return Behaviors.setup(ctx -> new SessionDeliverySupervisor(ctx, sinks, metrics));
    }

    private SessionDeliverySupervisor(ActorContext<Command> ctx, DeliverySinks sinks, DeliveryMetrics metrics) {
        super(ctx);
        this.sinks = sinks;
        this.metrics = metrics;
    }

    @Override
    public Receive<Command> createReceive() {
        return newReceiveBuilder()
                .onMessage(Route.class, this::onRoute)
                .onMessage(Terminated.class, m -> {
                    children.remove(m.sessionId());
                    metrics.pending(m.sessionId(), 0);
                    return this;
                })
                .build();
    }

    private Behavior<Command> onRoute(Route m) {
        var child = children.get(m.sessionId());
        if (child == null) {
            if (m.command() instanceof SessionDeliveryActor.Closed) {
                return this;
            }
            var behaviour = Behaviors.supervise(SessionDeliveryActor.create(m.sessionId(), sinks, metrics))
                    .onFailure(SupervisorStrategy.restartWithBackoff(Duration.ofMillis(200), Duration.ofSeconds(10), 0.2));
            child = getContext().spawn(behaviour, "session-" + m.sessionId().replaceAll("[^A-Za-z0-9-]", "_"));
            var id = m.sessionId();
            getContext().watchWith(child, new Terminated(id));
            children.put(id, child);
        }
        child.tell(m.command());
        return this;
    }
}
