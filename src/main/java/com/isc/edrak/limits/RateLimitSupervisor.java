package com.isc.edrak.limits;

import org.apache.pekko.actor.typed.ActorRef;
import org.apache.pekko.actor.typed.Behavior;
import org.apache.pekko.actor.typed.SupervisorStrategy;
import org.apache.pekko.actor.typed.javadsl.AbstractBehavior;
import org.apache.pekko.actor.typed.javadsl.ActorContext;
import org.apache.pekko.actor.typed.javadsl.Behaviors;
import org.apache.pekko.actor.typed.javadsl.Receive;

import java.util.HashMap;
import java.util.Map;

/**
 * The guardian: one {@link RateLimitActor} per credential subject, spawned
 * on first recall, restarted if it fails (a fresh, full bucket — the safe
 * side for a limiter), forgotten when it stops idle.
 */
public final class RateLimitSupervisor extends AbstractBehavior<RateLimitSupervisor.Command> {

    public sealed interface Command permits Acquire, Terminated {
    }

    /** A permit for {@code subject}. */
    public record Acquire(String subject, ActorRef<RateLimitActor.Decision> replyTo) implements Command {
    }

    private record Terminated(String subject) implements Command {
    }

    private final RecallLimitProperties properties;
    private final Map<String, ActorRef<RateLimitActor.Command>> children = new HashMap<>();

    public static Behavior<Command> create(RecallLimitProperties properties) {
        return Behaviors.setup(ctx -> new RateLimitSupervisor(ctx, properties));
    }

    private RateLimitSupervisor(ActorContext<Command> ctx, RecallLimitProperties properties) {
        super(ctx);
        this.properties = properties;
    }

    @Override
    public Receive<Command> createReceive() {
        return newReceiveBuilder()
                .onMessage(Acquire.class, this::onAcquire)
                .onMessage(Terminated.class, m -> {
                    children.remove(m.subject());
                    return this;
                })
                .build();
    }

    private Behavior<Command> onAcquire(Acquire m) {
        var child = children.get(m.subject());
        if (child == null) {
            var behaviour = Behaviors.supervise(RateLimitActor.create(
                            properties.permitsPerSecond(), properties.burst(), properties.idleStop()))
                    .onFailure(SupervisorStrategy.restart());
            child = getContext().spawn(behaviour, "subject-" + m.subject().replaceAll("[^A-Za-z0-9-]", "_"));
            getContext().watchWith(child, new Terminated(m.subject()));
            children.put(m.subject(), child);
        }
        child.tell(new RateLimitActor.Acquire(m.replyTo()));
        return this;
    }
}
