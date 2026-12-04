package com.isc.edrak.ingestion.pipeline;

import com.isc.edrak.ingestion.IngestionMetrics;
import com.isc.edrak.ingestion.IngestionProperties;
import com.isc.edrak.ingestion.IngestionStages;
import org.apache.pekko.actor.typed.ActorRef;
import org.apache.pekko.actor.typed.Behavior;
import org.apache.pekko.actor.typed.DispatcherSelector;
import org.apache.pekko.actor.typed.SupervisorStrategy;
import org.apache.pekko.actor.typed.javadsl.AbstractBehavior;
import org.apache.pekko.actor.typed.javadsl.ActorContext;
import org.apache.pekko.actor.typed.javadsl.Behaviors;
import org.apache.pekko.actor.typed.javadsl.Receive;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * The guardian: one {@link IngestionJobActor} per job, spawned when the
 * queue hands the job over, restarted with backoff if it crashes (it resumes
 * from the record), forgotten when it stops. A job that already has an actor
 * is not given a second one: the sweep may offer a job that is merely slow,
 * and the answer is to let the running actor finish.
 */
public final class IngestionSupervisor extends AbstractBehavior<IngestionSupervisor.Command> {

    public sealed interface Command permits Run, Terminated {
    }

    /** Run one job to a terminal state; {@code replyTo} hears the outcome once. */
    public record Run(IngestionQueued job, ActorRef<IngestionJobActor.Finished> replyTo) implements Command {
    }

    private record Terminated(UUID jobId) implements Command {
    }

    private final IngestionStages stages;
    private final IngestionProperties properties;
    private final IngestionMetrics metrics;
    private final Map<UUID, ActorRef<IngestionJobActor.Command>> children = new HashMap<>();

    public static Behavior<Command> create(IngestionStages stages, IngestionProperties properties,
                                           IngestionMetrics metrics) {
        return Behaviors.setup(ctx -> new IngestionSupervisor(ctx, stages, properties, metrics));
    }

    private IngestionSupervisor(ActorContext<Command> ctx, IngestionStages stages,
                                IngestionProperties properties, IngestionMetrics metrics) {
        super(ctx);
        this.stages = stages;
        this.properties = properties;
        this.metrics = metrics;
    }

    @Override
    public Receive<Command> createReceive() {
        return newReceiveBuilder()
                .onMessage(Run.class, this::onRun)
                .onMessage(Terminated.class, m -> {
                    children.remove(m.jobId());
                    return this;
                })
                .build();
    }

    private Behavior<Command> onRun(Run m) {
        var jobId = m.job().jobId();
        if (children.containsKey(jobId)) {
            getContext().getLog().info("Ingestion {} already has an actor; not started again.", m.job().publicId());
            m.replyTo().tell(new IngestionJobActor.Finished(jobId, null, true));
            return this;
        }
        var behaviour = Behaviors.supervise(IngestionJobActor.create(m.job(), stages, properties, metrics, m.replyTo()))
                .onFailure(SupervisorStrategy.restartWithBackoff(Duration.ofSeconds(1), Duration.ofSeconds(30), 0.2));
        // The stages are JDBC and object storage: blocking work, on the
        // blocking dispatcher, never on the actor system's default pool.
        var child = getContext().spawn(behaviour, "job-" + m.job().publicId().replaceAll("[^A-Za-z0-9-]", "_"),
                DispatcherSelector.blocking());
        getContext().watchWith(child, new Terminated(jobId));
        children.put(jobId, child);
        return this;
    }
}
