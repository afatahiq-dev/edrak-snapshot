package com.isc.edrak.session.delivery;

import org.apache.pekko.actor.typed.Behavior;
import org.apache.pekko.actor.typed.javadsl.AbstractBehavior;
import org.apache.pekko.actor.typed.javadsl.ActorContext;
import org.apache.pekko.actor.typed.javadsl.Behaviors;
import org.apache.pekko.actor.typed.javadsl.Receive;
import org.apache.pekko.actor.typed.javadsl.TimerScheduler;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.TreeMap;

/**
 * One actor per session: the ordered, retried delivery of that session's
 * events to whatever sinks are attached (ARP-001 v1.1 §12–13, §15
 * "ordering", "continuity").
 *
 * <p>Pending events are held by sequence and flushed in order; an event
 * leaves the pending set only once at least one sink took it. Nothing is
 * lost when no sink is attached: the actor retries on a timer and on
 * {@link SinkAttached}, and the durable log replays on resume regardless.
 * The mailbox gives per-session ordering for free; the supervisor restarts
 * the actor on failure and the pending set is rebuilt from the log.
 */
public final class SessionDeliveryActor extends AbstractBehavior<SessionDeliveryActor.Command> {

    public sealed interface Command permits Deliver, SinkAttached, Acknowledged, Replayed, Heartbeat, Retry, Closed, Report {
    }

    /** A newly attached stream replayed the log itself up to this sequence. */
    public record Replayed(long sequence) implements Command {
    }

    public record Deliver(EdrakEvent event) implements Command {
    }

    public record SinkAttached() implements Command {
    }

    public record Acknowledged(long sequence) implements Command {
    }

    public record Heartbeat() implements Command {
    }

    public record Retry() implements Command {
    }

    public record Closed() implements Command {
    }

    /** Asks for the actor's state; answered with a {@link Status}. */
    public record Report(org.apache.pekko.actor.typed.ActorRef<Status> replyTo) implements Command {
    }

    public record Status(String sessionId, int pending, long lastDelivered, int sinks) {
    }

    static final Duration RETRY_EVERY = Duration.ofSeconds(5);
    static final Duration HEARTBEAT_EVERY = Duration.ofSeconds(15);
    static final Duration IDLE_STOP = Duration.ofHours(2);

    private final String sessionId;
    private final DeliverySinks sinks;
    private final DeliveryMetrics metrics;
    private final TimerScheduler<Command> timers;
    private final TreeMap<Long, EdrakEvent> pending = new TreeMap<>();
    private long lastDelivered;
    private Instant lastActivity = Instant.now();

    public static Behavior<Command> create(String sessionId, DeliverySinks sinks, DeliveryMetrics metrics) {
        return Behaviors.withTimers(timers -> Behaviors.setup(ctx -> new SessionDeliveryActor(ctx, timers, sessionId, sinks, metrics)));
    }

    private SessionDeliveryActor(ActorContext<Command> ctx, TimerScheduler<Command> timers, String sessionId,
                                 DeliverySinks sinks, DeliveryMetrics metrics) {
        super(ctx);
        this.timers = timers;
        this.sessionId = sessionId;
        this.sinks = sinks;
        this.metrics = metrics;
        timers.startTimerWithFixedDelay("heartbeat", new Heartbeat(), HEARTBEAT_EVERY);
    }

    @Override
    public Receive<Command> createReceive() {
        return newReceiveBuilder()
                .onMessage(Deliver.class, this::onDeliver)
                .onMessage(SinkAttached.class, m -> flush())
                .onMessage(Acknowledged.class, this::onAcknowledged)
                .onMessage(Replayed.class, m -> {
                    pending.headMap(m.sequence(), true).clear();
                    lastDelivered = Math.max(lastDelivered, m.sequence());
                    return this;
                })
                .onMessage(Retry.class, m -> flush())
                .onMessage(Heartbeat.class, this::onHeartbeat)
                .onMessage(Report.class, this::onReport)
                .onMessage(Closed.class, m -> Behaviors.stopped())
                .build();
    }

    private Behavior<Command> onDeliver(Deliver m) {
        lastActivity = Instant.now();
        if (m.event().sequence() > lastDelivered) {
            pending.put(m.event().sequence(), m.event());
        }
        return flush();
    }

    private Behavior<Command> onAcknowledged(Acknowledged m) {
        lastActivity = Instant.now();
        pending.headMap(m.sequence(), true).clear();
        return this;
    }

    /** Delivers in sequence order; stops at the first event no sink takes, and retries later. */
    private Behavior<Command> flush() {
        List<DeliverySink> attached = sinks.attached(sessionId);
        while (!pending.isEmpty()) {
            var next = pending.firstEntry();
            var taken = false;
            for (var sink : attached) {
                try {
                    if (sink.send(next.getValue())) {
                        metrics.delivered(sink.channel(), next.getValue());
                        // Only a channel to the agent discharges the event. An
                        // observer receives a copy and settles nothing.
                        taken = taken || sink.counts();
                    }
                } catch (RuntimeException failure) {
                    getContext().getLog().debug("Session {} event {} not delivered on {}: {}", sessionId,
                            next.getKey(), sink.channel(), failure.getMessage());
                }
            }
            if (!taken) {
                break;
            }
            lastDelivered = next.getKey();
            pending.pollFirstEntry();
        }
        if (pending.isEmpty()) {
            timers.cancel("retry");
        } else if (!timers.isTimerActive("retry")) {
            timers.startTimerWithFixedDelay("retry", new Retry(), RETRY_EVERY);
        }
        metrics.pending(sessionId, pending.size());
        return this;
    }

    private Behavior<Command> onHeartbeat(Heartbeat m) {
        sinks.heartbeat(sessionId);
        if (pending.isEmpty() && Duration.between(lastActivity, Instant.now()).compareTo(IDLE_STOP) > 0
                && sinks.attached(sessionId).isEmpty()) {
            return Behaviors.stopped();
        }
        return this;
    }

    private Behavior<Command> onReport(Report m) {
        m.replyTo().tell(new Status(sessionId, pending.size(), lastDelivered, sinks.attached(sessionId).size()));
        return this;
    }
}
