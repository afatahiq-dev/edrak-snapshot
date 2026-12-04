package com.isc.edrak.limits;

import org.apache.pekko.actor.typed.ActorRef;
import org.apache.pekko.actor.typed.Behavior;
import org.apache.pekko.actor.typed.javadsl.AbstractBehavior;
import org.apache.pekko.actor.typed.javadsl.ActorContext;
import org.apache.pekko.actor.typed.javadsl.Behaviors;
import org.apache.pekko.actor.typed.javadsl.Receive;

import java.time.Duration;

/**
 * One token bucket per credential subject, as an actor: the mailbox is the
 * lock. Permits refill continuously at the configured rate up to the burst;
 * a recall takes one or is told how long until there is one. Stops itself
 * after the idle period, so a subject that has gone costs nothing.
 */
public final class RateLimitActor extends AbstractBehavior<RateLimitActor.Command> {

    public sealed interface Command permits Acquire, Idle {
    }

    /** Take one permit for {@code subject}; answered with a {@link Decision}. */
    public record Acquire(ActorRef<Decision> replyTo) implements Command {
    }

    private record Idle() implements Command {
    }

    /**
     * @param granted           whether a permit was taken
     * @param retryAfterSeconds when refused, whole seconds until a permit exists (at least 1)
     */
    public record Decision(boolean granted, long retryAfterSeconds) {
    }

    private final double permitsPerSecond;
    private final int burst;
    private double tokens;
    private long refilledAtNanos;

    public static Behavior<Command> create(double permitsPerSecond, int burst, Duration idleStop) {
        return Behaviors.setup(ctx -> {
            ctx.setReceiveTimeout(idleStop, new Idle());
            return new RateLimitActor(ctx, permitsPerSecond, burst);
        });
    }

    private RateLimitActor(ActorContext<Command> ctx, double permitsPerSecond, int burst) {
        super(ctx);
        this.permitsPerSecond = permitsPerSecond;
        this.burst = burst;
        this.tokens = burst;
        this.refilledAtNanos = System.nanoTime();
    }

    @Override
    public Receive<Command> createReceive() {
        return newReceiveBuilder()
                .onMessage(Acquire.class, this::onAcquire)
                .onMessage(Idle.class, m -> Behaviors.stopped())
                .build();
    }

    private Behavior<Command> onAcquire(Acquire m) {
        refill();
        if (tokens >= 1.0) {
            tokens -= 1.0;
            m.replyTo().tell(new Decision(true, 0));
        } else {
            var secondsUntilPermit = (1.0 - tokens) / permitsPerSecond;
            m.replyTo().tell(new Decision(false, Math.max(1, (long) Math.ceil(secondsUntilPermit))));
        }
        return this;
    }

    private void refill() {
        var now = System.nanoTime();
        var elapsedSeconds = (now - refilledAtNanos) / 1_000_000_000.0;
        refilledAtNanos = now;
        tokens = Math.min(burst, tokens + elapsedSeconds * permitsPerSecond);
    }
}
